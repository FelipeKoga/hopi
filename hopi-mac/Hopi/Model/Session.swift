import Foundation
import Observation

protocol SessionConnection: AnyObject {
    func start(_ onEvent: @escaping (LineConnection.Event) -> Void)
    func send(_ command: [String: Any])
    func close()
}

extension LineConnection: SessionConnection {}

/// The viewer attached to one app: a live list over `tail`, details over a second connection.
///
/// `tail` owns its connection (input after it is read only to notice a disconnect), so `get` and
/// `clear` go on a command connection of their own, one request at a time, replies in order.
@Observable
final class Session {
    enum Status: Equatable {
        case connecting
        case live
        case closed(String?)
    }

    let target: Target
    private(set) var status: Status = .connecting
    private(set) var hello: Hello?
    /// Only this session's acknowledged hold. Another client can independently raise the app's caps.
    private(set) var fullBodies = false
    private(set) var changingFullBodies = false
    var fullBodiesError: String?
    /// Oldest first, as the app sends them: the backlog and live events append.
    private(set) var transactions: [Summary] = []
    /// Bumped when the app's rule set changes (`{"type":"rules"}` on the tail), so lists fetch again.
    private(set) var rulesRevision = 0

    @ObservationIgnored private var index: [Int64: Int] = [:]
    @ObservationIgnored private let makeConnection: (BridgeEndpoint) -> any SessionConnection
    @ObservationIgnored private var stream: (any SessionConnection)?
    @ObservationIgnored private var commands: CommandLine?
    @ObservationIgnored private var captureTimeout: Task<Void, Never>?
    /// One per command sent, in order: each takes reply lines until it returns true (done).
    @ObservationIgnored private var waiting: [(Data?) -> Bool] = []
    @ObservationIgnored private var nextBlob: Int64 = 0
    /// The command connection that holds the blobs [ruleBody] uploaded: the app keeps blobs per
    /// connection, so a rule naming them must be added on that one.
    @ObservationIgnored private weak var blobsOn: CommandLine?
    @ObservationIgnored private var blobsPending = false
    /// Set by [stop]: no command connection opens again, and every request returns nil.
    @ObservationIgnored private var stopped = false
    /// The last `clear`'s `through`: a tail line for a cleared id that arrives after it is dropped.
    @ObservationIgnored private var clearedThrough: Int64 = 0

    init(target: Target, makeConnection: @escaping (BridgeEndpoint) -> any SessionConnection = { LineConnection(endpoint: $0) }) {
        self.target = target
        self.makeConnection = makeConnection
    }

    func start() {
        let stream = makeConnection(target.endpoint)
        self.stream = stream
        stream.start { [weak self] event in
            guard let self, !self.stopped else { return }
            switch event {
            case .line(let data): self.streamLine(data)
            case .closed(let reason):
                // A reason set when this side closed it (a bad hello) is kept.
                if case .closed = self.status { return }
                self.status = .closed(reason)
                self.stop()
            }
        }
        stream.send(["cmd": "hello"])
    }

    func stop() {
        stopped = true
        fullBodies = false
        stream?.close()
        commands?.close()
        failWaiting()
    }

    /// Tail ignores later commands. Keep the hold on the verified command connection instead,
    /// so the user can give it back without restarting the request list.
    func setFullBodies(_ enabled: Bool) {
        guard status == .live, hello?.fullBodies == true, !changingFullBodies, enabled != fullBodies,
              let line = commandConnection() else { return }
        changingFullBodies = true
        fullBodiesError = nil
        // A lost acknowledgement must not leave an invisible hold in the app.
        captureTimeout = Task { [weak line] in
            try? await Task.sleep(for: .seconds(LineConnection.answerTimeout))
            if !Task.isCancelled { line?.close() }
        }
        waiting.append { [weak self] data in
            guard let self else { return true }
            self.captureTimeout?.cancel()
            self.changingFullBodies = false
            if let data, let reply = try? JSONDecoder().decode(CaptureReply.self, from: data),
               reply.type == "capture", reply.fullBodies == enabled {
                self.fullBodies = enabled
            } else if !self.stopped {
                self.fullBodies = false
                self.fullBodiesError = "The app did not confirm the change. Full Bodies is off for this session."
                self.commands?.close()
            }
            return true
        }
        line.send(["cmd": "capture.set", "fullBodies": enabled])
    }

    nonisolated enum Fetched: Decodable, Sendable {
        case found(Detail)
        /// The app no longer holds it (evicted or cleared).
        case gone
        /// The connection closed, or the reply could not be read: worth trying again.
        case failed(String)

        // Share the decoder so checking for an error doesn't scan a large body twice.
        init(from decoder: any Decoder) throws {
            if (try? WireType(from: decoder))?.type == "error" {
                let error = try? WireError(from: decoder)
                self = error?.code == "NOT_FOUND" ? .gone : .failed(error?.message ?? "The app refused get.")
            } else {
                self = .found(try Detail(from: decoder))
            }
        }
    }

    /// The whole transaction, bodies included.
    func detail(_ id: Int64) async -> Fetched {
        guard let data = await request(["cmd": "get", "id": id]) else { return .failed(Self.gone.message) }
        return await Task.detached(priority: .userInitiated) {
            (try? JSONDecoder().decode(Fetched.self, from: data)) ?? .failed("The app's reply could not be read.")
        }.value
    }

    /// The `get` reply as the app sent it: one NDJSON export line.
    func rawDetail(_ id: Int64) async -> Data? {
        await request(["cmd": "get", "id": id])
    }

    /// Clears the app's store, then this list through what the app cleared.
    func clear() async {
        guard let data = await request(["cmd": "clear"]),
              let reply = try? JSONDecoder().decode(ClearReply.self, from: data),
              reply.type == "ok", reply.through >= 0 else { return }
        clearedThrough = max(clearedThrough, reply.through)
        transactions.removeAll { $0.id <= reply.through }
        reindex()
    }

    /// `events.clear`: drops the app's analytics events; false when it did not say it did.
    func clearEvents() async -> Bool {
        guard let data = await request(["cmd": "events.clear"]) else { return false }
        return (try? JSONDecoder().decode(ClearedCount.self, from: data))?.confirmed == true
    }

    /// `logs.clear`: drops the app's log lines; false when it did not say it did.
    func clearLogs() async -> Bool {
        guard let data = await request(["cmd": "logs.clear"]) else { return false }
        return (try? JSONDecoder().decode(ClearedCount.self, from: data))?.confirmed == true
    }

    // MARK: Rules

    func rules() async throws -> [Rule] {
        guard let lines = await requestLines(["cmd": "rules.list"]) else { throw Self.gone }
        return try lines.map(Self.rule)
    }

    /// Adds [rule], the wire object of `rules.add`. Bodies too long for one line go up as blobs first.
    @discardableResult
    func addRule(_ rule: [String: Any]) async throws -> Rule {
        if blobsPending {
            blobsPending = false
            guard let blobsOn, blobsOn === commands else {
                throw WireError(code: "GONE", message: "The connection dropped while the body was uploading: save again.")
            }
        }
        guard let line = await request(["cmd": "rules.add", "rule": rule]) else { throw Self.gone }
        return try Self.rule(line)
    }

    /// `rules.update`: `enabled`, `priority`, `times` (NSNull clears it), `resetHits`.
    @discardableResult
    func updateRule(_ id: Int64, _ fields: [String: Any]) async throws -> Rule {
        var command = fields
        command["cmd"] = "rules.update"
        command["id"] = id
        guard let line = await request(command) else { throw Self.gone }
        return try Self.rule(line)
    }

    func removeRule(_ rule: Rule) async throws {
        // IDs are unique within a process only. Recheck the selected rule and remove it on
        // that same command connection, even if the app restarted while the menu was open.
        guard let connection = commandConnection() else { throw Self.gone }
        let current = try await rules()
        guard commands === connection else { throw Self.gone }
        guard let found = current.first(where: { $0.id == rule.id }),
              found.label == rule.label, found.match == rule.match, found.fail == rule.fail,
              found.mock == rule.mock, found.delay == rule.delay, found.edit == rule.edit else {
            throw WireError(code: "NOT_FOUND", message: "The selected rule is no longer available.")
        }
        guard let line = await request(["cmd": "rules.remove", "id": rule.id]) else { throw Self.gone }
        try Self.check(line)
    }

    func clearRules() async throws {
        guard let line = await request(["cmd": "rules.clear"]) else { throw Self.gone }
        try Self.check(line)
    }

    /// `rules.persist`: whether the app saves its rules across restarts, after setting it to
    /// [enabled] when given.
    func rulesPersist(_ enabled: Bool? = nil) async throws -> Bool {
        var command: [String: Any] = ["cmd": "rules.persist"]
        if let enabled { command["enabled"] = enabled }
        guard let line = await request(command) else { throw Self.gone }
        try Self.check(line)
        return try JSONDecoder().decode(PersistReply.self, from: line).enabled
    }

    /// The body object for a rule: inline text when it fits a command line, an uploaded blob otherwise.
    func ruleBody(_ bytes: Data) async throws -> [String: Any] {
        if bytes.count <= 1500, let text = String(data: bytes, encoding: .utf8) { return ["text": text] }
        nextBlob += 1
        let blob = nextBlob
        let base64 = bytes.base64EncodedString()
        // 3072 base64 chars carry 2304 bytes: offsets stay whole bytes.
        var offset = 0
        var start = base64.startIndex
        while start < base64.endIndex {
            let end = base64.index(start, offsetBy: 3072, limitedBy: base64.endIndex) ?? base64.endIndex
            let chunk = String(base64[start..<end])
            guard let line = await request(["cmd": "blob.put", "blob": blob, "offset": offset, "data": chunk]) else { throw Self.gone }
            try Self.check(line)
            offset += Data(base64Encoded: chunk)?.count ?? 0
            start = end
        }
        blobsOn = commands
        blobsPending = true
        return ["blob": blob, "size": bytes.count]
    }

    private nonisolated static let gone = WireError(code: "GONE", message: "The app closed the connection.")

    private nonisolated static func check(_ line: Data) throws {
        if (try? JSONDecoder().decode(WireType.self, from: line))?.type == "error" {
            throw (try? JSONDecoder().decode(WireError.self, from: line)) ?? gone
        }
    }

    private nonisolated static func rule(_ line: Data) throws -> Rule {
        try check(line)
        return try JSONDecoder().decode(Rule.self, from: line)
    }

    private func streamLine(_ data: Data) {
        guard let type = try? JSONDecoder().decode(WireType.self, from: data).type else { return }
        // Nothing but the hello counts until the hello proved this is the app's bridge.
        if status == .connecting && type != "hello" { return }
        switch type {
        case "transaction":
            guard let summary = try? JSONDecoder().decode(Summary.self, from: data) else { return }
            upsert(summary)
        case "hello":
            // One hello per connection: a second would send tail again.
            guard status == .connecting else { return }
            guard let hello = try? JSONDecoder().decode(Hello.self, from: data), target.endpoint.accepts(hello) else {
                status = .closed("This is not \(target.app)'s bridge: its hello lacks the app's proof.")
                stream?.close()
                return
            }
            self.hello = hello
            status = .live
            stream?.send(["cmd": "tail", "since": 0, "rules": true])
        case "rules":
            rulesRevision += 1
        default:
            break // notice, error: the list goes on; SLOW_CLIENT ends the connection, shown as closed.
        }
    }

    /// The same id arrives as pending, then complete or failed.
    private func upsert(_ summary: Summary) {
        if summary.id <= clearedThrough { return }
        if let position = index[summary.id] {
            transactions[position] = summary
        } else if let last = transactions.last, summary.id < last.id {
            transactions.append(summary)
            transactions.sort { $0.id < $1.id }
            reindex()
        } else {
            index[summary.id] = transactions.count
            transactions.append(summary)
        }
    }

    private func reindex() {
        index = Dictionary(uniqueKeysWithValues: transactions.enumerated().map { ($1.id, $0) })
    }

    /// A command whose reply is one line.
    private func request(_ command: [String: Any]) async -> Data? {
        guard let connection = commandConnection() else { return nil }
        return await withCheckedContinuation { continuation in
            waiting.append { line in
                continuation.resume(returning: line)
                return true
            }
            connection.send(command)
        }
    }

    /// A command whose reply is lines up to `{"type":"end"}`, or one `{"type":"error"}` line.
    /// Nil when the connection closed first.
    private func requestLines(_ command: [String: Any]) async -> [Data]? {
        guard let connection = commandConnection() else { return nil }
        return await withCheckedContinuation { continuation in
            var lines: [Data] = []
            waiting.append { line in
                guard let line else {
                    continuation.resume(returning: nil)
                    return true
                }
                let type = (try? JSONDecoder().decode(WireType.self, from: line))?.type
                if type == "end" {
                    continuation.resume(returning: lines)
                    return true
                }
                lines.append(line)
                if type == "error" {
                    continuation.resume(returning: lines)
                    return true
                }
                return false
            }
            connection.send(command)
        }
    }

    /// The command connection: commands wait until its own hello proves it is the app's bridge,
    /// so a squatter on the socket name never receives a write. Nil once the session stopped.
    private func commandConnection() -> CommandLine? {
        if stopped { return nil }
        if let commands { return commands }
        let connection = makeConnection(target.endpoint)
        let line = CommandLine(connection: connection)
        commands = line
        connection.start { [weak self, weak line] event in
            guard let self, let line, self.commands === line, !self.stopped else { return }
            switch event {
            case .line(let data):
                if line.hello == nil {
                    guard let hello = try? JSONDecoder().decode(Hello.self, from: data),
                          self.target.endpoint.accepts(hello) else {
                        line.close()
                        return
                    }
                    line.verify(hello)
                    return
                }
                if let first = self.waiting.first, first(data) { self.waiting.removeFirst() }
            case .closed:
                if self.fullBodies {
                    self.fullBodies = false
                    self.fullBodiesError = "Full Bodies stopped because the command connection closed."
                }
                self.commands = nil
                self.failWaiting()
            }
        }
        connection.send(["cmd": "hello"])
        return line
    }

    private func failWaiting() {
        let pending = waiting
        waiting = []
        pending.forEach { _ = $0(nil) }
    }
}

/// A connection whose commands are held until its hello is verified, then sent in order.
final class CommandLine {
    let connection: any SessionConnection
    private(set) var hello: Hello?
    private var held: [[String: Any]] = []

    init(connection: any SessionConnection) {
        self.connection = connection
    }

    func send(_ command: [String: Any]) {
        guard let hello else { held.append(command); return }
        if command["cmd"] as? String == "capture.set", hello.fullBodies != true {
            close()
            return
        }
        connection.send(command)
    }

    func verify(_ hello: Hello) {
        self.hello = hello
        held.forEach(send)
        held = []
    }

    func close() {
        connection.close()
    }
}
