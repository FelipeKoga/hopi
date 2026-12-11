import Foundation
import Observation

/// The accessibility tree of the app's screen in front, read once per `a11y.tree` over a connection
/// of its own: the app walks its screen only when asked, so nothing refreshes by itself.
@Observable
final class TreeSession {
    enum Status: Equatable {
        case reading
        case ready
        case unavailable(String)
        case failed(String)
    }

    let target: Target
    private(set) var status: Status = .reading
    /// The last tree read; kept while the next one is read.
    private(set) var tree: A11yTree?
    /// Nodes whose subtree is folded away, by id.
    private(set) var collapsed: Set<Int> = []
    /// The node a finding pointed at ("Show in Tree"), once the tree is read.
    private(set) var selected: Int?
    /// Why the finding's node could not be selected; nil when it was, or when nothing was asked.
    private(set) var notice: String?

    @ObservationIgnored private var connection: LineConnection?
    @ObservationIgnored private var pendingFinding: A11yFinding?

    /// Selects, once the tree is read, the node the finding points at.
    func focus(_ finding: A11yFinding) {
        pendingFinding = finding
    }

    init(target: Target) {
        self.target = target
    }

    /// The nodes to list: everything but what is under a folded node. Nodes come in pre-order.
    var rows: [A11yNode] {
        guard let nodes = tree?.tree else { return [] }
        return Self.rows(nodes, collapsed: collapsed)
    }

    nonisolated static func rows(_ nodes: [A11yNode], collapsed: Set<Int>) -> [A11yNode] {
        var rows: [A11yNode] = []
        var hiddenBelow: Int?
        for node in nodes {
            if let depth = hiddenBelow, node.depth > depth { continue }
            hiddenBelow = collapsed.contains(node.id) ? node.depth : nil
            rows.append(node)
        }
        return rows
    }

    func toggle(_ id: Int) {
        if collapsed.remove(id) == nil { collapsed.insert(id) }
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
                    // a11y.tree runs code in the app: sent only once the hello proves this is its bridge.
                    guard let hello = try? JSONDecoder().decode(Hello.self, from: data),
                          self.target.endpoint.accepts(hello) else {
                        self.finish(.unavailable("This is not \(self.target.app)'s bridge: its hello lacks the app's proof."))
                        return
                    }
                    guard hello.a11y == true else {
                        self.finish(.unavailable("This build of \(self.target.app) has no accessibility audit. Add hopi-a11y to its debug build."))
                        return
                    }
                    connection.send(["cmd": "a11y.tree"])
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
        if type == "a11yTree", let tree = try? decoder.decode(A11yTree.self, from: data) {
            // Ids are positions in one walk: a folded node of the last tree is not one of this tree.
            collapsed = []
            self.tree = tree
            selected = nil
            notice = nil
            if let finding = pendingFinding {
                pendingFinding = nil
                if let node = tree.tree.first(where: { $0.matches(finding) }) {
                    selected = node.id
                } else {
                    notice = "The node of \"\(finding.checkTitle)\" is not on the screen now: the screen changed since the check."
                }
            }
            finish(.ready)
        } else if type == "error" {
            finish(.failed((try? decoder.decode(WireError.self, from: data))?.message ?? "The app refused a11y.tree."))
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
