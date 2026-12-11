import SwiftUI

/// The events the app passed to `HopiAnalytics.track`, newest at the bottom: the selected one's
/// params and extras side by side in an inspector, every value shown.
struct EventsView: View {
    let events: EventsSession
    let session: Session
    @State private var selection: AnalyticsEvent.ID?
    @State private var provider: String?
    @State private var search = ""

    private var visible: [AnalyticsEvent] {
        let query = search.trimmingCharacters(in: .whitespaces)
        return events.events.filter { (provider == nil || $0.provider == provider) && $0.matches(query) }
    }

    var body: some View {
        Group {
            switch events.status {
            case .unavailable(let message):
                ContentUnavailableView("No Analytics Events", systemImage: "chart.bar.doc.horizontal",
                                       description: Text(message))
            case .closed(let reason):
                ContentUnavailableView {
                    Label("Disconnected", systemImage: "bolt.horizontal.circle")
                } description: {
                    Text(reason ?? "The app closed the events stream.")
                } actions: {
                    Button("Reconnect") { events.start() }.buttonStyle(.glassProminent)
                }
            case .connecting, .live:
                table
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var table: some View {
        // Once per update, not once per use.
        let rows = visible
        return ScrollViewReader { proxy in
            Table(rows, selection: $selection) {
                TableColumn("Time") { event in
                    Text(Self.time(event.time))
                        .font(.callout.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
                .width(min: 84, ideal: 96, max: 110)
                TableColumn("Provider") { event in
                    Text(event.provider).lineLimit(1)
                }
                .width(min: 70, ideal: 100, max: 160)
                TableColumn("Event") { event in
                    Text(event.name).font(.system(.body, design: .monospaced)).lineLimit(1)
                }
                .width(min: 100, ideal: 180, max: 300)
                TableColumn("Values") { event in
                    Text(event.summary).foregroundStyle(.secondary).lineLimit(1).truncationMode(.tail)
                }
            }
            .tableStyle(.inset)
            .alternatingRowBackgrounds(.disabled)
            .accessibilityIdentifier("events-table")
            // Follow the newest event, unless one is open.
            .onChange(of: rows.last?.id) { _, last in
                guard let last, selection == nil else { return }
                proxy.scrollTo(last, anchor: .bottom)
            }
        }
        .overlay {
            if rows.isEmpty {
                if events.events.isEmpty {
                    ContentUnavailableView("Waiting for Events", systemImage: "antenna.radiowaves.left.and.right",
                                           description: Text("Events show up here as the app calls HopiAnalytics.track."))
                } else {
                    ContentUnavailableView.search(text: search)
                }
            }
        }
        .searchable(text: $search, placement: .toolbar, prompt: "Filter by name, provider or value")
        .inspector(isPresented: Binding(get: { selection != nil }, set: { if !$0 { selection = nil } })) {
            Group {
                if let event = events.events.first(where: { $0.id == selection }) {
                    AnalyticsEventDetail(event: event).id(event.id)
                }
            }
            .inspectorColumnWidth(min: 420, ideal: 520, max: 820)
        }
        .toolbar {
            ToolbarItem {
                Text(rows.count == events.events.count ? "\(rows.count) events" : "\(rows.count) of \(events.events.count) events")
                    .font(.callout.monospacedDigit())
                    .foregroundStyle(.secondary)
                    .fixedSize()
                    .accessibilityIdentifier("events-count")
            }
            .sharedBackgroundVisibility(.hidden)
            ToolbarItem {
                Menu {
                    Picker("Provider", selection: $provider) {
                        Text("All").tag(String?.none)
                        ForEach(Set(events.events.map(\.provider)).sorted(), id: \.self) { Text($0).tag(String?.some($0)) }
                    }
                    .pickerStyle(.inline)
                } label: {
                    Label("Provider", systemImage: provider == nil
                          ? "line.3.horizontal.decrease.circle" : "line.3.horizontal.decrease.circle.fill")
                }
                .accessibilityIdentifier("provider-filter")
                .help("Show only this provider's events")
            }
            ToolbarItem {
                Button {
                    let through = events.events.last?.seq ?? 0
                    Task {
                        if await session.clearEvents() {
                            events.removeAll(through: through)
                            selection = nil
                        }
                    }
                } label: {
                    Label("Clear", systemImage: "trash")
                }
                .help("Clear the app's events")
                .disabled(events.events.isEmpty)
            }
        }
    }

    private static func time(_ ms: Int64) -> String {
        Date(timeIntervalSince1970: Double(ms) / 1000)
            .formatted(.verbatim("\(hour: .twoDigits(clock: .twentyFourHour, hourCycle: .zeroBased)):\(minute: .twoDigits):\(second: .twoDigits).\(secondFraction: .fractional(3))",
                                 timeZone: .current, calendar: .current))
    }
}

/// One event: its params and its extras in two columns.
private struct AnalyticsEventDetail: View {
    let event: AnalyticsEvent

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: 2) {
                Text(event.name).font(.headline)
                Text("\(event.provider), event \(event.seq)").foregroundStyle(.secondary)
                if event.partial == true {
                    Label("A size limit cut some values.", systemImage: "scissors").foregroundStyle(.orange)
                }
            }
            .textSelection(.enabled)
            .padding(12)
            Divider()
            HStack(alignment: .top, spacing: 0) {
                column("Params", AnalyticsEvent.rows(event.params))
                Divider()
                column("Extras", AnalyticsEvent.rows(event.extras))
            }
        }
    }

    private func column(_ title: String, _ rows: [AnalyticsEvent.ValueRow]) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 10) {
                Text(title).font(.subheadline.weight(.semibold))
                if rows.isEmpty { Text("None").foregroundStyle(.secondary) }
                ForEach(rows) { row in
                    VStack(alignment: .leading, spacing: 1) {
                        Text(row.key).font(.caption).foregroundStyle(.secondary)
                        Text(row.value)
                            .font(.system(.callout, design: .monospaced))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .textSelection(.enabled)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
        }
    }
}
