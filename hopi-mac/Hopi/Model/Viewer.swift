import Foundation
import Observation

/// The window's state: the bridges found, the one attached, the filter.
@Observable
final class Viewer {
    enum StatusFilter: String, CaseIterable, Identifiable {
        case all = "All", success = "2xx", redirect = "3xx", client = "4xx", server = "5xx", failed = "Failed"
        var id: String { rawValue }

        func matches(_ s: Summary) -> Bool {
            switch self {
            case .all: true
            case .failed: s.state == .failed
            case .success: (200..<300).contains(s.code ?? 0)
            case .redirect: (300..<400).contains(s.code ?? 0)
            case .client: (400..<500).contains(s.code ?? 0)
            case .server: (500..<600).contains(s.code ?? 0)
            }
        }
    }

    enum Mode: String, CaseIterable, Identifiable {
        // Audit is last, after Logs, so that the earlier modes keep their shortcuts.
        case requests = "Requests", rules = "Rules", performance = "Performance", tree = "Tree", events = "Events", logs = "Logs", audit = "Audit"
        var id: String { rawValue }

        var symbol: String {
            switch self {
            case .requests: "list.bullet"
            case .rules: "slider.horizontal.3"
            case .performance: "gauge.with.dots.needle.33percent"
            case .tree: "accessibility"
            case .events: "chart.bar.doc.horizontal"
            case .logs: "text.alignleft"
            case .audit: "checklist"
            }
        }
    }

    var mode: Mode = .requests {
        didSet { if mode != oldValue { followMode() } }
    }
    /// Open while the performance view shows; its tail holds what this viewer started.
    private(set) var perf: PerfSession?
    /// Open while the tree view shows; the screen is read when it opens and on Refresh.
    private(set) var tree: TreeSession?
    /// Open while the audit view shows; the screen is checked when it opens and on Check Again.
    private(set) var audit: AuditSession?
    /// A finding whose node the tree view should select when it opens ("Show in Tree").
    @ObservationIgnored private var pendingFinding: A11yFinding?
    /// Open while the events view shows, and the logs view, which lines events up with its lines.
    private(set) var events: EventsSession?
    /// Open while the logs view shows.
    private(set) var logs: LogsSession?
    /// A mock to make from a request: set by "Mock This Response", read by the rules view.
    var draftMock: Summary?
    /// "Only differences" in the comparison: kept while the viewer is open, whatever pair is shown.
    var compareHideSame = false

    /// What `hopi viewer --app … --platform … --device …` asked for: attached as soon as a scan
    /// finds it, then forgotten, so later scans keep whatever is selected.
    @ObservationIgnored private var launch = LaunchTarget(arguments: ProcessInfo.processInfo.arguments)

    private(set) var targets: [Target] = []
    private(set) var scanning = false
    private(set) var session: Session?
    var selectedTarget: Target.ID? {
        didSet {
            // A choice made by hand wins over the app named at launch, even before it shows up.
            if !scanSelecting { launch = LaunchTarget(arguments: []) }
            if selectedTarget != oldValue { attach() }
        }
    }
    @ObservationIgnored private var scanSelecting = false
    /// The rows selected in the table: one opens its detail, two compare, more only a message.
    var selectedTransactions: Set<Summary.ID> = []

    /// What the table's new selection means. Leaving a multiple selection for one row (a click on a
    /// selected row, ↑ or ↓ onto one) is reported as an empty selection while the table's own rows
    /// hold that row: the row is what the user chose. An empty selection with no row held is a
    /// click on blank space.
    nonisolated static func selection(from old: Set<Summary.ID>, to new: Set<Summary.ID>,
                                      rowsSelected: Set<Summary.ID>) -> Set<Summary.ID> {
        if new.isEmpty, old.count > 1, !rowsSelected.isEmpty { return rowsSelected }
        return new
    }
    var search = ""
    /// Bumped by ⌘F; the list focuses its search field.
    var findRequests = 0
    var statusFilter: StatusFilter = .all

    var visibleTransactions: [Summary] {
        guard let session else { return [] }
        let query = search.trimmingCharacters(in: .whitespaces).lowercased()
        // Arrival order: new requests land at the bottom, so rows being read never move.
        return session.transactions.filter { summary in
            statusFilter.matches(summary) && (query.isEmpty
                || summary.url.lowercased().contains(query)
                || summary.method.lowercased() == query
                || summary.code.map(String.init) == query)
        }
    }

    func scan() async {
        guard !scanning else { return }
        scanning = true
        targets = await Discovery.scan()
        scanning = false
        scanSelecting = true
        defer { scanSelecting = false }
        if !launch.isEmpty {
            // The named app only: another one attached instead would read as the one asked for.
            guard let match = targets.first(where: launch.matches) else { return }
            launch = LaunchTarget(arguments: [])
            selectedTarget = match.id
            return
        }
        if selectedTarget == nil {
            selectedTarget = targets.first?.id
        } else if !targets.contains(where: { $0.id == selectedTarget }), session?.status != .live {
            // A probe that missed a live session (2 s timeout) does not tear it down.
            selectedTarget = targets.first?.id
        }
    }

    /// Scans again first: after an app restart its port, token or proof changed, and the last
    /// scan's endpoint would only fail.
    func reconnect() {
        Task {
            let before = selectedTarget
            await scan()
            // A scan that changed the selection attached already.
            if selectedTarget == before { attach() }
        }
    }

    private func attach() {
        session?.stop()
        session = nil
        perf?.stop()
        perf = nil
        tree?.stop()
        tree = nil
        audit?.stop()
        audit = nil
        events?.stop()
        events = nil
        logs?.stop()
        logs = nil
        selectedTransactions = []
        guard let target = targets.first(where: { $0.id == selectedTarget }) else { return }
        let session = Session(target: target)
        self.session = session
        session.start()
        followMode()
    }

    private func followTree() {
        guard mode == .tree, let session else {
            tree?.stop()
            tree = nil
            return
        }
        guard tree == nil else { return }
        let tree = TreeSession(target: session.target)
        self.tree = tree
        if let finding = pendingFinding {
            tree.focus(finding)
            pendingFinding = nil
        }
        tree.read()
    }

    private func followAudit() {
        guard mode == .audit, let session else {
            audit?.stop()
            audit = nil
            return
        }
        guard audit == nil else { return }
        let audit = AuditSession(target: session.target)
        self.audit = audit
        audit.read()
    }

    /// "Show in Tree": the tree view opens on the node the finding points at.
    func showInTree(_ finding: A11yFinding) {
        pendingFinding = finding
        mode = .tree
    }

    private func followEvents() {
        guard mode == .events || mode == .logs, let session else {
            events?.stop()
            events = nil
            return
        }
        guard events == nil else { return }
        let events = EventsSession(target: session.target)
        self.events = events
        events.start()
    }

    private func followLogs() {
        guard mode == .logs, let session else {
            logs?.stop()
            logs = nil
            return
        }
        guard logs == nil else { return }
        let logs = LogsSession(target: session.target)
        self.logs = logs
        logs.start()
    }

    /// Opens the perf tail when the performance view shows, and closes it otherwise.
    private func followMode() {
        followTree()
        followAudit()
        followEvents()
        followLogs()
        guard mode == .performance, let session else {
            perf?.stop()
            perf = nil
            return
        }
        guard perf == nil else { return }
        let perf = PerfSession(target: session.target)
        self.perf = perf
        perf.start()
    }
}

/// The target named on the command line, as `hopi viewer` passes it through `open --args`:
/// `--app <id>`, `--platform android|ios|jvm`, `--device <serial or UDID>` (also `--flag=value`).
nonisolated struct LaunchTarget: Sendable, Equatable {
    var app: String?
    var platform: String?
    var device: String?

    init(arguments: [String]) {
        var values: [String: String] = [:]
        var index = 0
        while index < arguments.count {
            let argument = arguments[index]
            index += 1
            guard argument.hasPrefix("--") else { continue }
            if let equals = argument.firstIndex(of: "=") {
                values[String(argument[..<equals])] = String(argument[argument.index(after: equals)...])
            } else if index < arguments.count, !arguments[index].hasPrefix("--") {
                values[argument] = arguments[index]
                index += 1
            }
        }
        app = values["--app"]
        platform = values["--platform"]
        device = values["--device"]
    }

    var isEmpty: Bool { app == nil && platform == nil && device == nil }

    func matches(_ target: Target) -> Bool {
        if let app, target.app != app { return false }
        if let platform {
            let kinds: Set<Target.Kind> = switch platform {
            case "android": [.android]
            case "ios": [.iphone, .simulator]
            case "jvm": [.jvm]
            default: []
            }
            if !kinds.contains(target.kind) { return false }
        }
        // Android ids are `android:<serial>:<app>`, USB iPhones `usb:<udid>:<app>`, a simulator's
        // its bridge.json path under `Devices/<udid>/`.
        if let device, !target.id.contains(":\(device):"), !target.id.contains("/\(device)/") { return false }
        return true
    }
}
