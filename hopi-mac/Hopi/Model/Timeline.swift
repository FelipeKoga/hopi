import Foundation

/// One row of the logs view: a log line, or a request or analytics event placed at its time.
nonisolated enum TimelineRow: Identifiable, Hashable, Sendable {
    case log(LogLine)
    case request(Summary)
    case event(AnalyticsEvent)

    var id: String {
        switch self {
        case .log(let line): "l\(line.seq)"
        case .request(let summary): "r\(summary.id)"
        case .event(let event): "e\(event.seq)"
        }
    }

    var time: Int64 {
        switch self {
        case .log(let line): line.time
        case .request(let summary): summary.startedAt ?? 0
        case .event(let event): event.time
        }
    }

    // Same tie breaks as the CLI, independent of arrival order across streams.
    var order: (Int64, Int, Int64) {
        switch self {
        case .log(let line): (time, 0, line.seq)
        case .request(let summary): (time, 1, summary.id)
        case .event(let event): (time, 2, event.seq)
        }
    }

    /// The tag column.
    var tag: String {
        switch self {
        case .log(let line): line.tag
        case .request: "HTTP"
        case .event(let event): event.provider
        }
    }

    /// The message column, on one line.
    var preview: String {
        switch self {
        case .log(let line):
            return String(line.message.prefix(400)).replacingOccurrences(of: "\n", with: " ⏎ ")
        case .request(let summary):
            var text = "\(summary.method) \(summary.url)"
            if summary.state == .pending { text += "  …" }
            if let code = summary.code { text += "  → \(code)" }
            if summary.state == .failed { text += "  failed" }
            if let ms = summary.ms { text += " · \(ms) ms" }
            return text
        case .event(let event):
            return "\(event.name)  \(event.summary.prefix(300))"
        }
    }

    /// The row as one line of text, for copy and for a text export.
    var text: String {
        let head = "\(Format.clock(time))  "
        switch self {
        case .log(let line): return head + "\(line.level.letter)  \(line.tag)  \(line.message)"
        default: return head + "·  \(tag)  \(preview)"
        }
    }
}

/// What the logs view shows: which rows, in what order, and what goes out on copy and export.
nonisolated enum Timeline {
    static let requestWindow = 10_000

    struct Filter: Equatable, Sendable {
        var levels: Set<LogLevel> = Set(LogLevel.allCases)
        var tag: String?
        var search = ""
        var logs = true
        var requests = true
        var events = true
    }

    // A necessary condition only. ASCII case pairs share a bit (even I/i, which
    // can overmatch in Turkish). Leave all possible hits and Unicode to Foundation.
    private static func letters(_ text: String) -> UInt32 {
        text.utf8.withContiguousStorageIfAvailable { bytes in
            var mask: UInt32 = 0
            for byte in bytes {
                guard byte < 128 else { return UInt32.max }
                let index = (byte | 32) &- 97
                if index < 26 { mask |= 1 &<< index }
            }
            return mask
        } ?? .max
    }

    /// The lines that pass [filter], with requests and events placed by their time. Levels and the
    /// tag narrow the log lines only; the search narrows everything.
    static func rows(lines: [LogLine], requests: [Summary], events: [AnalyticsEvent], filter: Filter) -> [TimelineRow] {
        let query = filter.search.trimmingCharacters(in: .whitespaces)
        let required = letters(query)
        func found(_ text: String) -> Bool {
            if required != 0, required != .max, letters(text) & required != required { return false }
            return text.localizedCaseInsensitiveContains(query)
        }
        var rows: [TimelineRow] = (filter.logs ? lines : []).compactMap { line in
            filter.levels.contains(line.level) && (filter.tag == nil || line.tag == filter.tag) && (query.isEmpty || found(line.tag) || found(line.message))
                ? .log(line) : nil
        }
        if filter.requests {
            // Without a start time (an older Hopi) a request has no place in the timeline.
            rows += requests.suffix(requestWindow).filter { $0.startedAt != nil && (query.isEmpty || found($0.method) || found($0.url)) }.map(TimelineRow.request)
        }
        if filter.events {
            rows += events.filter { query.isEmpty || found($0.name) || found($0.provider) || found($0.summary) }.map(TimelineRow.event)
        }
        rows.sort { $0.order < $1.order }
        return rows
    }

    /// A request or event near a moment, [offset] ms from it.
    struct Neighbor: Identifiable, Hashable, Sendable {
        let row: TimelineRow
        let offset: Int64
        var id: String { row.id }
    }

    /// The requests and events within [window] ms of [time], nearest first.
    static func around(_ time: Int64, requests: [Summary], events: [AnalyticsEvent], window: Int64 = 2000) -> [Neighbor] {
        let rows = requests.suffix(requestWindow).filter { $0.startedAt != nil }.map(TimelineRow.request) + events.map(TimelineRow.event)
        return rows.map { Neighbor(row: $0, offset: $0.time - time) }
            .filter { abs($0.offset) <= window }
            .sorted { abs($0.offset) < abs($1.offset) }
    }

    /// The first JSON object or array that runs to the end of [message], as sent; nil when there is none.
    static func embeddedJSON(_ message: String) -> String? {
        var from = message.startIndex
        // A few tries: `[tag] {…}` starts with a bracket that is not JSON.
        for _ in 0..<4 {
            guard let start = message[from...].firstIndex(where: { $0 == "{" || $0 == "[" }) else { return nil }
            let candidate = String(message[start...]).trimmingCharacters(in: .whitespacesAndNewlines)
            if candidate.count > 2, (try? JSONSerialization.jsonObject(with: Data(candidate.utf8))) != nil { return candidate }
            from = message.index(after: start)
        }
        return nil
    }

    /// Keep visible rows in table order and defer encoding until the user chooses Copy Logs as JSON.
    static func menuSelection(_ rows: [TimelineRow], ids: Set<TimelineRow.ID>) -> (rows: [TimelineRow], hasLogs: Bool) {
        var chosen: [TimelineRow] = []
        chosen.reserveCapacity(min(rows.count, ids.count))
        var hasLogs = false
        for row in rows where ids.contains(row.id) {
            chosen.append(row)
            if case .log = row { hasLogs = true }
        }
        return (chosen, hasLogs)
    }

    /// The log lines among [rows], one JSON object per line.
    static func ndjson(_ rows: [TimelineRow]) -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return rows.compactMap { row in
            guard case .log(let line) = row, let data = try? encoder.encode(line) else { return nil }
            return String(decoding: data, as: UTF8.self) + "\n"
        }.joined()
    }

    static func text(_ rows: [TimelineRow]) -> String {
        rows.map { $0.text + "\n" }.joined()
    }
}
