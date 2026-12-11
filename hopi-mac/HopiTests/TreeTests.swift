import XCTest
@testable import Hopi

final class TreeTests: XCTestCase {
    private let line = Data("""
    {"type":"a11yTree","status":"ok","screen":"MainActivity","nodes":4,"truncated":false,"ms":3,"mainMs":1.0,"tree":[
    {"id":0,"parent":-1,"depth":0,"class":"android.widget.FrameLayout","bounds":[0,0,1080,2400],"flags":[]},
    {"id":1,"parent":0,"depth":1,"class":"android.view.View","bounds":[0,0,10,10],"flags":[]},
    {"id":2,"parent":1,"depth":2,"class":"android.widget.Button","bounds":[0,0,5,5],"text":"Save","flags":["clickable"]},
    {"id":3,"parent":0,"depth":1,"class":"android.widget.EditText","bounds":[0,10,10,20],"hint":"Name","flags":["editable"]}]}
    """.utf8)

    func testDecodesTheBridgesLine() throws {
        let tree = try JSONDecoder().decode(A11yTree.self, from: line)
        XCTAssertEqual(tree.nodes, 4)
        XCTAssertEqual(tree.parents, [-1, 0, 1])
        XCTAssertEqual(tree.tree[2].simpleName, "Button")
        XCTAssertEqual(tree.tree[2].label, "\"Save\"")
        XCTAssertEqual(tree.tree[3].label, "hint \"Name\"")
        XCTAssertEqual(tree.tree[3].boundsText, "[0,10,10,20]")
    }

    func testUnreadNodesWarnWithoutTruncation() throws {
        XCTAssertEqual(try JSONDecoder().decode(A11yTree.self, from: line).warnings, [])
        let partial = Data("""
        {"type":"a11yTree","status":"ok","screen":"S","nodes":0,"truncated":false,"unread":2,"ms":3,"tree":[]}
        """.utf8)
        let tree = try JSONDecoder().decode(A11yTree.self, from: partial)
        XCTAssertEqual(tree.warnings,
                       ["At least 2 more not read because the screen changed, so this is not the whole screen."])
    }

    func testAFoldedNodeHidesItsSubtreeOnly() throws {
        let nodes = try JSONDecoder().decode(A11yTree.self, from: line).tree
        XCTAssertEqual(AccessibilitySession.rows(nodes, collapsed: []).map(\.id), [0, 1, 2, 3])
        XCTAssertEqual(AccessibilitySession.rows(nodes, collapsed: [1]).map(\.id), [0, 1, 3])
        XCTAssertEqual(AccessibilitySession.rows(nodes, collapsed: [0]).map(\.id), [0])
    }
}
