import Foundation

// Include selection, the Copy Logs as JSON check and the Show Only tag lookup.
// Return the rows held by the button actions so the optimizer cannot discard them.
@inline(never)
func prepare(_ rows: [TimelineRow], ids: Set<TimelineRow.ID>) -> (rows: [TimelineRow], hasLogs: Bool, tag: String?) {
#if BASELINE
    let chosen = rows.filter { ids.contains($0.id) }
    let hasLogs = !Timeline.ndjson(chosen).isEmpty
#else
    let (chosen, hasLogs) = Timeline.menuSelection(rows, ids: ids)
#endif
    if chosen.count == 1, case .log(let line) = chosen[0] {
        return (chosen, hasLogs, line.tag)
    }
    return (chosen, hasLogs, nil)
}

func measure(_ name: String, rows: [TimelineRow], ids: Set<TimelineRow.ID>, tag: String? = nil) {
    let expected = rows.filter { ids.contains($0.id) }
    let hasLogs = !Timeline.ndjson(expected).isEmpty
    var times: [Double] = []
    for run in -3..<15 {
        let start = DispatchTime.now().uptimeNanoseconds
        let menu = prepare(rows, ids: ids)
        let elapsed = DispatchTime.now().uptimeNanoseconds - start
        precondition(menu.rows == expected && menu.hasLogs == hasLogs && menu.tag == tag)
        if run >= 0 { times.append(Double(elapsed) / 1_000_000) }
    }
    times.sort()
    print(name, "\(expected.count)/\(rows.count) selected",
          String(format: "p50 %.5f p90 %.5f ms", times[times.count / 2], times[times.count * 9 / 10]))
}

let base: Int64 = 1_787_654_321_000
for count in [100, 10_000] {
    let requests = (0..<count).map { i in
        Summary(id: Int64(i), method: "GET", url: "https://api.example.test/catalog/items/\(i)?page=1",
                code: 200, ms: 40, reqBytes: 0, resBytes: 512, state: .complete, source: "ktor",
                error: nil, rule: nil, applied: nil, startedAt: base + Int64(i * 250))
    }
    let events = (0..<count / 10).map { i in
        AnalyticsEvent(seq: Int64(i), time: base + Int64(i * 2500), provider: "app", name: "click",
                       params: ["row": .integer(Int64(i))], extras: [:], partial: false)
    }
    let lines = (0..<count / 2).map { i in
        LogLine(seq: Int64(i), time: base + Int64(i * 500), level: .info, tag: "App",
                message: "Loaded item list after refreshing token. Item count \(i) and scroll offset \(i) for catalog.",
                source: "logcat")
    }
    let rows = Timeline.rows(lines: lines, requests: requests, events: events, filter: .init())
    measure("all", rows: rows, ids: Set(rows.map(\.id)))
    measure("last log", rows: rows, ids: [TimelineRow.log(lines.last!).id], tag: "App")
    measure("no logs", rows: rows, ids: Set(rows.compactMap { row in
        if case .log = row { return nil }
        return row.id
    }))
}
