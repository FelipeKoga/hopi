import XCTest
@testable import Hopi

final class AuditTests: XCTestCase {
    private let line = Data("""
    {"type":"a11y","status":"ok","screen":"MainActivity","nodes":5,"truncated":false,"ms":4,"mainMs":1.2,
    "scope":"activity-window","screenReader":false,"findings":[
    {"check":"missingLabel","severity":"error","message":"image has no label","class":"android.widget.ImageView","bounds":[0,0,100,100],"path":"FrameLayout/ImageView[0]"},
    {"check":"touchTarget","severity":"warning","message":"touch target is 30x30, below 48 x 48 dp","class":"android.widget.Button","bounds":[0,200,30,230],"text":"OK","path":"FrameLayout/Button[1]"},
    {"check":"unlabeledInput","severity":"error","message":"input has no label","class":"android.widget.EditText","bounds":[0,300,500,340],"hint":"Name","path":"FrameLayout/EditText[2]"}]}
    """.utf8)

    private func audit(_ json: Data = Data()) throws -> A11yAudit {
        try JSONDecoder().decode(A11yAudit.self, from: json.isEmpty ? line : json)
    }

    func testDecodesTheFindingsWithTheirSeverityAndCounts() throws {
        let audit = try audit()
        XCTAssertEqual(audit.screen, "MainActivity")
        XCTAssertEqual(audit.findings.map(\.check), ["missingLabel", "touchTarget", "unlabeledInput"])
        XCTAssertEqual(audit.count(.error), 2)
        XCTAssertEqual(audit.count(.warning), 1)
        XCTAssertEqual(audit.findings[1].checkTitle, "Small touch target")
        XCTAssertEqual(audit.findings[2].simpleName, "EditText")
        XCTAssertEqual(audit.findings[2].hint, "Name")
    }

    func testTheFilterKeepsTheSeverityAsked() throws {
        let findings = try audit().findings
        XCTAssertEqual(AccessibilitySession.visible(findings, .all).count, 3)
        XCTAssertEqual(AccessibilitySession.visible(findings, .errors).map(\.check), ["missingLabel", "unlabeledInput"])
        XCTAssertEqual(AccessibilitySession.visible(findings, .warnings).map(\.check), ["touchTarget"])
    }

    func testAnUnknownSeverityShowsAsAWarning() throws {
        let other = Data("""
        {"type":"a11y","status":"ok","screen":"S","nodes":1,"truncated":false,"ms":1,"findings":[
        {"check":"newCheck","severity":"notice","message":"m","class":"C","bounds":[0,0,1,1],"path":"C"}]}
        """.utf8)
        let finding = try audit(other).findings[0]
        XCTAssertEqual(finding.level, .warning)
        XCTAssertEqual(finding.checkTitle, "newCheck")
    }

    func testAFindingPointsAtItsNodeIdWhenTheNodeStillMatches() throws {
        let tree = try JSONDecoder().decode(A11yTree.self, from: Data("""
        {"type":"a11yTree","status":"ok","screen":"S","nodes":3,"truncated":false,"ms":1,"tree":[
        {"id":0,"parent":-1,"depth":0,"class":"android.widget.FrameLayout","bounds":[0,0,1080,2400],"flags":[]},
        {"id":1,"parent":0,"depth":1,"class":"android.widget.Button","bounds":[0,200,30,230],"text":"OK","resourceId":"dev.koga.hopi.sample:id/ok","flags":["clickable"]},
        {"id":2,"parent":0,"depth":1,"class":"android.widget.Button","bounds":[0,200,30,230],"flags":["clickable"]}]}
        """.utf8)).tree
        func finding(_ json: String) throws -> A11yFinding {
            try JSONDecoder().decode(A11yFinding.self, from: Data(json.utf8))
        }
        // Two nodes share class and bounds: the finding's own index decides, not the first match.
        let named = try finding("""
        {"node":2,"check":"touchTarget","severity":"warning","message":"m","class":"android.widget.Button","bounds":[0,200,30,230],"resourceId":"dev.koga.hopi.sample:id/ok","path":"p"}
        """)
        XCTAssertEqual(AccessibilitySession.nodes(for: [named], in: tree), [2])
        // A stale index is checked against class and bounds: it falls back to the first match.
        let stale = try finding("""
        {"node":0,"check":"touchTarget","severity":"warning","message":"m","class":"android.widget.Button","bounds":[0,200,30,230],"path":"p"}
        """)
        XCTAssertEqual(AccessibilitySession.nodes(for: [stale], in: tree), [1])
        // No node with that class and bounds: nothing to point at.
        let gone = try finding("""
        {"check":"missingLabel","severity":"error","message":"m","class":"android.widget.ImageView","bounds":[9,9,9,9],"path":"p"}
        """)
        XCTAssertEqual(AccessibilitySession.nodes(for: [gone], in: tree), [nil])
        XCTAssertEqual(named.resourceId, "dev.koga.hopi.sample:id/ok")
    }

    func testManyStaleFindingsKeepDirectMatchesAndFallBackInTreeOrder() {
        func node(_ id: Int, _ name: String, _ bounds: [Int]) -> A11yNode {
            A11yNode(id: id, parent: -1, depth: 0, className: name, bounds: bounds,
                     text: nil, description: nil, hint: nil, resourceId: nil, flags: [])
        }
        func finding(_ id: Int?, _ name: String, _ bounds: [Int]) -> A11yFinding {
            A11yFinding(check: "touchTarget", severity: "warning", message: "small", node: id,
                        className: name, bounds: bounds, resourceId: nil, text: nil,
                        description: nil, hint: nil, path: "")
        }
        let top = [0, 0, 30, 30], bottom = [0, 30, 30, 60]
        let tree = [node(0, "View", top), node(1, "Button", top), node(2, "Button", top), node(3, "Button", bottom)]
        let batch = [finding(0, "Button", top), finding(2, "Button", top), finding(nil, "Button", bottom),
                     finding(99, "View", top), finding(3, "Button", top), finding(-1, "View", bottom)]
        let expected: [Int?] = [1, 2, 3, 0, 1, nil]
        // Exercise the same matches with a few fallbacks and with enough to index the tree.
        for copies in [1, 8] {
            let findings = Array(repeating: batch, count: copies).flatMap { $0 }
            XCTAssertEqual(AccessibilitySession.nodes(for: findings, in: tree),
                           Array(repeating: expected, count: copies).flatMap { $0 })
        }
    }

    func testTheShortIdDropsOnlyAndroidsPackage() throws {
        func shortId(_ id: String?) throws -> String? {
            let field = id.map { #","resourceId":"\#($0)""# } ?? ""
            return try JSONDecoder().decode(A11yNode.self, from: Data("""
            {"id":1,"parent":0,"depth":1,"class":"C","bounds":[0,0,1,1]\(field),"flags":[]}
            """.utf8)).shortId
        }
        XCTAssertEqual(try shortId("dev.koga.hopi.sample:id/ok"), "ok")
        XCTAssertEqual(try shortId("settings/profile/save"), "settings/profile/save")
        XCTAssertNil(try shortId(nil))
    }

    func testAFindingMatchesTheTreeNodeAtTheSameBoundsAndClass() throws {
        let node = try JSONDecoder().decode(A11yNode.self, from: Data("""
        {"id":4,"parent":0,"depth":1,"class":"android.widget.Button","bounds":[0,200,30,230],"text":"OK","flags":["clickable"]}
        """.utf8))
        let finding = try audit().findings[1]
        XCTAssertTrue(node.matches(finding))
        let moved = try audit().findings[0]
        XCTAssertFalse(node.matches(moved))
    }

    func testAnAuditFromAnActivityWindowSaysOnlyTheFocusedWindowWasChecked() throws {
        XCTAssertEqual(try audit().warnings,
                       ["Only the focused window was checked: dialogs and popups above it are not."])
        let ios = Data("""
        {"type":"a11y","status":"ok","screen":"S","nodes":0,"truncated":false,"ms":1,"scope":"all-windows","findings":[]}
        """.utf8)
        XCTAssertEqual(try audit(ios).warnings, [])
    }

    func testAnIosAuditWithVoiceOverOffSaysTheTreeMayBePartial() throws {
        let off = Data("""
        {"type":"a11y","status":"ok","screen":"S","nodes":0,"truncated":false,"ms":1,"scope":"all-windows","screenReader":false,"findings":[]}
        """.utf8)
        XCTAssertEqual(try audit(off).warnings,
                       ["VoiceOver is off: SwiftUI may publish only some nodes, so this may not be the whole screen."])
        let on = Data("""
        {"type":"a11y","status":"ok","screen":"S","nodes":0,"truncated":false,"ms":1,"scope":"all-windows","screenReader":true,"findings":[]}
        """.utf8)
        XCTAssertEqual(try audit(on).warnings, [])
    }

    func testAnAuditOlderThanScopeStillDecodes() throws {
        let old = Data("""
        {"type":"a11y","status":"ok","screen":"S","nodes":0,"truncated":true,"ms":1,"findings":[]}
        """.utf8)
        let audit = try audit(old)
        XCTAssertNil(audit.scope)
        XCTAssertEqual(audit.warnings, ["The walk stopped at a limit, so this is not the whole screen."])
    }
}

extension AuditTests {
    @MainActor
    func testFoldRevealAndRefreshToEmpty() throws {
        let session = AccessibilitySession(target: Target(kind: .android, app: "fixture", device: "d", id: "id",
                                                        endpoint: BridgeEndpoint(port: 1, token: "t", proof: nil)))
        let tree = try JSONDecoder().decode(A11yTree.self, from: Data("""
        {"type":"a11yTree","status":"ok","screen":"MainActivity","nodes":2,"truncated":false,"ms":3,"tree":[
        {"id":0,"parent":-1,"depth":0,"class":"FrameLayout","bounds":[0,0,100,300],"flags":[]},
        {"id":1,"parent":0,"depth":1,"class":"android.widget.Button","bounds":[0,200,30,230],"flags":[]}]}
        """.utf8))
        session.apply(try audit(), tree)
        session.select(finding: 1)
        XCTAssertEqual(session.selected, 1)
        session.toggle(0)
        XCTAssertEqual(session.selected, 0)
        XCTAssertEqual(session.rows.count, 1)
        session.select(finding: 1)
        XCTAssertEqual(session.rows.count, 2)
        session.select(finding: 2)
        let previousRevision = session.revision
        XCTAssertNotNil(session.notice)
        session.apply(try audit(Data("""
        {"type":"a11y","status":"ok","screen":"S","nodes":0,"truncated":false,"ms":1,"findings":[]}
        """.utf8)), try JSONDecoder().decode(A11yTree.self, from: Data("""
        {"type":"a11yTree","status":"ok","screen":"S","nodes":0,"truncated":false,"ms":1,"tree":[]}
        """.utf8)))
        XCTAssertNotEqual(session.revision, previousRevision)
        XCTAssertNil(session.notice)
        XCTAssertNil(session.selected)
        XCTAssertTrue(session.rows.isEmpty)
        XCTAssertTrue(session.visibleIndices.isEmpty)
        XCTAssertTrue(session.worstOfNode.isEmpty)
    }

    @MainActor
    func testDeepTreeWithoutFindingsKeepsSelectionVisibleWhenFolded() throws {
        let session = AccessibilitySession(target: Target(kind: .android, app: "fixture", device: "d", id: "id",
                                                        endpoint: BridgeEndpoint(port: 1, token: "t", proof: nil)))
        let nodes = (0..<100).map { id in
            """
            {"id":\(id),"parent":\(id - 1),"depth":\(id),"class":"View","bounds":[0,0,10,10],"flags":[]}
            """
        }.joined(separator: ",")
        let tree = try JSONDecoder().decode(A11yTree.self, from: Data("""
        {"type":"a11yTree","status":"ok","screen":"S","nodes":100,"truncated":false,"ms":1,"tree":[\(nodes)]}
        """.utf8))
        session.apply(try audit(Data("""
        {"type":"a11y","status":"ok","screen":"S","nodes":100,"truncated":false,"ms":1,"findings":[]}
        """.utf8)), tree)
        XCTAssertTrue(session.visibleIndices.isEmpty)
        session.select(node: 99)
        session.toggle(50)
        XCTAssertEqual(session.selected, 50)
        XCTAssertEqual(session.rows.last?.id, 50)
        session.toggle(50)
        XCTAssertEqual(session.rows.last?.id, 99)
    }
}
