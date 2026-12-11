import Foundation
import Observation

/// Which findings the list shows.
nonisolated enum AuditFilter: String, CaseIterable, Identifiable, Sendable {
    case all = "All", errors = "Errors", warnings = "Warnings"

    var id: String { rawValue }

    func matches(_ finding: A11yFinding) -> Bool {
        switch self {
        case .all: true
        case .errors: finding.level == .error
        case .warnings: finding.level == .warning
        }
    }
}

/// The accessibility audit of the app's screen in front, read once per `a11y.audit` over a
/// connection of its own, like the tree: the app walks its screen only when asked.
@Observable
final class AuditSession {
    enum Status: Equatable {
        case reading
        case ready
        case unavailable(String)
        case failed(String)
    }

    let target: Target
    private(set) var status: Status = .reading
    /// The last audit; kept while the next one is read.
    private(set) var audit: A11yAudit?
    var filter: AuditFilter = .all

    @ObservationIgnored private var connection: LineConnection?

    init(target: Target) {
        self.target = target
    }

    /// The findings the filter lets through, in the order the app gave them.
    var visible: [A11yFinding] {
        Self.visible(audit?.findings ?? [], filter)
    }

    nonisolated static func visible(_ findings: [A11yFinding], _ filter: AuditFilter) -> [A11yFinding] {
        findings.filter { filter.matches($0) }
    }

    func stop() {
        connection?.close()
        connection = nil
    }

    func read() {
        connection?.close()
        status = .reading
        let connection = LineConnection(endpoint: target.endpoint)
        self.connection = connection
        var greeted = false
        connection.start { [weak self, weak connection] event in
            guard let self, let connection, self.connection === connection else { return }
            switch event {
            case .line(let data):
                if !greeted {
                    greeted = true
                    // a11y.audit runs code in the app: sent only once the hello proves this is its bridge.
                    guard let hello = try? JSONDecoder().decode(Hello.self, from: data),
                          self.target.endpoint.accepts(hello) else {
                        self.finish(.unavailable("This is not \(self.target.app)'s bridge: its hello lacks the app's proof."))
                        return
                    }
                    guard hello.a11y == true else {
                        self.finish(.unavailable("This build of \(self.target.app) has no accessibility audit. Add hopi-a11y to its debug build."))
                        return
                    }
                    connection.send(["cmd": "a11y.audit"])
                    return
                }
                self.reply(data)
            case .closed(let reason):
                self.finish(.failed(reason ?? "The app closed the connection."))
            }
        }
        connection.send(["cmd": "hello"])
    }

    private func reply(_ data: Data) {
        let decoder = JSONDecoder()
        let type = (try? decoder.decode(WireType.self, from: data))?.type
        // Audit replies are typed "a11y"; the tree's are "a11yTree".
        if type == "a11y", let audit = try? decoder.decode(A11yAudit.self, from: data) {
            self.audit = audit
            finish(.ready)
        } else if type == "error" {
            finish(.failed((try? decoder.decode(WireError.self, from: data))?.message ?? "The app refused a11y.audit."))
        } else {
            finish(.failed("The app sent a reply this viewer cannot read."))
        }
    }

    private func finish(_ status: Status) {
        self.status = status
        // Dropped before closing, so the cancel's own `closed` event is ignored.
        let done = connection
        connection = nil
        done?.close()
    }
}
