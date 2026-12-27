import Darwin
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

    func testMenuKeepsVisibleRowsInOrderAndEnablesJSONOnlyForSelectedLogs() {
        let http = TimelineRow.request(request(1, at: 10))
        let event = TimelineRow.event(AnalyticsEvent(seq: 1, time: 30, provider: "p", name: "n",
                                                     params: [:], extras: [:], partial: nil))
        let first = TimelineRow.log(line(2, 20, .warn, "two\nlines"))
        let last = TimelineRow.log(line(1, 40, tag: "Net", "done"))
        let rows = [http, first, event, last]
        let cases: [(Set<TimelineRow.ID>, [TimelineRow])] = [
            ([], []),
            (["l99"], []),
            (["r1", "e1", "l99"], [http, event]),
            (["l1", "l99"], [last]),
            (["l1", "l2"], [first, last]),
            (["e1", "l1", "r1"], [http, event, last]),
        ]
        for (ids, expected) in cases {
            let menu = Timeline.menuSelection(rows, ids: ids)
            XCTAssertEqual(menu.rows, expected)
            XCTAssertEqual(menu.hasLogs, !Timeline.ndjson(expected).isEmpty)
        }
        let all = Timeline.menuSelection(rows, ids: Set(rows.map(\.id)))
        XCTAssertEqual(Timeline.ndjson(all.rows), Timeline.ndjson([first, last]))
        XCTAssertEqual(Timeline.text(all.rows), Timeline.text(rows))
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

    private func exportDirectory() throws -> URL {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false)
        addTeardownBlock { try FileManager.default.removeItem(at: folder) }
        return folder
    }

    func testExportsArePrivateOnCreationAndAtomicReplacement() throws {
        let folder = try exportDirectory()
        let url = folder.appendingPathComponent("logs #1.log")
        let rows: [TimelineRow] = [.log(line(1, 0, .warn, "two\nlines"))]
        let first = Data(Timeline.text(rows).utf8)
        let second = Data(Timeline.ndjson(rows).utf8)
        func permissions() throws -> Int? {
            try FileManager.default.attributesOfItem(atPath: url.path)[.posixPermissions] as? Int
        }

        try Export.save(first, to: url)
        XCTAssertEqual(try permissions(), 0o600)
        XCTAssertEqual(chmod(url.path, 0o644), 0)
        let reader = try FileHandle(forReadingFrom: url)
        defer { try? reader.close() }
        try Export.save(second, to: url)
        XCTAssertEqual(try reader.readToEnd(), first)
        XCTAssertEqual(try Data(contentsOf: url), second)
        XCTAssertEqual(try permissions(), 0o600)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: folder.path), [url.lastPathComponent])
    }

    func testExportRejectsLinksDirectoriesAndPipes() throws {
        let folder = try exportDirectory()
        let file = folder.appendingPathComponent("existing")
        let link = folder.appendingPathComponent("link")
        let pipe = folder.appendingPathComponent("pipe")
        let old = Data("previous export".utf8)
        try FileManager.default.createSymbolicLink(at: link, withDestinationURL: file)
        XCTAssertThrowsError(try Export.save(Data(), to: link))
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        try old.write(to: file)
        XCTAssertEqual(mkfifo(pipe.path, 0o600), 0)
        for url in [link, pipe, folder] {
            XCTAssertThrowsError(try Export.save(Data(), to: url))
        }
        XCTAssertEqual(chmod(file.path, 0o400), 0)
        XCTAssertThrowsError(try Export.save(Data(), to: file))
        XCTAssertEqual(try Data(contentsOf: file), old)
        XCTAssertEqual(try FileManager.default.destinationOfSymbolicLink(atPath: link.path), file.path)
    }

    func testCancelledSaveRemovesTheTemporaryFileAndKeepsThePreviousExport() async throws {
        let folder = try exportDirectory()
        let file = folder.appendingPathComponent("session.har")
        let old = Data("previous export".utf8)
        try old.write(to: file)
        let task = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            try Export.save(Data("new export".utf8), to: file)
        }
        do {
            try await task.value
            XCTFail("Replaced a file after cancellation")
        } catch is CancellationError {
            XCTAssertEqual(try Data(contentsOf: file), old)
            XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: folder.path), [file.lastPathComponent])
        }
    }

    @MainActor
    func testDisconnectedRequestExportKeepsThePreviousFile() async throws {
        let endpoint = BridgeEndpoint(port: 1, token: "t", proof: nil)
        let session = Session(target: Target(kind: .jvm, app: "test", device: "d", id: "test", endpoint: endpoint))
        session.stop()
        let folder = try exportDirectory()
        let old = Data("previous export".utf8)
        for format in Export.Format.allCases {
            let file = folder.appendingPathComponent("requests.\(format.fileExtension)")
            try old.write(to: file)
            do {
                _ = try await Export.write(format, ids: [1], session: session, to: file) { _ in }
                XCTFail("Saved an export after losing the connection")
            } catch {
                XCTAssertEqual(try Data(contentsOf: file), old)
            }
        }
    }

    private let legacyDetail = Data(#"{"type":"transaction","id":1,"method":"GET","url":"u","state":"pending","request":{"headers":[]}}"#.utf8)

    @MainActor
    func testInvalidOrMismatchedDetailKeepsThePreviousExportInBothFormats() async throws {
        let folder = try exportDirectory()
        let old = Data("previous export".utf8)
        let first = legacyDetail
        let incomplete = Data(#"{"type":"transaction","id":2,"method":"GET","url":"u","state":"pending"}"#.utf8)
        let rejected = Data(#"{"type":"error","code":"BAD_REQUEST","message":"invalid request"}"#.utf8)
        let malformedError = Data(#"{"type":"error","code":"NOT_FOUND"}"#.utf8)
        let wrongType = Data(#"{"type":"other","id":2,"method":"GET","url":"u","state":"pending","request":{"headers":[]}}"#.utf8)
        for format in Export.Format.allCases {
            let file = folder.appendingPathComponent("requests.\(format.fileExtension)")
            try old.write(to: file)
            // A second copy of the first reply is decodable but carries the wrong ID.
            for second in [incomplete, first, rejected, malformedError, wrongType] {
                do {
                    _ = try await Export.write(format, ids: [1, 2], to: file, fetch: { id in
                        id == 1 ? first : second
                    }) { _ in }
                    XCTFail("Accepted an invalid second detail for \(format)")
                } catch {
                    XCTAssertEqual(try Data(contentsOf: file), old)
                }
            }
        }
    }

    func testHarDistinguishesOmittedAndTruncatedUploadsFromEmptyOnes() throws {
        func request(reason: String?, truncated: Bool) throws -> [String: Any] {
            let body = WireBody(encoding: "utf8", text: truncated ? "abc" : "", data: nil,
                                truncated: truncated, capturedBytes: truncated ? 3 : 0, totalBytes: 8,
                                contentType: "text/plain", skippedReason: reason)
            let detail = Detail(id: 1, startedAt: nil, method: "POST", url: "https://example.test",
                                state: .complete, code: 200, ms: 1, protocol: nil, error: nil,
                                request: Exchange(headers: [], body: body), response: nil, rule: nil, applied: nil)
            return try XCTUnwrap(Export.entry(detail)["request"] as? [String: Any])
        }
        let skipped = try request(reason: "text could not be redacted", truncated: false)
        XCTAssertNil(skipped["postData"])
        XCTAssertEqual(skipped["comment"] as? String, "not captured: text could not be redacted")
        let cut = try XCTUnwrap(try request(reason: nil, truncated: true)["postData"] as? [String: String])
        XCTAssertEqual(cut["text"], "abc")
        XCTAssertEqual(cut["comment"], "cut at 3 bytes by Hopi")
        let empty = try XCTUnwrap(try request(reason: nil, truncated: false)["postData"] as? [String: String])
        XCTAssertEqual(empty["text"], "")
        XCTAssertNil(empty["comment"])
    }

    @MainActor
    func testExportKeepsRuleMarksAndSkipsOnlyMissingRequests() async throws {
        let folder = try exportDirectory()
        let marked = Data(#"{"type":"transaction","id":2,"method":"GET","url":"u","state":"complete","request":{"headers":[]},"rule":7,"applied":"delay,mock"}"#.utf8)
        let missing = Data(#"{"type":"error","code":"NOT_FOUND","message":"removed"}"#.utf8)
        let replies: [Int64: Data] = [1: legacyDetail, 2: marked, 3: missing]
        for format in Export.Format.allCases {
            let file = folder.appendingPathComponent("requests.\(format.fileExtension)")
            let result = try await Export.write(format, ids: [1, 3, 2], to: file, fetch: { replies[$0] }) { _ in }
            XCTAssertEqual(result.written, 2)
            XCTAssertEqual(result.gone, 1)
            let data = try Data(contentsOf: file)
            switch format {
            case .ndjson:
                let newline = Data([0x0A])
                XCTAssertEqual(data, legacyDetail + newline + marked + newline)
            case .har:
                let har = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
                let log = try XCTUnwrap(har["log"] as? [String: Any])
                let entries = try XCTUnwrap(log["entries"] as? [[String: Any]])
                XCTAssertEqual(entries.count, 2)
                let first = try XCTUnwrap(entries.first)
                XCTAssertEqual(first["_hopiId"] as? Int, 1)
                XCTAssertNil(first["_rule"])
                XCTAssertNil(first["_ruleApplied"])
                let last = try XCTUnwrap(entries.last)
                XCTAssertEqual(last["_hopiId"] as? Int, 2)
                XCTAssertEqual(last["_rule"] as? Int, 7)
                XCTAssertEqual(last["_ruleApplied"] as? String, "delay,mock")
            }
        }
    }
}
