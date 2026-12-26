import AppKit
import SwiftUI

/// The attached app's requests, oldest first, filtered by search, status and HTTP method.
struct RequestList: View {
    let viewer: Viewer
    let session: Session

    var body: some View {
        // Export progress, focus and the popover can update without filtering the session again.
        let result = viewer.requestFilter.results(in: session.transactions, selected: viewer.selectedTransactions)
        RequestTable(viewer: viewer, session: session, result: result)
    }
}

private struct RequestTable: View {
    @Bindable var viewer: Viewer
    let session: Session
    let result: RequestResults
    @FocusState private var searchFocused: Bool
    @FocusState private var tableFocused: Bool
    @State private var showMore = false
    /// Requests written so far, while an export runs.
    @State private var exported: (done: Int, total: Int)?
    @State private var exportMessage: String?
    /// "Saved 12 requests to x.har", shown in place of the count for a few seconds.
    @State private var savedNote: String?

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                MethodFilters(filter: $viewer.requestFilter, showMore: $showMore, counts: result.counts,
                              matchingCount: result.matchingCount, more: result.more)
                if session.hello?.fullBodies == true {
                    Toggle("Full Bodies", isOn: Binding(get: { session.fullBodies }, set: session.setFullBodies))
                        .toggleStyle(.switch)
                        .controlSize(.small)
                        .fixedSize()
                        .padding(.trailing, 12)
                        .disabled(session.changingFullBodies)
                        .accessibilityIdentifier("full-bodies")
                        .accessibilityLabel("Capture full request and response bodies")
                        .help("Use more app memory to capture larger bodies on new requests in this session. Large bodies can still be truncated.")
                }
            }
            Divider()
            table
        }
        .onChange(of: result.selection, initial: true) { _, visible in
            if viewer.selectedTransactions != visible {
                viewer.selectedTransactions = visible
            } else if !visible.isEmpty && !searchFocused && !showMore {
                // Opening the inspector must leave arrow navigation in the table.
                tableFocused = true
            }
        }
        .searchable(text: $viewer.requestFilter.search, placement: .toolbar, prompt: "Filter by URL, method or status")
        .searchFocused($searchFocused)
        .onChange(of: showMore) { _, open in
            if open { searchFocused = false }
        }
        .onChange(of: viewer.findRequests) {
            showMore = false
            searchFocused = true
        }
        .alert("Export", isPresented: Binding(get: { exportMessage != nil }, set: { if !$0 { exportMessage = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(exportMessage ?? "")
        }
        .alert("Full Bodies", isPresented: Binding(
            get: { session.fullBodiesError != nil },
            set: { if !$0 { session.fullBodiesError = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(session.fullBodiesError ?? "")
        }
        .toolbar {
            ToolbarItem {
                Text(exported.map { "Exporting \($0.done) of \($0.total)…" } ?? savedNote ?? count)
                    .font(.callout.monospacedDigit())
                    .foregroundStyle(.secondary)
                    .fixedSize()
            }
            .sharedBackgroundVisibility(.hidden)
            ToolbarItem {
                Menu {
                    Picker("Status", selection: $viewer.requestFilter.status) {
                        ForEach(Viewer.StatusFilter.allCases) { Text($0.rawValue).tag($0) }
                    }
                    .pickerStyle(.inline)
                } label: {
                    Label("Status", systemImage: viewer.requestFilter.status == .all
                          ? "line.3.horizontal.decrease.circle" : "line.3.horizontal.decrease.circle.fill")
                }
                .accessibilityIdentifier("status-filter")
                .help("Show only these responses")
            }
            ToolbarItem {
                Menu {
                    ForEach(Export.Format.allCases) { format in
                        Button("Export as \(format.rawValue)…") { export(format, ids: result.rows.map(\.id)) }
                    }
                } label: {
                    Label("Export", systemImage: "square.and.arrow.up")
                }
                .accessibilityIdentifier("export")
                .help("Save the requests shown, in full, as HAR or NDJSON")
                .disabled(result.rows.isEmpty || exported != nil)
            }
            ToolbarItem {
                Button {
                    Task { await session.clear() }
                } label: {
                    Label("Clear", systemImage: "trash")
                }
                .help("Clear the app's requests (⌘K)")
                .disabled(result.total == 0)
            }
        }
    }

    private func export(_ format: Export.Format, ids: [Summary.ID]) {
        let panel = NSSavePanel()
        let stamp = Date().formatted(.verbatim("\(year: .defaultDigits)\(month: .twoDigits)\(day: .twoDigits)-\(hour: .twoDigits(clock: .twentyFourHour, hourCycle: .zeroBased))\(minute: .twoDigits)", timeZone: .current, calendar: .current))
        panel.nameFieldStringValue = "\(session.target.app)-\(stamp).\(format.fileExtension)"
        panel.canCreateDirectories = true
        guard panel.runModal() == .OK, let url = panel.url else { return }
        exported = (0, ids.count)
        Task {
            defer { exported = nil }
            do {
                let result = try await Export.write(format, ids: ids, session: session, to: url) { exported = ($0, ids.count) }
                exported = nil
                if result.gone > 0 {
                    exportMessage = "Saved \(result.written) requests to \(url.lastPathComponent). \(result.gone) were gone from the app."
                } else {
                    let note = "Saved \(result.written) to \(url.lastPathComponent)"
                    savedNote = note
                    try? await Task.sleep(for: .seconds(6))
                    if savedNote == note { savedNote = nil }
                }
            } catch {
                exportMessage = error.localizedDescription
            }
        }
    }

    private var count: String {
        let total = result.total
        let shown = result.rows.count
        let noun = total == 1 ? "request" : "requests"
        return shown == total ? "\(total) \(noun)" : "\(shown) of \(total) \(noun)"
    }

    private var table: some View {
        ScrollViewReader { proxy in
            rows
                .focused($tableFocused)
                .onAppear {
                    // A request opened from Timeline may be far above the end of the list.
                    if let id = result.selection.min() { proxy.scrollTo(id, anchor: .center) }
                }
                // Follow the newest request, unless one is open.
                .onChange(of: result.rows.last?.id) { _, last in
                    guard let last, result.selection.isEmpty else { return }
                    proxy.scrollTo(last, anchor: .bottom)
                }
        }
    }

    /// The table's selection. Leaving a multiple selection for one row, by mouse or by arrow, the
    /// table reports an empty selection although its own rows hold that one row (`Viewer.selection`).
    private var selection: Binding<Set<Summary.ID>> {
        Binding(get: { result.selection },
                set: { new in
                    viewer.selectedTransactions = Viewer.selection(from: result.selection, to: new,
                                                                   rowsSelected: tableSelection())
                })
    }

    /// The rows the table itself has selected.
    private func tableSelection() -> Set<Summary.ID> {
        guard let content = (NSApp.keyWindow ?? NSApp.mainWindow)?.contentView,
              let table = Self.firstTable(in: content) else { return [] }
        let rows = result.rows
        return Set(table.selectedRowIndexes.filter(rows.indices.contains).map { rows[$0].id })
    }

    private static func firstTable(in view: NSView) -> NSTableView? {
        if let table = view as? NSTableView { return table }
        for sub in view.subviews { if let found = firstTable(in: sub) { return found } }
        return nil
    }

    private var rows: some View {
        Table(result.rows, selection: selection) {
            TableColumn("Status") { StatusBadge(code: $0.code, state: $0.state) }
                .width(58)
            TableColumn("Method") { summary in
                Text(summary.method)
                    .font(.system(.callout, design: .monospaced).weight(.medium))
                    .foregroundStyle(.secondary)
            }
            .width(min: 52, ideal: 60, max: 80)
            TableColumn("Path") { summary in
                HStack(spacing: 6) {
                    PathText(url: summary.url)
                        .accessibilityIdentifier("request-path:\(summary.state.rawValue):\(summary.id)")
                    if let applied = summary.applied {
                        RuleTag(text: applied.replacingOccurrences(of: ",", with: " + "))
                            .accessibilityIdentifier("request-rule:\(summary.rule ?? 0)")
                    }
                }
            }
            .width(min: 140, ideal: 340)
            TableColumn("Host") { summary in
                Text(Format.host(summary.url))
                    .foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
            }
            .width(min: 70, ideal: 140, max: 240)
            TableColumn("Time") { summary in
                Text(summary.ms.map(Format.duration) ?? "…")
                    .font(.callout.monospacedDigit())
                    .foregroundStyle((summary.ms ?? 0) >= 1000 ? AnyShapeStyle(.orange) : AnyShapeStyle(.secondary))
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
            .width(min: 56, ideal: 64, max: 84)
            TableColumn("Size") { summary in
                Text(Format.bytes(summary.resBytes))
                    .font(.callout.monospacedDigit())
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
            .width(min: 64, ideal: 76, max: 96)
        }
        .contextMenu(forSelectionType: Summary.ID.self) { ids in
            if ids.count == 2 {
                Button("Compare") { viewer.selectedTransactions = ids }
            } else if ids.count == 1, let id = ids.first, let summary = result.rows.last(where: { $0.id == id }) {
                Button("Mock This Response…") {
                    viewer.draftMock = summary
                    viewer.requestsPane = .rules
                }
                .disabled(summary.state != .complete)
                Divider()
                Button("Copy URL") {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(summary.url, forType: .string)
                }
            }
        }
        .tableStyle(.inset)
        .alternatingRowBackgrounds(.disabled)
        .overlay {
            switch result.emptyState {
            case .waiting:
                ContentUnavailableView("Waiting for Requests", systemImage: "antenna.radiowaves.left.and.right",
                                       description: Text("Requests show up here as the app makes them."))
            case .noMatches:
                ContentUnavailableView {
                    Label("No Matching Requests", systemImage: "line.3.horizontal.decrease.circle")
                } description: {
                    Text("Try another method, status or search term.")
                } actions: {
                    Button("Reset Filters") { viewer.requestFilter = RequestFilter() }
                        .accessibilityIdentifier("request-reset-filters")
                        .help("Clear search, status and method filters and keep all requests")
                }
            case nil:
                EmptyView()
            }
        }
    }
}

/// Measure the chips with their counts and move overflow into More.
private struct MethodFilters: View {
    @Binding var filter: RequestFilter
    @Binding var showMore: Bool
    let counts: [String: Int]
    let matchingCount: Int
    let more: [String]
    @State private var directCount = RequestFilter.primary.count

    var body: some View {
        HStack(spacing: 6) {
            Button { filter.allMethods() } label: {
                label("All", count: matchingCount, selected: filter.methods.isEmpty)
            }
            .fixedSize()
            .accessibilityIdentifier("request-method-all")
            .accessibilityLabel("All methods")
            .accessibilityValue(requestCount(matchingCount))
            .accessibilityAddTraits(filter.methods.isEmpty ? .isSelected : [])
            .help("Show all methods and keep search and status filters")

            ViewThatFits(in: .horizontal) {
                direct(5)
                direct(4)
                direct(3)
                direct(2)
                direct(1)
                direct(0)
            }
            moreButton
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// More stays mounted when opening or closing the inspector changes the available width.
    private func direct(_ count: Int) -> some View {
        HStack(spacing: 6) {
            ForEach(RequestFilter.primary.prefix(count), id: \.self) { method in
                button(method)
            }
        }
        .fixedSize()
        .onAppear { directCount = count }
    }

    private var moreButton: some View {
        let methods = Array(RequestFilter.primary.dropFirst(directCount)) + more
        let active = methods.filter(filter.methods.contains).count
        return Button {
            showMore.toggle()
        } label: {
            HStack(spacing: 4) {
                Text("More")
                Text("\(active)").foregroundStyle(active > 0 ? Color.accentColor : .secondary)
                Image(systemName: "chevron.down").font(.caption2.bold())
            }
            .font(.system(.callout, design: .monospaced).weight(.medium))
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(active > 0 ? Color.accentColor.opacity(0.14) : .clear, in: .capsule)
            .overlay(Capsule().strokeBorder(Color.secondary.opacity(0.25)))
            .contentShape(.capsule)
        }
        .fixedSize()
        .accessibilityIdentifier("request-method-more")
        .accessibilityLabel("More HTTP methods")
        .accessibilityValue("\(active) selected")
        .help("Choose additional HTTP methods (\(active) selected)")
        .popover(isPresented: $showMore, arrowEdge: .bottom) {
            VStack(spacing: 0) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 5) {
                        ForEach(methods, id: \.self) { method in
                            button(method, expanded: true)
                        }
                    }
                    .padding(10)
                }
                .buttonStyle(.plain)
                .frame(maxHeight: 320)
                Divider()
                Button("Done") { showMore = false }
                    .keyboardShortcut(.cancelAction)
                    .accessibilityIdentifier("request-method-done")
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .padding(8)
            }
            .frame(width: 240)
            .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func button(_ method: String, expanded: Bool = false) -> some View {
        let selected = filter.methods.contains(method)
        let count = counts[method] ?? 0
        return Button {
            filter.toggle(method, isolate: NSEvent.modifierFlags.contains(.option))
        } label: {
            label(method, count: count, selected: selected, expanded: expanded)
        }
        .accessibilityIdentifier("request-method:\(method)")
        .accessibilityLabel(Text(method))
        .accessibilityValue(requestCount(count))
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityAction(named: Text("Show only \(method)")) { filter.toggle(method, isolate: true) }
        .help("Toggle \(method) requests. Option-click to show only \(method).")
    }

    private func requestCount(_ count: Int) -> Text {
        Text(count == 1 ? "1 request" : "\(count) requests")
    }

    private func label(_ title: String, count: Int, selected: Bool, expanded: Bool = false) -> some View {
        HStack(spacing: 4) {
            Image(systemName: "checkmark")
                .font(.caption.bold())
                .foregroundStyle(.tint)
                .opacity(selected ? 1 : 0)
            Text(title).fontWeight(.medium)
            if expanded { Spacer(minLength: 4) }
            Text("\(count)").foregroundStyle(.secondary).fixedSize()
        }
        .font(.system(.callout, design: .monospaced))
        .padding(.horizontal, 8)
        .padding(.vertical, 3)
        .background(selected ? Color.accentColor.opacity(0.14) : .clear, in: .capsule)
        .overlay(Capsule().strokeBorder(selected ? Color.accentColor.opacity(0.5) : Color.secondary.opacity(0.25)))
        .contentShape(.capsule)
    }
}

/// What a rule did to a request: `mock`, `fail`, `delay + edit-response`.
struct RuleTag: View {
    let text: String

    var body: some View {
        Text(text)
            .font(.caption2.weight(.semibold))
            .foregroundStyle(.purple)
            .padding(.horizontal, 6)
            .padding(.vertical, 1)
            .background(.purple.opacity(0.14), in: .capsule)
            .fixedSize()
            .help("Changed by a rule")
    }
}

/// The path in full color, its query dimmed.
private struct PathText: View {
    let url: String

    var body: some View {
        let path = Format.path(url)
        let split = path.firstIndex(of: "?")
        let base = split.map { String(path[..<$0]) } ?? path
        let query = split.map { String(path[$0...]) } ?? ""
        Text("\(base)\(Text(query).foregroundStyle(.tertiary))")
            .font(.system(.body, design: .monospaced))
            .lineLimit(1)
            .truncationMode(.middle)
    }
}

/// The status code as a small tinted pill: the only color in a row.
struct StatusBadge: View {
    let code: Int?
    let state: TransactionState

    var body: some View {
        Group {
            if state == .pending {
                ProgressView().controlSize(.mini)
            } else {
                Text(label)
                    .font(.system(.caption, design: .monospaced).weight(.semibold))
                    .foregroundStyle(color)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 2)
                    .background(color.opacity(0.15), in: .capsule)
            }
        }
        .frame(minWidth: 44, alignment: .leading)
    }

    private var label: String {
        state == .failed ? "ERR" : code.map(String.init) ?? "—"
    }

    private var color: Color { Self.color(code: code, state: state) }

    static func color(code: Int?, state: TransactionState) -> Color {
        if state == .failed { return .red }
        switch code ?? 0 {
        case 200..<300: return .green
        case 300..<400: return .blue
        case 400..<500: return .orange
        case 500..<600: return .red
        default: return .secondary
        }
    }
}
