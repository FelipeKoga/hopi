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

/// The accessibility check and the tree of the app's screen in front, read together over one
/// connection: `a11y.audit`, then `a11y.tree`, each once. The app walks its screen only when asked,
/// so nothing refreshes by itself.
@Observable
final class AccessibilitySession {
    enum Status: Equatable {
        case reading
        case ready
        case unavailable(String)
        case failed(String)
    }

    /// Which reply the connection waits for next.
    private enum Awaiting {
        case hello, audit, tree, done
    }

    let target: Target
    private(set) var status: Status = .reading
    /// Row ids start over on every read, even when the screen changes completely.
    private(set) var revision = 0
    /// The last check; kept while the next one is read.
    private(set) var audit: A11yAudit?
    /// The last tree; kept while the next one is read.
    private(set) var tree: A11yTree?
    /// The tree node each finding points at, by index into `audit.findings`; nil when no node matches.
    private(set) var nodeOfFinding: [Int?] = []
    /// The worst finding on each tree node, for the dot in the tree.
    private(set) var worstOfNode: [Int: AuditSeverity] = [:]
    /// Nodes whose subtree is folded away, by id.
    private(set) var collapsed: Set<Int> = []
    /// The tree node in focus: the one picked in the tree, or the one a finding points at.
    private(set) var selected: Int?
    /// Why a finding's node could not be shown; nil when it could, or when nothing was asked.
    private(set) var notice: String?
    var filter: AuditFilter = .all

    @ObservationIgnored private var connection: LineConnection?
    @ObservationIgnored private var pendingAudit: A11yAudit?
    @ObservationIgnored private var awaiting: Awaiting = .done

    init(target: Target) {
        self.target = target
    }

    /// The indexes into `audit.findings` the filter lets through, in the order the app gave them.
    var visibleIndices: [Int] {
        Self.matchingIndices(audit?.findings ?? [], filter)
    }

    /// The findings the filter lets through, in the order the app gave them.
    nonisolated static func visible(_ findings: [A11yFinding], _ filter: AuditFilter) -> [A11yFinding] {
        findings.filter { filter.matches($0) }
    }

    nonisolated static func matchingIndices(_ findings: [A11yFinding], _ filter: AuditFilter) -> [Int] {
        findings.indices.filter { filter.matches(findings[$0]) }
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

    /// The findings that point at one tree node, as indexes into `audit.findings`.
    func findings(for node: Int) -> [Int] {
        nodeOfFinding.indices.filter { nodeOfFinding[$0] == node }
    }

    /// The tree node a finding points at, by its index into `audit.findings`; nil when none matches.
    func node(ofFinding index: Int) -> Int? {
        nodeOfFinding.indices.contains(index) ? nodeOfFinding[index] : nil
    }

    /// The node with this id in the tree: nil when the id is not in the tree.
    func node(_ id: Int?) -> A11yNode? {
        guard let id, let nodes = tree?.tree, nodes.indices.contains(id) else { return nil }
        return nodes[id]
    }

    /// Selects a tree node picked in the tree.
    func select(node id: Int) {
        selected = id
        notice = nil
    }

    /// Selects the node a finding points at, opening the folded nodes above it so it shows.
    func select(finding index: Int) {
        guard nodeOfFinding.indices.contains(index), let id = nodeOfFinding[index] else {
            selected = nil
            notice = "This finding's node is not on the screen now: the screen changed since the check."
            return
        }
        unfold(id)
        selected = id
        notice = nil
    }

    func toggle(_ id: Int) {
        if collapsed.remove(id) == nil {
            collapsed.insert(id)
            if let selected, !rows.contains(where: { $0.id == selected }) {
                select(node: id)
            }
        }
    }

    func stop() {
        connection?.close()
        connection = nil
    }

    func read() {
        connection?.close()
        pendingAudit = nil
        status = .reading
        let connection = LineConnection(endpoint: target.endpoint)
        self.connection = connection
        awaiting = .hello
        connection.start { [weak self, weak connection] event in
            guard let self, let connection, self.connection === connection else { return }
            switch event {
            case .line(let data):
                self.receive(data, on: connection)
            case .closed(let reason):
                self.finish(.failed(reason ?? "The app closed the connection."))
            }
        }
        connection.send(["cmd": "hello"])
    }

    /// One reply per step: the hello proves the app is its bridge, then the check, then the tree.
    /// Each command runs only once the previous reply is in.
    private func receive(_ data: Data, on connection: LineConnection) {
        let decoder = JSONDecoder()
        let type = (try? decoder.decode(WireType.self, from: data))?.type
        switch awaiting {
        case .hello:
            // a11y.audit runs code in the app: sent only once the hello proves this is its bridge.
            guard let hello = try? decoder.decode(Hello.self, from: data), target.endpoint.accepts(hello) else {
                finish(.unavailable("This is not \(target.app)'s bridge: its hello lacks the app's proof."))
                return
            }
            guard hello.a11y == true else {
                finish(.unavailable("This build of \(target.app) has no accessibility check. Add hopi-a11y to its debug build."))
                return
            }
            awaiting = .audit
            connection.send(["cmd": "a11y.audit"])
        case .audit:
            // Audit replies are typed "a11y"; the tree's are "a11yTree".
            if type == "a11y", let audit = try? decoder.decode(A11yAudit.self, from: data) {
                pendingAudit = audit
                awaiting = .tree
                connection.send(["cmd": "a11y.tree"])
            } else {
                refused(data, "a11y.audit")
            }
        case .tree:
            if type == "a11yTree", let pendingAudit, let tree = try? decoder.decode(A11yTree.self, from: data) {
                apply(pendingAudit, tree)
                awaiting = .done
                finish(.ready)
            } else {
                refused(data, "a11y.tree")
            }
        case .done:
            break
        }
    }

    /// Ids are positions in one tree: the folds and the selection of the last tree mean nothing now.
    func apply(_ audit: A11yAudit, _ tree: A11yTree) {
        // Publish a complete pair. During refresh the old indices still address the old audit.
        self.audit = audit
        collapsed = []
        selected = nil
        notice = nil
        self.tree = tree
        let findings = audit.findings
        nodeOfFinding = Self.nodes(for: findings, in: tree.tree)
        var worst: [Int: AuditSeverity] = [:]
        for (index, node) in nodeOfFinding.enumerated() {
            guard let node else { continue }
            let level = findings[index].level
            if worst[node] != .error { worst[node] = level }
        }
        worstOfNode = worst
        revision += 1
    }

    /// The tree node each finding points at: its own `node` when that node has the same class and
    /// bounds, else the first node with both. Nil when none matches (the screen changed between the reads).
    nonisolated static func nodes(for findings: [A11yFinding], in nodes: [A11yNode]) -> [Int?] {
        var stale = 0
        var ids = findings.map { finding -> Int? in
            if let id = finding.node, nodes.indices.contains(id), nodes[id].matches(finding) {
                return id
            }
            stale += 1
            return nil
        }
        guard stale > 0 else { return ids }

        // A few scans cost less than hashing the whole tree. Bound the scans when the screen changed.
        if stale <= 16 {
            for i in ids.indices where ids[i] == nil {
                ids[i] = nodes.first(where: { $0.matches(findings[i]) })?.id
            }
            return ids
        }

        struct Key: Hashable {
            let className: String
            let bounds: [Int]
        }
        let firstID = Dictionary(nodes.lazy.map { (Key(className: $0.className, bounds: $0.bounds), $0.id) },
                                 uniquingKeysWith: { first, _ in first })
        for i in ids.indices where ids[i] == nil {
            let finding = findings[i]
            ids[i] = firstID[Key(className: finding.className, bounds: finding.bounds)]
        }
        return ids
    }

    /// Opens the folded nodes above a node, so that the node is one of the rows.
    private func unfold(_ id: Int) {
        guard let nodes = tree?.tree, nodes.indices.contains(id) else { return }
        var parent = nodes[id].parent
        while parent >= 0, nodes.indices.contains(parent) {
            collapsed.remove(parent)
            parent = nodes[parent].parent
        }
    }

    private func refused(_ data: Data, _ command: String) {
        let type = (try? JSONDecoder().decode(WireType.self, from: data))?.type
        if type == "error" {
            let message = (try? JSONDecoder().decode(WireError.self, from: data))?.message
            finish(.failed(message ?? "The app refused \(command)."))
        } else {
            finish(.failed("The app sent a reply this viewer cannot read."))
        }
    }

    private func finish(_ status: Status) {
        pendingAudit = nil
        self.status = status
        // Dropped before closing, so the cancel's own `closed` event is ignored.
        let done = connection
        connection = nil
        done?.close()
    }
}
