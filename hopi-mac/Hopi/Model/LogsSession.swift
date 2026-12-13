import Foundation
import Observation

/// The app's log lines over a `logs.tail` connection of its own: the held ones, then live ones
/// (docs/design/logs-viewer.md, "Viewer").
@Observable
final class LogsSession {
    enum Status: Equatable {
        case connecting
        case live
        case unavailable(String)
        case closed(String?)
    }

    let target: Target
    private(set) var status: Status = .connecting
    /// Oldest first, as the app sends them.
    private(set) var lines: [LogLine] = []
    /// Lines that left the app's ring before this viewer read them.
    private(set) var missed: Int64 = 0

    @ObservationIgnored private var connection: LineConnection?
    @ObservationIgnored private var lastSeq: Int64 = 0
    /// Lines read and not yet in [lines]: a burst updates the table a few times, not once per line.
    @ObservationIgnored private var pending: [LogLine] = []
    @ObservationIgnored private var flushing: Task<Void, Never>?
    /// What the app's ring holds.
    static let window = 5000

    init(target: Target) {
        self.target = target
    }

    /// Opens the tail, or opens it again after the last line seen.
    func start() {
        connection?.close()
        status = .connecting
        let connection = LineConnection(endpoint: target.endpoint)
        self.connection = connection
        var greeted = false
        connection.start { [weak self, weak connection] event in
            guard let self, let connection, self.connection === connection else { return }
            switch event {
            case .line(let data):
                if !greeted {
                    greeted = true
                    // Log lines can hold anything: asked for only once the hello proves this is the app's bridge.
                    guard let hello = try? JSONDecoder().decode(Hello.self, from: data),
                          self.target.endpoint.accepts(hello) else {
                        self.status = .unavailable("This is not \(self.target.app)'s bridge: its hello lacks the app's proof.")
                        connection.close()
                        return
                    }
                    if hello.logs != true {
                        self.status = .unavailable("This build of \(self.target.app) serves no logs (add hopi-logs and turn it on).")
                        connection.close()
                        return
                    }
                    self.status = .live
                    connection.send(["cmd": "logs.tail", "since": self.lastSeq])
                    return
                }
                self.line(data)
            case .closed(let reason):
                if case .unavailable = self.status { return }
                self.flush()
                self.status = .closed(reason)
            }
        }
        connection.send(["cmd": "hello"])
    }

    func stop() {
        connection?.close()
        connection = nil
        flushing?.cancel()
        flushing = nil
    }

    /// The newest line read, shown or not yet.
    var newestSeq: Int64 { lastSeq }

    /// Drops the list: the app's own lines are cleared by `Session.clearLogs`.
    func removeAll(through seq: Int64) {
        flush()
        lines.removeAll { $0.seq <= seq }
        missed = 0
    }

    private func line(_ data: Data) {
        let decoder = JSONDecoder()
        guard let type = (try? decoder.decode(WireType.self, from: data))?.type else { return }
        switch type {
        case "log":
            guard let entry = try? decoder.decode(LogLine.self, from: data), entry.seq > lastSeq else { return }
            lastSeq = entry.seq
            pending.append(entry)
            if pending.count >= Self.window { flush(); return }
            if flushing == nil {
                flushing = Task { [weak self] in
                    try? await Task.sleep(for: .milliseconds(80))
                    if !Task.isCancelled { self?.flush() }
                }
            }
        case "gap":
            missed += (try? decoder.decode(LogGap.self, from: data))?.skipped ?? 0
        case "error":
            let error = try? decoder.decode(WireError.self, from: data)
            status = .unavailable(error?.message ?? "The app refused logs.tail.")
            connection?.close()
        default:
            break
        }
    }

    private func flush() {
        flushing?.cancel()
        flushing = nil
        guard !pending.isEmpty else { return }
        lines.append(contentsOf: pending)
        pending.removeAll(keepingCapacity: true)
        if lines.count > Self.window { lines.removeFirst(lines.count - Self.window) }
    }
}
