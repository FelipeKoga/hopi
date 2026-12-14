import XCTest
@testable import Hopi

final class LogsTests: XCTestCase {
    private func line(_ seq: Int64, _ time: Int64, _ level: LogLevel = .info, tag: String = "App", _ message: String = "m") -> LogLine {
        LogLine(seq: seq, time: time, level: level, tag: tag, message: message, source: "app")
    }

    private func request(_ id: Int64, at: Int64?, url: String = "https://api.test/items") -> Summary {
        Summary(id: id, method: "GET", url: url, code: 200, ms: 12, reqBytes: 0, resBytes: 2, state: .complete,
                source: "ktor", error: nil, rule: nil, applied: nil, startedAt: at)
    }

    func testDecodesTheBridgesLine() throws {
        let data = Data(#"{"type":"log","seq":3,"time":1000,"level":"warn","tag":"Net","message":"a\nb","source":"logcat","tid":9,"truncated":true}"#.utf8)
        let line = try JSONDecoder().decode(LogLine.self, from: data)
        XCTAssertEqual(line.level, .warn)
        XCTAssertEqual(line.message, "a\nb")
        XCTAssertEqual(line.tid, 9)
        XCTAssertEqual(line.truncated, true)
        XCTAssertTrue(LogLevel.debug < LogLevel.fatal)
    }

    func testRequestsAreSummariesWithOrWithoutAStartTime() throws {
        let old = Data(#"{"type":"transaction","id":1,"method":"GET","url":"u","reqBytes":0,"resBytes":0,"state":"pending"}"#.utf8)
        XCTAssertNil(try JSONDecoder().decode(Summary.self, from: old).startedAt)
        let new = Data(#"{"type":"transaction","id":1,"method":"GET","url":"u","reqBytes":0,"resBytes":0,"state":"pending","startedAt":5}"#.utf8)
        XCTAssertEqual(try JSONDecoder().decode(Summary.self, from: new).startedAt, 5)
    }

    func testRowsAreInTimeOrderAndFiltered() {
        let lines = [line(1, 10, .debug), line(2, 30, .error, tag: "Net", "boom items")]
        let requests = [request(7, at: 20), request(8, at: nil)]
        var filter = Timeline.Filter()
        XCTAssertEqual(Timeline.rows(lines: lines, requests: requests, events: [], filter: filter).map(\.id), ["l1", "r7", "l2"])

        filter.levels = [.error]
        XCTAssertEqual(Timeline.rows(lines: lines, requests: requests, events: [], filter: filter).map(\.id), ["r7", "l2"])

        filter = Timeline.Filter()
        filter.tag = "Net"
        filter.requests = false
        XCTAssertEqual(Timeline.rows(lines: lines, requests: requests, events: [], filter: filter).map(\.id), ["l2"])

        filter = Timeline.Filter()
        filter.search = "ITEMS"
        XCTAssertEqual(Timeline.rows(lines: lines, requests: requests, events: [], filter: filter).map(\.id), ["r7", "l2"])
    }

    func testSessionOrderingAndIndependentSources() {
        let event = AnalyticsEvent(seq: 1, time: 10, provider: "p", name: "n", params: [:], extras: [:], partial: nil)
        var filter = Timeline.Filter()
        func ids(_ lines: [LogLine]) -> [String] {
            Timeline.rows(lines: lines, requests: [request(10, at: 10), request(2, at: 10)],
                          events: [event], filter: filter).map(\.id)
        }
        XCTAssertEqual(ids([line(10, 10), line(2, 10)]), ["l2", "l10", "r2", "r10", "e1"])
        XCTAssertEqual(ids([]), ["r2", "r10", "e1"])
        filter.logs = false
        filter.requests = false
        XCTAssertEqual(ids([line(1, 3)]), ["e1"])
        XCTAssertTrue(Timeline.rows(lines: [], requests: [], events: [], filter: .init()).isEmpty)
    }

    func testTimelineBoundsNetworkHistoryBeforeFiltering() {
        let requests = (0...Timeline.requestWindow).map { request(Int64($0), at: 1) }
        let rows = Timeline.rows(lines: [], requests: requests, events: [], filter: .init())
        XCTAssertEqual(rows.count, Timeline.requestWindow)
        XCTAssertEqual(rows.first?.id, "r1")
    }

    func testTimelineSearchAgreesWithFoundationAcrossEditsAndReusedIDs() {
        let samples = ["I", "İ", "ı", "Straße", "STRASSE", "Café", "Cafe\u{301}", "🦊", "123", "A-B", "missing"]
        for query in samples + ["i", "ss", "é", "AB", "a", "Z"] {
            let filter = Timeline.Filter(search: " \(query) ")
            for message in samples {
                let item = line(1, 10, tag: "", message)
                let expected: [TimelineRow] = message.localizedCaseInsensitiveContains(query) ? [.log(item)] : []
                XCTAssertEqual(Timeline.rows(lines: [item], requests: [], events: [], filter: filter), expected)
            }
            XCTAssertEqual(Timeline.rows(lines: [], requests: [], events: [], filter: filter), [])
        }
    }

    func testSearchWindowAndEventSummaryAreRefreshed() {
        let filter = Timeline.Filter(search: "needle")
        let old = request(0, at: 1, url: "needle")
        let window = (1...Timeline.requestWindow).map { request(Int64($0), at: 1) }
        let event = AnalyticsEvent(seq: 1, time: 1, provider: "p", name: "n",
                                   params: ["key": .string("needle")], extras: [:], partial: nil)
        XCTAssertEqual(Timeline.rows(lines: [], requests: [old] + window, events: [event], filter: filter), [.event(event)])
        XCTAssertEqual(Timeline.rows(lines: [], requests: [old], events: [], filter: filter), [.request(old)])
        XCTAssertEqual(Timeline.rows(lines: [], requests: [request(0, at: 1)], events: [], filter: filter), [])
    }

    func testAroundKeepsWhatIsNearNearestFirst() {
        let near = Timeline.around(5000, requests: [request(1, at: 3500), request(2, at: 5100), request(3, at: 9000)], events: [])
        XCTAssertEqual(near.map(\.id), ["r2", "r1"])
        XCTAssertEqual(near.map(\.offset), [100, -1500])
    }

    func testFindsTheJSONInsideAMessage() {
        XCTAssertEqual(Timeline.embeddedJSON(#"[net] body: {"a":[1,2]}"#), #"{"a":[1,2]}"#)
        XCTAssertEqual(Timeline.embeddedJSON("[1,2]\n"), "[1,2]")
        XCTAssertNil(Timeline.embeddedJSON("[tag] plain text"))
        XCTAssertNil(Timeline.embeddedJSON("empty {}"))
    }

    func testExportsTheLinesAsNDJSONAndEveryRowAsText() throws {
        let rows: [TimelineRow] = [.log(line(1, 0, .warn, "two\nlines")), .request(request(7, at: 1))]
        let ndjson = Timeline.ndjson(rows)
        XCTAssertEqual(ndjson.split(separator: "\n").count, 1)
        XCTAssertEqual(try JSONDecoder().decode(LogLine.self, from: Data(ndjson.utf8)).message, "two\nlines")
        let text = Timeline.text(rows)
        XCTAssertTrue(text.contains("W  App  two\nlines"), text)
        XCTAssertTrue(text.contains("HTTP  GET https://api.test/items  → 200 · 12 ms"), text)
    }
}
