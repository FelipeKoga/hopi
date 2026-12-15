import AppKit
import XCTest
@testable import Hopi

final class RuleBodyTests: XCTestCase {
    @MainActor
    func testPlainTextAtLimitAndReturn() async throws {
        let scroll = RuleBodyEditor.makeEditor()
        let view = try XCTUnwrap(scroll.documentView as? NSTextView)
        let start = "{\r\n  \"name\": \"e\u{301} -- 🍎\",\n  \"data\": \""
        let body = start + String(repeating: "x", count: RuleDraft.bodyLimit - start.utf8.count - 4) + "\"\n}"
        let board = NSPasteboard.withUniqueName()
        defer { board.releaseGlobally() }
        XCTAssertTrue(board.setString(body, forType: .string))
        XCTAssertTrue(view.readSelection(from: board, type: .string))
        view.setSelectedRange(NSRange(location: view.string.utf16.count, length: 0))
        view.insertNewline(nil)
        let expected = Data((body + "\n").utf8)
        XCTAssertEqual(expected.count, RuleDraft.bodyLimit)
        XCTAssertEqual(Data(view.string.utf8), expected)
        XCTAssertTrue(scroll.hasVerticalScroller)
        XCTAssertTrue(view.textContainer?.widthTracksTextView == true)
        var draft = RuleDraft(kind: .mock)
        draft.status = "200"
        draft.match = "GET example.com/items"
        draft.body = view.string
        var uploaded: [Data] = []
        let rule = try await draft.rule { bytes in
            uploaded.append(bytes)
            return ["blob": 1, "size": bytes.count]
        }
        XCTAssertEqual(uploaded, [expected])
        XCTAssertTrue(JSONSerialization.isValidJSONObject(rule))
        draft.kind = .edit
        draft.requestBody = " request "
        draft.body += "é"
        do {
            _ = try await draft.rule { _ in XCTFail("Must validate before staging"); return [:] }
            XCTFail("Accepted an oversized response")
        } catch {
            XCTAssertTrue(error.localizedDescription.contains("1 MiB"))
        }
    }
}
