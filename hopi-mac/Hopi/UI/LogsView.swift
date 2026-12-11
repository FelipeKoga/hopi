import SwiftUI

/// The app's log lines in time order, with its requests and analytics events among them: level
/// chips, a tag filter, search, follow mode, and the selected row in an inspector.
struct LogsView: View {
    @Bindable var viewer: Viewer
    let logs: LogsSession
    let session: Session
    @State private var selection: Set<TimelineRow.ID> = []
    @State private var filter = Timeline.Filter()
    @State private var follow = true
    @FocusState private var searching: Bool

    var body: some View {
        Group {
            switch logs.status {
            case .unavailable(let message):
                ContentUnavailableView("No Logs", systemImage: "text.alignleft", description: Text(message))
            case .closed(let reason):
                ContentUnavailableView {
                    Label("Disconnected", systemImage: "bolt.horizontal.circle")
                } description: {
                    Text(reason ?? "The app closed the logs stream.")
                } actions: {
                    Button("Reconnect") { logs.start() }.buttonStyle(.glassProminent)
                }
            case .connecting, .live:
                timeline
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var events: [AnalyticsEvent] { viewer.events?.events ?? [] }

    private var timeline: some View {
        // Once per update, not once per use.
        let rows = Timeline.rows(lines: logs.lines, requests: session.transactions, events: events, filter: filter)
        return VStack(spacing: 0) {
            chips
            Divider()
            table(rows)
        }
        .searchable(text: $filter.search, placement: .toolbar, prompt: "Search tag, message or URL")
        .searchFocused($searching)
        .onChange(of: viewer.findRequests) { searching = true }
        .inspector(isPresented: Binding(get: { selection.count == 1 }, set: { if !$0 { selection = [] } })) {
            Group {
                if selection.count == 1, let row = row(selection.first!) {
                    inspector(row)
                }
            }
            .inspectorColumnWidth(min: 380, ideal: 480, max: 820)
        }
        .toolbar { toolbar(rows) }
    }

    /// The row with this id, whether or not the filters show it now.
    private func row(_ id: TimelineRow.ID) -> TimelineRow? {
        guard let number = Int64(id.dropFirst()) else { return nil }
        switch id.first {
        case "l": return logs.lines.first { $0.seq == number }.map(TimelineRow.log)
        case "r": return session.transactions.first { $0.id == number }.map(TimelineRow.request)
        default: return events.first { $0.seq == number }.map(TimelineRow.event)
        }
    }

    // MARK: Chips

    private var chips: some View {
        let counts = logs.lines.reduce(into: [LogLevel: Int]()) { $0[$1.level, default: 0] += 1 }
        return ScrollView(.horizontal) {
            HStack(spacing: 6) {
                ForEach(LogLevel.allCases) { level in
                    Chip(title: level.title, count: counts[level] ?? 0, color: level.color,
                         on: filter.levels.contains(level)) {
                        // ⌥-click keeps only this level.
                        if NSEvent.modifierFlags.contains(.option) {
                            filter.levels = [level]
                        } else if filter.levels.contains(level) {
                            filter.levels.remove(level)
                        } else {
                            filter.levels.insert(level)
                        }
                    }
                    .help("Show \(level.rawValue) lines; ⌥-click for only these")
                }
                if filter.levels.count < LogLevel.allCases.count {
                    Button("All Levels") { filter.levels = Set(LogLevel.allCases) }
                        .buttonStyle(.link)
                }
                Divider().frame(height: 16).padding(.horizontal, 4)
                Chip(title: "HTTP", count: session.transactions.count, color: .teal, on: filter.requests) {
                    filter.requests.toggle()
                }
                .help("Place the app's requests among the lines, by start time")
                Chip(title: "Events", count: events.count, color: .indigo, on: filter.events) {
                    filter.events.toggle()
                }
                .help("Place the app's analytics events among the lines, by time")
                .disabled(events.isEmpty)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
        }
        .scrollIndicators(.never)
    }

    // MARK: Table

    private func table(_ rows: [TimelineRow]) -> some View {
        ScrollViewReader { proxy in
            Table(rows, selection: $selection) {
                TableColumn("Time") { row in
                    Text(Format.clock(row.time))
                        .font(.callout.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
                .width(min: 90, ideal: 96, max: 110)
                TableColumn("Level") { row in
                    Badge(row: row)
                }
                .width(40)
                TableColumn("Tag") { row in
                    Text(row.tag).fontWeight(.medium).lineLimit(1).foregroundStyle(.secondary)
                }
                .width(min: 80, ideal: 140, max: 260)
                TableColumn("Message") { row in
                    Text(row.preview)
                        .font(.system(.callout, design: .monospaced))
                        .foregroundStyle(row.messageColor)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }
            .tableStyle(.inset)
            .alternatingRowBackgrounds(.disabled)
            .accessibilityIdentifier("logs-table")
            .contextMenu(forSelectionType: TimelineRow.ID.self) { ids in
                let chosen = rows.filter { ids.contains($0.id) }
                Button("Copy") { copy(Timeline.text(chosen)) }
                Button("Copy as JSON") { copy(Timeline.ndjson(chosen)) }
                    .disabled(Timeline.ndjson(chosen).isEmpty)
                if chosen.count == 1, case .log(let line) = chosen[0] {
                    Divider()
                    Button("Show Only “\(line.tag)”") { filter.tag = line.tag }
                }
            }
            .onCopyCommand {
                [NSItemProvider(object: Timeline.text(rows.filter { selection.contains($0.id) }) as NSString)]
            }
            // Reading a row holds the list still.
            .onChange(of: selection) { _, now in
                if !now.isEmpty { follow = false }
            }
            // By count too: lines read late land above a newer request, so the last row stays.
            .onChange(of: "\(rows.count) \(rows.last?.id ?? "")") {
                if follow, let last = rows.last?.id { scroll(proxy, to: last) }
            }
            .onChange(of: follow) { _, now in
                if now, let last = rows.last?.id {
                    selection = []
                    scroll(proxy, to: last)
                }
            }
            .onAppear {
                if follow, let last = rows.last?.id { scroll(proxy, to: last) }
            }
        }
        .overlay {
            if rows.isEmpty {
                if logs.lines.isEmpty {
                    ContentUnavailableView("Waiting for Logs", systemImage: "antenna.radiowaves.left.and.right",
                                           description: Text("Lines show up here as the app logs them."))
                } else {
                    ContentUnavailableView("No Matching Lines", systemImage: "line.3.horizontal.decrease.circle",
                                           description: Text("Change the levels, the tag or the search."))
                }
            }
        }
    }

    /// On the next turn of the main loop: during this update the table does not have the new rows
    /// yet, so it would stop short of them, and AppKit warns about reentrancy.
    private func scroll(_ proxy: ScrollViewProxy, to id: TimelineRow.ID) {
        Task { proxy.scrollTo(id, anchor: .bottom) }
    }

    // MARK: Toolbar

    @ToolbarContentBuilder
    private func toolbar(_ rows: [TimelineRow]) -> some ToolbarContent {
        let shown = rows.count { if case .log = $0 { true } else { false } }
        ToolbarItem {
            Text(shown == logs.lines.count ? "\(shown) lines" : "\(shown) of \(logs.lines.count) lines")
                .font(.callout.monospacedDigit())
                .foregroundStyle(.secondary)
                .fixedSize()
                .help(logs.missed > 0 ? "\(logs.missed) lines left the app's ring before this viewer read them" : "")
                .accessibilityIdentifier("logs-count")
        }
        .sharedBackgroundVisibility(.hidden)
        ToolbarItem {
            Toggle(isOn: $follow) { Label("Follow", systemImage: "arrow.down.to.line") }
                .help("Keep the newest line in view")
                .accessibilityIdentifier("logs-follow")
        }
        ToolbarItem {
            Menu {
                Picker("Tag", selection: $filter.tag) {
                    Text("All Tags").tag(String?.none)
                    ForEach(Set(logs.lines.map(\.tag)).sorted(), id: \.self) { Text($0).tag(String?.some($0)) }
                }
                .pickerStyle(.inline)
            } label: {
                Label("Tag", systemImage: filter.tag == nil ? "tag" : "tag.fill")
            }
            .accessibilityIdentifier("logs-tag-filter")
            .help("Show only one tag's lines")
        }
        ToolbarItem {
            Menu {
                Button("Export as Text…") { export(Timeline.text(rows), name: "logs.log") }
                Button("Export as NDJSON…") { export(Timeline.ndjson(rows), name: "logs.ndjson") }
            } label: {
                Label("Export", systemImage: "square.and.arrow.up")
            }
            .help("Save the shown lines to a file")
            .disabled(rows.isEmpty)
        }
        ToolbarItem {
            Button {
                let through = logs.newestSeq
                Task {
                    if await session.clearLogs() {
                        logs.removeAll(through: through)
                        selection = []
                    }
                }
            } label: {
                Label("Clear", systemImage: "trash")
            }
            .help("Clear the app's log lines")
            .disabled(logs.lines.isEmpty)
        }
    }

    // MARK: Inspector

    @ViewBuilder
    private func inspector(_ row: TimelineRow) -> some View {
        switch row {
        case .log(let line):
            LogDetail(line: line,
                      neighbors: Timeline.around(line.time, requests: session.transactions, events: events),
                      open: open)
        case .request(let summary):
            VStack(alignment: .leading, spacing: 10) {
                Text("\(summary.method) request \(summary.id)").font(.headline)
                Text(summary.url).font(.system(.callout, design: .monospaced)).textSelection(.enabled)
                Text([summary.state.rawValue, summary.code.map(String.init), summary.ms.map { Format.duration($0) }]
                    .compactMap { $0 }.joined(separator: " · "))
                    .foregroundStyle(.secondary)
                Button("Open in Requests") { open(row) }
                Spacer()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
        case .event(let event):
            AnalyticsEventDetail(event: event)
        }
    }

    private func open(_ row: TimelineRow) {
        switch row {
        case .request(let summary):
            viewer.selectedTransactions = [summary.id]
            viewer.mode = .requests
        case .event:
            viewer.mode = .events
        case .log:
            selection = [row.id]
        }
    }

    // MARK: Copy and export

    private func copy(_ text: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
    }

    private func export(_ text: String, name: String) {
        let panel = NSSavePanel()
        panel.nameFieldStringValue = name
        panel.begin { response in
            guard response == .OK, let url = panel.url else { return }
            do {
                try Data(text.utf8).write(to: url, options: .atomic)
            } catch {
                NSAlert(error: error).runModal()
            }
        }
    }
}

extension LogLevel {
    var color: Color {
        switch self {
        case .verbose: .gray
        case .debug: .blue
        case .info: .green
        case .warn: .orange
        case .error: .red
        case .fatal: .purple
        }
    }
}

private extension TimelineRow {
    var color: Color {
        switch self {
        case .log(let line): line.level.color
        case .request: .teal
        case .event: .indigo
        }
    }

    var messageColor: Color {
        switch self {
        case .log(let line):
            switch line.level {
            case .error, .fatal: .red
            case .warn: .orange
            case .verbose: .secondary
            default: .primary
            }
        case .request, .event: color
        }
    }
}

/// The level's letter on its color; a request or event shows a symbol instead.
private struct Badge: View {
    let row: TimelineRow

    var body: some View {
        Group {
            switch row {
            case .log(let line): Text(line.level.letter)
            case .request: Image(systemName: "arrow.up.arrow.down")
            case .event: Image(systemName: "chart.bar.fill")
            }
        }
        .font(.caption.weight(.bold).monospaced())
        .foregroundStyle(row.color)
        .frame(width: 22, height: 16)
        .background(row.color.opacity(0.16), in: .rect(cornerRadius: 4))
        .accessibilityLabel(label)
    }

    private var label: String {
        switch row {
        case .log(let line): line.level.rawValue
        case .request: "request"
        case .event: "event"
        }
    }
}

/// A filter that is on or off, with how many rows it stands for.
private struct Chip: View {
    let title: String
    let count: Int
    let color: Color
    let on: Bool
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) {
            HStack(spacing: 5) {
                Circle().fill(on ? color : Color.secondary.opacity(0.4)).frame(width: 7, height: 7)
                Text(title)
                Text("\(count)").monospacedDigit().foregroundStyle(.secondary)
            }
            .font(.callout)
            .padding(.horizontal, 10)
            .padding(.vertical, 3)
            .background(on ? color.opacity(0.14) : Color.clear, in: .capsule)
            .overlay(Capsule().strokeBorder(on ? color.opacity(0.35) : Color.secondary.opacity(0.25)))
            .opacity(on ? 1 : 0.6)
            .contentShape(.capsule)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
        .accessibilityIdentifier("chip-\(title.lowercased())")
    }
}

/// One line in full: its message, the JSON inside it re-indented, and what happened around it.
/// Text selection is set on the texts only: around the neighbor buttons it made SwiftUI recurse
/// on an accessibility label query, and the viewer crashed.
private struct LogDetail: View {
    let line: LogLine
    let neighbors: [Timeline.Neighbor]
    let open: (TimelineRow) -> Void
    @State private var position = ScrollPosition(edge: .top)

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 8) {
                        Badge(row: .log(line))
                        Text(line.tag).font(.headline)
                    }
                    Text("\(line.level.title) · \(Format.clock(line.time)) · \(line.source)"
                         + (line.tid.map { " · thread \($0)" } ?? "") + " · line \(line.seq)")
                        .font(.callout.monospacedDigit())
                        .foregroundStyle(.secondary)
                    if line.truncated == true {
                        Label("The app cut this message at its size limit.", systemImage: "scissors")
                            .foregroundStyle(.orange)
                    }
                }
                .textSelection(.enabled)
                section("Message", line.message)
                if let json = Timeline.embeddedJSON(line.message) {
                    section("JSON", json: Format.reindent(json) ?? json)
                }
                if !neighbors.isEmpty {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Within 2 seconds").font(.subheadline.weight(.semibold))
                        ForEach(neighbors.prefix(12)) { neighbor in
                            Button { open(neighbor.row) } label: {
                                HStack(spacing: 8) {
                                    Text(neighbor.offset >= 0 ? "+\(neighbor.offset) ms" : "−\(-neighbor.offset) ms")
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                        .frame(width: 66, alignment: .trailing)
                                    Badge(row: neighbor.row)
                                    Text(neighbor.row.preview).font(.callout).lineLimit(1).truncationMode(.middle)
                                    Spacer(minLength: 0)
                                }
                                .contentShape(.rect)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
        }
        .scrollPosition($position)
        // Another line starts at its top. Not `.id(line)`: replacing the selectable text with new
        // views also ended in the accessibility recursion.
        .onChange(of: line.seq) { position.scrollTo(edge: .top) }
        .accessibilityIdentifier("log-detail")
    }

    private func section(_ title: String, _ text: String) -> some View {
        section(title, text, Text(text))
    }

    private func section(_ title: String, json: String) -> some View {
        // Colored by the same rules as a response body.
        section(title, json, Text(AttributedString(JSONHighlight.highlight(json))))
    }

    private func section(_ title: String, _ raw: String, _ text: Text) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(title).font(.subheadline.weight(.semibold))
                Spacer()
                Button("Copy", systemImage: "doc.on.doc") {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(raw, forType: .string)
                }
                .labelStyle(.iconOnly)
                .buttonStyle(.borderless)
                .help("Copy the \(title.lowercased())")
            }
            text
                .textSelection(.enabled)
                .font(.system(.callout, design: .monospaced))
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(8)
                .background(.quaternary.opacity(0.5), in: .rect(cornerRadius: 8))
        }
    }
}
