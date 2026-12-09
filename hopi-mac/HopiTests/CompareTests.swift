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

    private func body(_ text: String?, truncated: Bool = false, skipped: String? = nil) -> WireBody {
        WireBody(encoding: text == nil ? "base64" : "utf8", text: text, data: nil, truncated: truncated,
                 capturedBytes: Int64(text?.utf8.count ?? 0), totalBytes: nil,
                 contentType: "application/json", skippedReason: skipped)
    }

    func testSameJSONWithOtherIndentationIsIdentical() {
        let a = body("{\"a\":1,\"b\":[1,2]}")
        let b = body("{\n    \"a\": 1,\n    \"b\": [ 1, 2 ]\n}")
        XCTAssertEqual(Compare.body(a, b).result, .identical)
    }

    func testDifferentJSONShowsDiff() {
        guard case .diff(let lines) = Compare.body(body("{\"a\":1}"), body("{\"a\":2}")).result else {
            return XCTFail("expected a diff")
        }
        XCTAssertEqual(lines.filter { $0.kind != .same }.count, 2)
    }

    func testNeitherHasBody() {
        XCTAssertEqual(Compare.body(nil, nil).result, .unavailable("Neither request has a body."))
    }

    func testUnavailableBodies() {
        XCTAssertEqual(Compare.body(nil, body("x")).result, .unavailable("Only B has a body."))
        XCTAssertEqual(Compare.body(body("x"), nil, noun: "response body").result,
                       .unavailable("Only A has a response body."))
        XCTAssertEqual(Compare.body(nil, body(nil), noun: "request body").result,
                       .unavailable("Only B has a request body (binary)."))
        XCTAssertEqual(Compare.body(body(nil, skipped: "too big"), nil, noun: "response body").result,
                       .unavailable("Only A has a response body (not captured (too big))."))
        XCTAssertEqual(Compare.body(body(nil), body("x")).result, .unavailable("A: binary"))
        XCTAssertEqual(Compare.body(body(nil, skipped: "too big"), body("x")).result,
                       .unavailable("A: not captured (too big)"))
    }

    func testTruncatedIsComparedWithWarning() {
        let result = Compare.body(body("a", truncated: true), body("b"))
        XCTAssertEqual(result.truncated, ["A"])
        guard case .diff = result.result else { return XCTFail("expected a diff") }
    }

    func testTooLarge() {
        let big = String(repeating: "x", count: Compare.bodyLimit + 1)
        XCTAssertEqual(Compare.body(body(big), body("x")).result, .tooLarge(a: Compare.bodyLimit + 1, b: 1))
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
