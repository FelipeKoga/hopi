import XCTest
@testable import Hopi

final class CompareTests: XCTestCase {
    // MARK: Headers

    func testEqualHeaders() {
        let rows = Compare.headers([["A", "1"]], [["A", "1"]])
        XCTAssertEqual(rows.map(\.status), [.same])
    }

    func testOnlyInAAndOnlyInB() {
        let rows = Compare.headers([["X-A", "1"]], [["X-B", "2"]])
        XCTAssertEqual(rows.map(\.name), ["X-A", "X-B"])
        XCTAssertEqual(rows.map(\.status), [.onlyA, .onlyB])
    }

    func testDifferentValue() {
        let rows = Compare.headers([["Etag", "1"]], [["Etag", "2"]])
        XCTAssertEqual(rows.map(\.status), [.changed])
        XCTAssertEqual(rows.first?.a, ["1"])
        XCTAssertEqual(rows.first?.b, ["2"])
    }

    func testNameCaseIsIgnored() {
        let rows = Compare.headers([["Content-Type", "x"]], [["content-type", "x"]])
        XCTAssertEqual(rows.count, 1)
        XCTAssertEqual(rows.first?.status, .same)
    }

    func testRepeatedNameComparesAsOrderedList() {
        XCTAssertEqual(Compare.headers([["Set-Cookie", "a"], ["set-cookie", "b"]],
                                       [["Set-Cookie", "a"], ["Set-Cookie", "b"]]).map(\.status), [.same])
        XCTAssertEqual(Compare.headers([["Set-Cookie", "a"], ["Set-Cookie", "b"]],
                                       [["Set-Cookie", "b"], ["Set-Cookie", "a"]]).map(\.status), [.changed])
        XCTAssertEqual(Compare.headers([["Set-Cookie", "a"], ["Set-Cookie", "b"]],
                                       [["Set-Cookie", "a"]]).map(\.status), [.changed])
    }

    // MARK: Lines

    private func render(_ lines: [Compare.Line]) -> [String] {
        lines.map { $0.kind.marker + $0.text }
    }

    func testEqualBody() {
        XCTAssertEqual(render(Compare.lines("a\nb", "a\nb")), [" a", " b"])
    }

    func testChangedLine() {
        XCTAssertEqual(Set(render(Compare.lines("a\nb\nc", "a\nx\nc"))), [" a", "-b", "+x", " c"])
        XCTAssertEqual(Compare.lines("a\nb\nc", "a\nx\nc").map(\.kind).filter { $0 != .same }.count, 2)
    }

    func testAddedLine() {
        XCTAssertEqual(render(Compare.lines("a\nc", "a\nb\nc")), [" a", "+b", " c"])
    }

    func testRemovedLine() {
        XCTAssertEqual(render(Compare.lines("a\nb\nc", "a\nc")), [" a", "-b", " c"])
    }

    func testOneSideEmpty() {
        XCTAssertEqual(render(Compare.lines("", "a\nb")), ["+a", "+b"])
        XCTAssertEqual(render(Compare.lines("a\nb", "")), ["-a", "-b"])
        XCTAssertEqual(Compare.lines("", ""), [])
    }

    // MARK: Bodies

    private func body(_ text: String?, truncated: Bool = false, skipped: String? = nil,
                      contentType: String? = "application/json") -> WireBody {
        WireBody(encoding: text == nil ? "base64" : "utf8", text: text, data: nil, truncated: truncated,
                 capturedBytes: Int64(text?.utf8.count ?? 0), totalBytes: nil,
                 contentType: contentType, skippedReason: skipped)
    }

    func testIdenticalJSONKeepsTruncationNotice() {
        let text = #"{"name":"café 🍎"}"#
        let copy = String(decoding: Array(text.utf8), as: UTF8.self)
        let comparison = Compare.body(body(text), body(copy, truncated: true))
        XCTAssertEqual(comparison.result, .identical)
        XCTAssertEqual(comparison.truncationNotice, "Body truncated on B. Compared as captured.")
    }

    func testIdenticalTextCanFormatDifferentlyByContentType() {
        let comparison = Compare.body(body(" true "), body(" true ", contentType: "text/plain"))
        guard case .diff(let lines) = comparison.result else { return XCTFail("expected a diff") }
        XCTAssertEqual(render(lines), ["-true", "+ true "])
    }

    func testCanonicallyEquivalentUnicodeStillComparesEqual() {
        let a = body("\"caf\u{e9} cafe\u{301}\"")
        let b = body("\"cafe\u{301} caf\u{e9}\"")
        XCTAssertEqual(Compare.body(a, b).result, .identical)
    }

    func testEmptyTextWithoutContentTypeIsComparable() {
        let empty = body("", contentType: nil)
        XCTAssertEqual(Compare.body(empty, empty).result, .identical)
    }

    func testSameUTF16LengthWithDifferentUTF8Lengths() {
        let a = body("a", contentType: "text/plain")
        let b = body("á", contentType: "text/plain")
        guard case .diff(let lines) = Compare.body(a, b).result else { return XCTFail("expected a diff") }
        XCTAssertEqual(render(lines), ["-a", "+á"])
    }

    func testLastByteDifferenceAfterLongPrefix() {
        let prefix = String(repeating: "x", count: 64_000) + "\n"
        let a = body(prefix + "é", contentType: "text/plain")
        let b = body(prefix + "ê", contentType: "text/plain")
        guard case .diff(let lines) = Compare.body(a, b).result else { return XCTFail("expected a diff") }
        XCTAssertEqual(render(lines.filter { $0.kind != .same }), ["-é", "+ê"])
    }

    func testSkippedTextIsUnavailableEvenWhenIdentical() {
        let comparison = Compare.body(body("{}", skipped: "stream"), body("{}"))
        XCTAssertEqual(comparison.result, .unavailable("Not compared. A: not captured (stream)"))
    }

    func testIdenticalBodiesRespectUTF16Limit() {
        let limit = Compare.bodyLimit
        let text = String(repeating: "🍎", count: limit / 2)
        XCTAssertEqual(Compare.body(body(text), body(text)).result, .identical)
        let over = body(text + "x", truncated: true)
        let comparison = Compare.body(over, over)
        XCTAssertEqual(comparison.result, .tooLarge(a: limit + 1, b: limit + 1))
        XCTAssertEqual(comparison.truncationNotice, "Body truncated on A and B.")
    }

    func testSameJSONWithOtherIndentationIsIdentical() {
        let a = body("{\"a\":1,\"b\":[1,2]}")
        let b = body("{\n    \"a\": 1,\n    \"b\": [ 1, 2 ]\n}")
        let comparison = Compare.body(a, b)
        XCTAssertEqual(comparison.result, .identical)
        XCTAssertNil(comparison.truncationNotice)
    }

    func testDifferentJSONShowsDiff() {
        guard case .diff(let lines) = Compare.body(body("{\"a\":1}"), body("{\"a\":2}")).result else {
            return XCTFail("expected a diff")
        }
        XCTAssertEqual(lines.filter { $0.kind != .same }.count, 2)
    }

    func testNeitherHasBody() {
        XCTAssertEqual(Compare.body(nil, nil, noun: "request body").result,
                       .unavailable("Neither A nor B has a request body."))
        XCTAssertEqual(Compare.body(nil, nil, noun: "response body").result,
                       .unavailable("Neither A nor B has a response body."))
    }

    func testUnavailableBodies() {
        XCTAssertEqual(Compare.body(nil, body("x")).result, .unavailable("Only B has a body."))
        XCTAssertEqual(Compare.body(body("x"), nil, noun: "response body").result,
                       .unavailable("Only A has a response body."))
        XCTAssertEqual(Compare.body(nil, body(nil), noun: "request body").result,
                       .unavailable("Only B has a request body. It was binary."))
        XCTAssertEqual(Compare.body(body(nil), body("x")).result, .unavailable("Not compared. A: binary"))
        XCTAssertEqual(Compare.body(body(nil, skipped: "too big"), body("x")).result,
                       .unavailable("Not compared. A: not captured (too big)"))
    }

    func testOnlyBodyWasSkipped() {
        let skipped = body(nil, skipped: "too big")
        XCTAssertEqual(Compare.body(skipped, nil, noun: "response body").result,
                       .unavailable("Only A has a response body. It was not captured (too big)."))
        XCTAssertEqual(Compare.body(nil, skipped, noun: "request body").result,
                       .unavailable("Only B has a request body. It was not captured (too big)."))
    }

    func testRecorderReasonsDoNotRepeatNotCaptured() {
        for reason in ["duplex", "stream", "file", "read by getContent"] {
            let skipped = body(nil, skipped: "\(reason), not captured")
            XCTAssertEqual(Compare.body(skipped, nil, noun: "request body").result,
                           .unavailable("Only A has a request body. It was not captured (\(reason))."))
            XCTAssertEqual(Compare.body(body("x"), skipped).result,
                           .unavailable("Not compared. B: not captured (\(reason))"))
        }
    }

    func testOnlyBodyIsTruncated() {
        let cut = body("a", truncated: true)
        let response = Compare.body(cut, nil, noun: "response body")
        XCTAssertEqual(response.result, .unavailable("Only A has a response body."))
        XCTAssertEqual(response.truncationNotice, "Body truncated on A.")

        let request = Compare.body(nil, cut, noun: "request body")
        XCTAssertEqual(request.result, .unavailable("Only B has a request body."))
        XCTAssertEqual(request.truncationNotice, "Body truncated on B.")
    }

    func testTruncatedBodyWithUnreadablePeer() {
        let cut = body("a", truncated: true)
        let binary = Compare.body(cut, body(nil))
        XCTAssertEqual(binary.result, .unavailable("Not compared. B: binary"))
        XCTAssertEqual(binary.truncationNotice, "Body truncated on A.")

        let skipped = Compare.body(body(nil, skipped: "streaming"), cut)
        XCTAssertEqual(skipped.result, .unavailable("Not compared. A: not captured (streaming)"))
        XCTAssertEqual(skipped.truncationNotice, "Body truncated on B.")
    }

    func testTruncatedTextComparedAsCaptured() {
        let cut = body("a", truncated: true)
        let changed = Compare.body(cut, body("b"), noun: "request body")
        guard case .diff = changed.result else { return XCTFail("expected a diff") }
        XCTAssertEqual(changed.truncationNotice, "Body truncated on A. Compared as captured.")

        let same = Compare.body(cut, cut, noun: "response body")
        XCTAssertEqual(same.result, .identical)
        XCTAssertEqual(same.truncationNotice, "Body truncated on A and B. Compared as captured.")
    }

    func testTooLarge() {
        let big = String(repeating: "x", count: Compare.bodyLimit + 1)
        XCTAssertEqual(Compare.body(body(big), body("x")).result, .tooLarge(a: Compare.bodyLimit + 1, b: 1))
        let comparison = Compare.body(body("x"), body(big, truncated: true), noun: "response body")
        XCTAssertEqual(comparison.result, .tooLarge(a: 1, b: Compare.bodyLimit + 1))
        XCTAssertEqual(comparison.truncationNotice, "Body truncated on B.")
    }

    func testStatus() {
        XCTAssertEqual(Compare.status(code: 200, state: .complete), "200")
        XCTAssertEqual(Compare.status(code: nil, state: .failed), "ERR")
        XCTAssertEqual(Compare.status(code: nil, state: .pending), "pending")
    }
}

/// What the table's selection change means for the viewer.
final class SelectionTests: XCTestCase {
    func testLeavingAMultipleSelectionForOneRowKeepsOnlyThatRow() {
        // A click on a row of the selection, or an arrow onto one: the table says [], holds the row.
        XCTAssertEqual(Viewer.selection(from: [1, 2], to: [], rowsSelected: [2]), [2])
        XCTAssertEqual(Viewer.selection(from: [3, 4], to: [], rowsSelected: [2]), [2])
        XCTAssertEqual(Viewer.selection(from: [1, 2, 3], to: [], rowsSelected: [1]), [1])
    }

    func testArrowsInAndOutOfTheSelection() {
        // Up/down onto a row of the selection or outside it: the table holds one row.
        XCTAssertEqual(Viewer.selection(from: [2, 3], to: [], rowsSelected: [2]), [2])
        XCTAssertEqual(Viewer.selection(from: [2, 3], to: [], rowsSelected: [4]), [4])
        XCTAssertEqual(Viewer.selection(from: [2, 3], to: [], rowsSelected: [1]), [1])
        // Shift-arrow extends: not empty, passes through.
        XCTAssertEqual(Viewer.selection(from: [2], to: [2, 3], rowsSelected: [2, 3]), [2, 3])
    }

    func testCommandClickAndSelectAllPassThrough() {
        XCTAssertEqual(Viewer.selection(from: [1, 2, 3], to: [1, 3], rowsSelected: [1, 3]), [1, 3])
        XCTAssertEqual(Viewer.selection(from: [1, 2], to: [1], rowsSelected: [1]), [1])
        XCTAssertEqual(Viewer.selection(from: [1], to: [], rowsSelected: []), [])
        XCTAssertEqual(Viewer.selection(from: [1], to: [1, 2, 3], rowsSelected: [1, 2, 3]), [1, 2, 3])
    }

    func testOtherChangesPassThrough() {
        // Blank space (the table holds nothing), a single row, or a change that is not empty.
        XCTAssertEqual(Viewer.selection(from: [1, 2], to: [], rowsSelected: []), [])
        XCTAssertEqual(Viewer.selection(from: [1], to: [], rowsSelected: []), [])
        XCTAssertEqual(Viewer.selection(from: [1], to: [], rowsSelected: [1]), [])
        XCTAssertEqual(Viewer.selection(from: [1, 2], to: [2], rowsSelected: [2]), [2])
    }
}

@MainActor
final class RequestFilterTests: XCTestCase {
    private func row(_ id: Int64, _ method: String, _ code: Int? = 200,
                     _ path: String = "/items", state: TransactionState = .complete) -> Summary {
        Summary(id: id, method: method, url: "https://api.test" + path, code: code, ms: nil,
                reqBytes: 0, resBytes: 0, state: state, source: nil, error: nil, rule: nil, applied: nil)
    }

    func testToggleIsolateAndReturnToAll() {
        let rows = [row(1, "GET"), row(2, "POST"), row(3, "GETTING"), row(4, "get")]
        var filter = RequestFilter()
        XCTAssertEqual(filter.results(in: rows).rows, rows)
        filter.toggle("POST")
        XCTAssertEqual(filter.results(in: rows).rows.map(\.id), [2])
        filter.toggle("GET")
        XCTAssertEqual(filter.results(in: rows).rows.map(\.id), [1, 2])
        filter.toggle("GET", isolate: true)
        XCTAssertEqual(filter.methods, ["GET"])
        XCTAssertEqual(filter.results(in: rows).rows.map(\.id), [1])
        filter.toggle("GET", isolate: true)
        XCTAssertEqual(filter.methods, ["GET"])
        filter.toggle("GET")
        XCTAssertTrue(filter.methods.isEmpty)
        XCTAssertEqual(filter.results(in: rows).rows, rows)
    }

    func testCountsPrecedeMethodSelectionAndAllPreservesSearchAndStatus() {
        let rows = [row(1, "GET"), row(2, "POST", 201), row(3, "POST", 404),
                    row(4, "PROPFIND", 200, "/else"), row(5, "HEAD"), row(6, "GET")]
        var filter = RequestFilter()
        filter.search = "  ItEmS "
        filter.status = .success
        filter.toggle("HEAD")
        filter.toggle("GET")
        let result = filter.results(in: rows)
        XCTAssertEqual(result.total, 6)
        XCTAssertEqual(result.matchingCount, 4)
        XCTAssertEqual(result.counts, ["GET": 2, "POST": 1, "HEAD": 1, "PROPFIND": 0])
        XCTAssertEqual(result.rows.map(\.id), [1, 5, 6])
        XCTAssertNil(result.emptyState)
        filter.allMethods()
        XCTAssertEqual(filter.results(in: rows).rows.map(\.id), [1, 2, 5, 6])
        XCTAssertEqual(filter.search, "  ItEmS ")
        XCTAssertEqual(filter.status, .success)
    }

    func testSearchStillMatchesWholeMethodOrCodeAndSubstringsOfURLs() {
        let rows = [row(1, "GET", 201), row(2, "POST", 200, "/widget/getting"), row(3, "GETTING", 204)]
        var filter = RequestFilter()
        filter.search = "gEt"
        XCTAssertEqual(filter.results(in: rows).rows.map(\.id), [1, 2])
        filter.search = "po"
        XCTAssertTrue(filter.results(in: rows).rows.isEmpty)
        filter.search = "20"
        XCTAssertTrue(filter.results(in: rows).rows.isEmpty)
        filter.search = "204"
        XCTAssertEqual(filter.results(in: rows).rows.map(\.id), [3])
    }

    func testMoreDiscoversHiddenMethodsOnceAndKeepsActiveChoicesThroughClear() {
        var filter = RequestFilter()
        filter.status = .client
        let rows = [row(1, "REPORT"), row(2, "PROPFIND"), row(3, "REPORT"), row(4, "HEAD")]
        let standard = ["HEAD", "OPTIONS", "CONNECT", "TRACE"]
        XCTAssertEqual(RequestFilter.primary, ["GET", "POST", "PUT", "PATCH", "DELETE"])
        let result = filter.results(in: rows)
        XCTAssertEqual(result.more, standard + ["PROPFIND", "REPORT"])
        XCTAssertEqual(result.emptyState, .noMatches)
        XCTAssertEqual(result.counts["REPORT"], 0)
        filter.toggle("REPORT")
        let cleared = filter.results(in: [], selected: [1])
        XCTAssertEqual(cleared.more, standard + ["REPORT"])
        XCTAssertEqual(cleared.emptyState, .waiting)
        XCTAssertTrue(cleared.selection.isEmpty)
        XCTAssertEqual(filter.results(in: [row(5, "REPORT", 409)]).rows.map(\.id), [5])
        filter.toggle("REPORT")
        XCTAssertEqual(filter.results(in: []).more, standard)
    }

    func testChoiceBeforeTrafficAndPendingUpdatesKeepIDsInOrder() {
        var filter = RequestFilter()
        filter.toggle("PATCH")
        XCTAssertEqual(filter.results(in: []).emptyState, .waiting)
        var rows = [row(1, "GET")]
        XCTAssertEqual(filter.results(in: rows).emptyState, .noMatches)
        rows += [row(2, "PATCH", nil, state: .pending), row(3, "PATCH", nil, state: .pending)]
        XCTAssertEqual(filter.results(in: rows).rows.map(\.state), [.pending, .pending])
        filter.status = .failed
        XCTAssertEqual(filter.results(in: rows).counts["PATCH"], 0)
        rows[2] = row(3, "PATCH", nil, state: .failed)
        XCTAssertEqual(filter.results(in: rows).rows.map(\.id), [3])
        rows[1] = row(2, "PATCH", 503)
        filter.status = .server
        XCTAssertEqual(filter.results(in: rows).rows.map(\.id), [2])
        filter.status = .all
        let result = filter.results(in: rows)
        XCTAssertEqual(result.counts["PATCH"], 2)
        XCTAssertEqual(result.rows.map(\.id), [2, 3])
        XCTAssertEqual(result.rows.map(\.state), [.complete, .failed])
    }

    func testComparisonRetainsOnlyVisibleSelectionAndResetDoesNotReselect() {
        let rows = [row(1, "GET"), row(2, "POST", 404), row(3, "POST")]
        var filter = RequestFilter()
        filter.toggle("POST")
        let selection = filter.results(in: rows, selected: [1, 2]).selection
        XCTAssertEqual(selection, [2])
        filter.status = .success
        let visible = filter.results(in: rows, selected: selection)
        XCTAssertTrue(visible.selection.isEmpty)
        filter.search = "missing"
        XCTAssertEqual(filter.results(in: rows).emptyState, .noMatches)
        let reset = RequestFilter().results(in: rows, selected: visible.selection)
        XCTAssertEqual(reset.rows, rows)
        XCTAssertTrue(reset.selection.isEmpty)
    }

    func testOpenFromTimelineOnlyClearsFiltersThatHideTheRequest() {
        let viewer = Viewer()
        viewer.mode = .logs
        viewer.requestsPane = .rules
        viewer.requestFilter.toggle("POST")
        viewer.requestFilter.search = "items"
        viewer.requestFilter.status = .success
        viewer.openRequest(row(7, "GET"))
        XCTAssertEqual(viewer.mode, .requests)
        XCTAssertEqual(viewer.requestsPane, .traffic)
        XCTAssertEqual(viewer.selectedTransactions, [7])
        XCTAssertTrue(viewer.requestFilter.methods.isEmpty)
        XCTAssertEqual(viewer.requestFilter.search, "items")
        XCTAssertEqual(viewer.requestFilter.status, .success)
        viewer.requestFilter.toggle("POST")
        viewer.openRequest(row(8, "POST", 404, "/other"))
        XCTAssertEqual(viewer.requestFilter.methods, ["POST"])
        XCTAssertEqual(viewer.requestFilter.search, "")
        XCTAssertEqual(viewer.requestFilter.status, .all)
        XCTAssertEqual(viewer.selectedTransactions, [8])
    }
}

final class BodyFolderTests: XCTestCase {
    func testFolderIsPerProcess() {
        XCTAssertEqual(BodyFile.directory.lastPathComponent, String(getpid()))
        XCTAssertEqual(BodyFile.directory.deletingLastPathComponent().lastPathComponent, "hopi-bodies")
    }

    func testStaleOnlyForDeadProcesses() {
        XCTAssertFalse(BodyFile.isStale(String(getpid())))
        XCTAssertFalse(BodyFile.isStale(String(getppid())))
        XCTAssertFalse(BodyFile.isStale("notes"))
        XCTAssertTrue(BodyFile.isStale("2147483646"))
    }
}
