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
        // Accessibility is last, so that the earlier modes keep their shortcuts.
        case requests = "Requests", performance = "Performance", events = "Events", logs = "Timeline", accessibility = "Accessibility"
        var id: String { rawValue }

        var symbol: String {
            switch self {
            case .requests: "list.bullet"
            case .performance: "gauge.with.dots.needle.33percent"
            case .events: "chart.bar.doc.horizontal"
            case .logs: "text.alignleft"
            case .accessibility: "accessibility"
            }
        }
    }

    /// What the requests mode shows: the traffic, or the app's rules, as a choice inside Requests.
    enum RequestsPane: String, CaseIterable, Identifiable {
        case traffic = "Requests", rules = "Rules"
        var id: String { rawValue }
    }

    var mode: Mode = .requests {
        didSet { if mode != oldValue { followMode() } }
    }
    var requestsPane: RequestsPane = .traffic
    /// Open while the performance view shows; its tail holds what this viewer started.
    private(set) var perf: PerfSession?
    /// Open while the accessibility view shows; the screen is checked and read when it opens and on Read Again.
    private(set) var accessibility: AccessibilitySession?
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
    /// Why no app can be found: an APKSim device the host detected while host trust is off; nil otherwise.
    private(set) var refusal: String?
    private(set) var session: Session?
    var selectedTarget: Target.ID? {
        didSet {
            // A choice made by hand wins over the app named at launch, even before it shows up.
            if !scanSelecting { launch = LaunchTarget(arguments: []) }
            if selectedTarget != oldValue { attach() }
        }
    }
    @ObservationIgnored private var scanSelecting = false
    @ObservationIgnored private var runningScan: Task<Void, Never>?
    @ObservationIgnored private let discover: @Sendable () async -> [Target]
    @ObservationIgnored private let refuse: @Sendable () async -> String?

    init(discover: @escaping @Sendable () async -> [Target] = { await Discovery.scan() },
         refuse: @escaping @Sendable () async -> String? = { await Discovery.refusal() }) {
        self.discover = discover
        self.refuse = refuse
    }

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
    var requestFilter = RequestFilter()
    /// Bumped by ⌘F; the list focuses its search field.
    var findRequests = 0

    /// Timeline can show requests hidden by filters or the Rules pane.
    func openRequest(_ summary: Summary) {
        requestFilter.reveal(summary)
        selectedTransactions = [summary.id]
        requestsPane = .traffic
        mode = .requests
    }

    /// One scan at a time: a call made during one waits for it.
    func scan() async {
        if let runningScan { return await runningScan.value }
        let task = Task {
            await findTargets()
            runningScan = nil
        }
        runningScan = task
        await task.value
    }

    private func findTargets() async {
        scanning = true
        targets = await discover()
        refusal = targets.isEmpty ? await refuse() : nil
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
        } else if let session, session.status != .live, let match = Self.match(for: session.target, in: targets) {
            // A probe that missed a live session (2 s timeout) does not tear it down.
            if match.id != selectedTarget {
                selectedTarget = match.id
            } else if case .closed = session.status {
                attach()
            }
        }
        // Not found: the selection stays. Another app attached instead would read as the one chosen.
    }

    /// [target] in a new scan: the same id, or the same app in the new container it has after a reinstall on
    /// the same simulator. A restarted JVM app has a new id (its pid) that nothing ties to the old one, so it
    /// is chosen by hand; a guess could attach to another process.
    nonisolated static func match(for target: Target, in targets: [Target]) -> Target? {
        if let same = targets.first(where: { $0.id == target.id }) { return same }
        guard target.kind == .simulator, let udid = simulator(target) else { return nil }
        return targets.first { $0.kind == .simulator && $0.app == target.app && simulator($0) == udid }
    }

    /// The simulator's UDID in a target's path, `…/Devices/<udid>/…`.
    private nonisolated static func simulator(_ target: Target) -> Substring? {
        let parts = target.id.split(separator: "/")
        guard let devices = parts.firstIndex(of: "Devices"), devices + 1 < parts.count else { return nil }
        return parts[devices + 1]
    }

    /// Scans again first: after an app restart its port, token or proof changed, and the last
    /// scan's endpoint would only fail.
    func reconnect() {
        Task {
            let before = session
            // A scan already running may have looked at the app before it was back: wait, then look again.
            await runningScan?.value
            await scan()
            // The scan may have attached already. With the app not found, the closed session stays, so
            // that Reconnect is still there when the app is back.
            if session === before, targets.contains(where: { $0.id == selectedTarget }) { attach() }
        }
    }

    /// Nothing attached, or what was attached is gone.
    var disconnected: Bool {
        guard let session else { return true }
        if case .closed = session.status { return true }
        return false
    }

    private func attach() {
        session?.stop()
        session = nil
        perf?.stop()
        perf = nil
        accessibility?.stop()
        accessibility = nil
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

    private func followAccessibility() {
        guard mode == .accessibility, let session else {
            accessibility?.stop()
            accessibility = nil
            return
        }
        guard accessibility == nil else { return }
        let accessibility = AccessibilitySession(target: session.target)
        self.accessibility = accessibility
        accessibility.read()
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
        followAccessibility()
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

/// An empty set means All, including methods the app has yet to send.
struct RequestFilter {
    static let primary = ["GET", "POST", "PUT", "PATCH", "DELETE"]
    private static let secondary = ["HEAD", "OPTIONS", "CONNECT", "TRACE"]

    var search = ""
    var status: Viewer.StatusFilter = .all
    private(set) var methods: Set<String> = []

    mutating func toggle(_ method: String, isolate: Bool = false) {
        if isolate {
            methods = [method]
        } else if methods.contains(method) {
            methods.remove(method)
        } else {
            methods.insert(method)
        }
    }

    mutating func allMethods() {
        methods.removeAll()
    }

    mutating func reveal(_ summary: Summary) {
        if !matchesSearch(summary, query: query) { search = "" }
        if !status.matches(summary) { status = .all }
        if !methods.contains(summary.method) { allMethods() }
    }

    private var query: String { search.trimmingCharacters(in: .whitespaces).lowercased() }

    private func matchesSearch(_ summary: Summary, query: String) -> Bool {
        query.isEmpty || summary.url.lowercased().contains(query)
            || summary.method.lowercased() == query || summary.code.map(String.init) == query
    }

    /// Discover methods before search and status, count before method selection, keep session order.
    func results(in transactions: [Summary], selected: Set<Summary.ID> = []) -> RequestResults {
        let query = self.query
        var result = RequestResults(total: transactions.count)
        for summary in transactions {
            let matches = status.matches(summary) && matchesSearch(summary, query: query)
            result.counts[summary.method, default: 0] += matches ? 1 : 0
            guard matches else { continue }
            result.matchingCount += 1
            guard methods.isEmpty || methods.contains(summary.method) else { continue }
            result.rows.append(summary)
            if selected.contains(summary.id) { result.selection.insert(summary.id) }
        }
        // A selected custom method stays available across Clear, even before its next request.
        let other = Set(result.counts.keys).union(methods).subtracting(Self.primary).subtracting(Self.secondary)
        result.more = Self.secondary + other.sorted()
        return result
    }
}

struct RequestResults {
    let total: Int
    var matchingCount = 0
    var counts: [String: Int] = [:]
    var more: [String] = []
    var rows: [Summary] = []
    var selection: Set<Summary.ID> = []

    enum EmptyState { case waiting, noMatches }

    var emptyState: EmptyState? {
        guard rows.isEmpty else { return nil }
        return total == 0 ? .waiting : .noMatches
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
        // Android ids are `android:<serial>:<app>` (`:avd=<name>` added on an emulator), USB iPhones
        // `usb:<udid>:<app>`, a simulator's its bridge.json path under `Devices/<udid>/`.
        if let device, !target.id.contains(":\(device):"), !target.id.contains("/\(device)/") { return false }
        return true
    }
}
