import SwiftUI

/// The attached app, chosen in the toolbar, seen five ways: its requests (the selected one in an
/// inspector on the right, with its rules one choice away), its performance, its analytics events,
/// its log lines and its screen's accessibility, the checks and the tree together. Glass is the system's:
/// toolbar, popover and inspector. Rows and bodies stay solid.
struct ContentView: View {
    @Bindable var viewer: Viewer

    var body: some View {
        content
            .toolbar {
                ToolbarItem(placement: .navigation) {
                    AppPicker(viewer: viewer)
                }
                if viewer.mode == .requests, viewer.session != nil {
                    ToolbarItem(placement: .navigation) {
                        Picker("Requests or rules", selection: $viewer.requestsPane) {
                            ForEach(Viewer.RequestsPane.allCases) { pane in
                                Text(pane.rawValue).tag(pane)
                            }
                        }
                        .pickerStyle(.segmented)
                        .labelsHidden()
                        .frame(width: 180)
                        .accessibilityIdentifier("requests-pane")
                    }
                }
                ToolbarItem(placement: .principal) {
                    Picker("View", selection: $viewer.mode) {
                        ForEach(Viewer.Mode.allCases) { mode in
                            Label(mode.rawValue, systemImage: mode.symbol).tag(mode)
                        }
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()
                    .accessibilityIdentifier("mode-picker")
                    .help("Requests, performance, analytics events, timeline or accessibility (⌘1 to ⌘5)")
                }
            }
            .toolbar(removing: .title)
            .task { await viewer.scan() }
            .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
                // Apps come and go while the viewer is in the background: look again on return.
                // (On macOS the scene phase stays active behind another app.)
                if viewer.disconnected { Task { await viewer.scan() } }
            }
    }

    @ViewBuilder
    private var content: some View {
        if let session = viewer.session {
            if case .closed(let reason) = session.status {
                ContentUnavailableView {
                    Label("Disconnected", systemImage: "bolt.horizontal.circle")
                } description: {
                    Text(reason ?? "The app closed the connection.")
                } actions: {
                    Button("Reconnect") { viewer.reconnect() }
                        .buttonStyle(.glassProminent)
                }
            } else {
                switch viewer.mode {
                case .requests:
                    // The list stays the root of the tab, as on main. The Requests | Rules picker
                    // lives in the toolbar: inside the content it squeezed the table.
                    switch viewer.requestsPane {
                    case .traffic:
                        RequestList(viewer: viewer, session: session)
                            .inspector(isPresented: inspectorShown) {
                                Group {
                                    inspectorContent(session)
                                }
                                .inspectorColumnWidth(min: 360, ideal: 440, max: 760)
                            }
                    case .rules:
                        RulesView(viewer: viewer, session: session)
                    }
                case .performance:
                    if let perf = viewer.perf {
                        PerfView(perf: perf)
                    }
                case .events:
                    if let events = viewer.events {
                        EventsView(events: events, session: session)
                    }
                case .logs:
                    if let logs = viewer.logs {
                        LogsView(viewer: viewer, logs: logs, session: session)
                            .id(ObjectIdentifier(session))
                    }
                case .accessibility:
                    if let accessibility = viewer.accessibility {
                        AccessibilityView(session: accessibility)
                    }
                }
            }
        } else if let refusal = viewer.refusal {
            ContentUnavailableView {
                Label("APKSim Host Trust Is Off", systemImage: "exclamationmark.shield")
            } description: {
                Text(refusal)
                    .accessibilityIdentifier("apksim-refusal")
            } actions: {
                Button("Look Again") { Task { await viewer.scan() } }
                    .disabled(viewer.scanning)
            }
        } else {
            ContentUnavailableView {
                Label(viewer.targets.isEmpty ? "No Apps Found" : "No App Selected", systemImage: "network")
            } description: {
                Text(viewer.targets.isEmpty
                     ? "Run a debug build with Hopi on an Android emulator, an iOS simulator or the JVM."
                     : "Choose an app in the toolbar.")
            } actions: {
                if viewer.targets.isEmpty {
                    Button("Look Again") { Task { await viewer.scan() } }
                        .disabled(viewer.scanning)
                }
            }
        }
    }

    /// One row: its detail. Two: the comparison, the older one as A. More: a hint.
    @ViewBuilder
    private func inspectorContent(_ session: Session) -> some View {
        let ids = viewer.selectedTransactions.sorted()
        switch ids.count {
        case 0:
            EmptyView()
        case 1:
            DetailView(session: session, id: ids[0]).id(ids[0])
        case 2:
            CompareView(session: session, viewer: viewer, a: ids[0], b: ids[1]).id(ids)
        default:
            ContentUnavailableView("Select One or Two", systemImage: "list.bullet.rectangle",
                                   description: Text("Select one request to inspect, or two to compare."))
        }
    }

    /// The inspector follows the selection; closing it clears the selection.
    private var inspectorShown: Binding<Bool> {
        Binding(get: { !viewer.selectedTransactions.isEmpty },
                set: { if !$0 { viewer.selectedTransactions = [] } })
    }
}
