import AppKit
import XCTest

/// Rules and performance against a real app, end to end. Like [DeviceFlowUITests], needs a running
/// debug app with Hopi, named through TEST_RUNNER_HOPI_E2E_APP and TEST_RUNNER_HOPI_E2E_PATH, and
/// something making that request again while the rule test waits.
final class RulesPerfUITests: XCTestCase {
    private var app: XCUIApplication!

    @MainActor
    override func setUp() async throws {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchViewer()
    }

    @MainActor
    override func tearDown() async throws {
        app.terminate()
    }

    /// A fail rule added in the viewer fails the app's next request, which the list marks.
    @MainActor
    func testAFailRuleFailsTheNextRequest() throws {
        let e2e = try E2E()
        try app.attach(to: e2e.appId)

        openPane("Rules")
        let label = "hopi-e2e-\(UUID().uuidString)"
        addFailRule(path: e2e.path, label: label)
        add(app.screenshotAttachment("rules"))
        let ruleID = try waitForHit(label)

        // The next request to the path fails, marked with the rule.
        openPane("Requests")
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 10))
        search.click()
        search.typeText(e2e.path)
        let failed = request(matchingRule: ruleID)
        XCTAssertTrue(failed.staticTexts["ERR"].waitForExistence(timeout: 90), "No request to \(e2e.path) failed by \(label)")
        XCTAssertTrue(failed.staticTexts["fail"].exists)
        add(app.screenshotAttachment("failed-by-rule"))
    }

    /// "Mock This Response" makes a mock of a recorded request that the app then serves.
    @MainActor
    func testMockThisResponseServesTheMock() throws {
        let e2e = try E2E()
        try app.attach(to: e2e.appId)
        openPane("Requests")

        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 10))
        search.click()
        search.typeText(e2e.path)
        let complete = app.outlines.staticTexts.matching(NSPredicate(
            format: "identifier BEGINSWITH 'request-path:complete:' AND (value CONTAINS %@ OR label CONTAINS %@)",
            e2e.path, e2e.path
        ))
        XCTAssertTrue(complete.firstMatch.waitForExistence(timeout: 30), "No completed response to mock")
        try XCTUnwrap(complete.allElementsBoundByIndex.last).rightClick()
        let mock = app.menuItems["Mock This Response…"]
        XCTAssertTrue(mock.wait(for: \.isEnabled, toEqual: true, timeout: 5))
        mock.click()

        let status = app.textFields["rule-status"]
        XCTAssertTrue(status.waitForExistence(timeout: 10), "the mock form did not open")
        status.click()
        status.typeText("418")
        // A body too long for one command line: it goes up as a blob, in slices.
        let body = "{\"pad\":\"" + String(repeating: "x", count: 4989) + "\"}"
        NSPasteboard.general.clearContents()
        XCTAssertTrue(NSPasteboard.general.setString(body, forType: .string))
        let bodyField = app.textViews["rule-body"]
        XCTAssertTrue(bodyField.exists)
        bodyField.click()
        app.typeKey("v", modifierFlags: .command)
        app.typeKey(.return, modifierFlags: [])
        let pasted = NSPredicate(format: "value == %@", body + "\n")
        let ready = XCTNSPredicateExpectation(predicate: pasted, object: bodyField)
        wait(for: [ready], timeout: 5)
        let label = "hopi-e2e-\(UUID().uuidString)"
        saveTemporaryRule(label)
        let ruleID = try waitForHit(label)

        // The app serves it: a 418 shows up for the path.
        openPane("Requests")
        let response = request(matchingRule: ruleID)
        XCTAssertTrue(response.staticTexts["418"].waitForExistence(timeout: 90), "The app did not serve \(label)")
        XCTAssertTrue(response.staticTexts["mock"].exists)
        XCTAssertTrue(response.staticTexts["5.0 KB"].exists, "The mock's 5000-byte body was not served")
        add(app.screenshotAttachment("mocked"))
    }

    /// Exercise the same teardown path after a throw, with an identical rule already present.
    @MainActor
    func testRuleCleanupAfterFailureKeepsTheSentinel() throws {
        let e2e = try E2E()
        try app.attach(to: e2e.appId)
        openPane("Rules")
        let sentinel = "hopi-e2e-\(UUID().uuidString)"
        let temporary = "hopi-e2e-\(UUID().uuidString)"
        let path = "/\(sentinel)"
        addFailRule(path: path, label: sentinel)
        // XCTest runs this after the second rule's cleanup and before the sentinel's.
        addTeardownBlock { [app = self.app!] in
            XCTAssertFalse(app.staticTexts["rule-label:\(temporary)"].exists)
            XCTAssertTrue(app.staticTexts["rule-label:\(sentinel)"].exists)
        }
        func interruptedTest() throws {
            addFailRule(path: path, label: temporary)
            throw CancellationError()
        }
        XCTAssertThrowsError(try interruptedTest())
    }

    /// Export writes the requests shown as HAR, each fetched in full.
    @MainActor
    func testExportWritesHar() throws {
        let e2e = try E2E()
        try app.attach(to: e2e.appId)
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 10))
        search.click()
        search.typeText(e2e.path)
        let row = app.outlines.staticTexts
            .matching(NSPredicate(format: "value CONTAINS %@ OR label CONTAINS %@", e2e.path, e2e.path)).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 30))

        // Save inside the runner's own temporary directory so it can verify and remove the export.
        let files = FileManager.default
        let name = "hopi-e2e-\(UUID().uuidString)"
        let folder = files.temporaryDirectory.appendingPathComponent(name, isDirectory: true)
        try files.createDirectory(at: folder, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        addTeardownBlock { try FileManager.default.removeItem(at: folder) }
        let file = folder.appendingPathComponent("\(name).har")
        app.descendants(matching: .any)["export"].click()
        app.menuItems["Export as HAR…"].click()
        let panel = app.sheets.firstMatch.exists ? app.sheets.firstMatch : app.dialogs.firstMatch
        XCTAssertTrue(panel.waitForExistence(timeout: 10), "no save panel")
        app.typeKey("a", modifierFlags: .command)
        app.typeText(file.lastPathComponent)
        app.typeKey("g", modifierFlags: [.command, .shift])
        app.typeText(folder.path + "\r")
        let save = panel.buttons["Save"]
        XCTAssertTrue(save.wait(for: \.isHittable, toEqual: true, timeout: 10))
        save.click()

        let saved = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Saved ' OR value BEGINSWITH 'Saved '")).firstMatch
        XCTAssertTrue(saved.waitForExistence(timeout: 30), "the export did not finish")
        let properties = try file.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
        XCTAssertEqual(properties.isRegularFile, true)
        XCTAssertGreaterThan(try XCTUnwrap(properties.fileSize), 0)
        add(app.screenshotAttachment("exported"))
    }

    /// The performance view tails the app: CPU samples arrive and chart.
    @MainActor
    func testPerformanceChartsTheAppsCpu() throws {
        let e2e = try E2E()
        try app.attach(to: e2e.appId)

        app.typeKey("2", modifierFlags: .command)
        let cpu = app.descendants(matching: .any)["monitor:cpu"]
        XCTAssertTrue(cpu.waitForExistence(timeout: 15), "the app lists no CPU monitor")
        let stopped = app.staticTexts["CPU is off"]
        if stopped.exists { cpu.click() }

        // The card shows its unit next to the latest value once a sample arrived.
        XCTAssertTrue(app.staticTexts["%"].waitForExistence(timeout: 30), "no CPU sample arrived")
        add(app.screenshotAttachment("performance"))
    }

    @MainActor
    private func addFailRule(path: String, label: String) {
        let addRule = app.descendants(matching: .any)["add-rule"]
        XCTAssertTrue(addRule.waitForExistence(timeout: 10))
        addRule.click()
        app.menuItems["Fail"].click()
        let match = app.textFields["rule-match"]
        XCTAssertTrue(match.waitForExistence(timeout: 5))
        match.click()
        match.typeText("GET \(path)")
        saveTemporaryRule(label)
    }

    @MainActor
    private func saveTemporaryRule(_ label: String) {
        let field = app.textFields["rule-label"]
        field.click()
        field.typeText(label)
        let times = app.textFields["rule-times"]
        times.click()
        times.typeText("1")
        guard field.value as? String == label, times.value as? String == "1" else {
            return XCTFail("Refusing to save a rule without its unique label and one-hit limit")
        }

        // Register before submitting: the app may save the rule even if the reply is lost.
        addTeardownBlock { [app = self.app!] in
            if app.buttons["rule-save"].exists { app.typeKey(.escape, modifierFlags: []) }
            if app.buttons["Reconnect"].exists { app.buttons["Reconnect"].click() }
            let pane = app.radioGroups["requests-pane"].radioButtons["Rules"]
            guard pane.wait(for: \.isHittable, toEqual: true, timeout: 10) else {
                return XCTFail("Cannot check cleanup of \(label): the app is unavailable")
            }
            pane.click()
            let matches = app.staticTexts.matching(NSPredicate(format: "identifier == %@", "rule-label:\(label)"))
            guard matches.firstMatch.waitForExistence(timeout: 10), matches.count == 1 else {
                return XCTFail("Cannot identify exactly one rule named \(label)")
            }
            matches.element.rightClick()
            // A concurrent change may have moved the row under the pointer.
            let remove = app.menuItems.matching(NSPredicate(format: "identifier == %@", "remove-rule:\(label)")).element
            guard remove.waitForExistence(timeout: 5) else {
                app.typeKey(.escape, modifierFlags: [])
                return XCTFail("Refusing to remove a different rule while cleaning up \(label)")
            }
            remove.click()
            XCTAssertTrue(matches.firstMatch.waitForNonExistence(timeout: 10), "Failed to remove \(label)")
            XCTAssertTrue(app.descendants(matching: .any)["add-rule"].exists, "Lost the app while removing \(label)")
        }
        app.buttons["rule-save"].click()
        XCTAssertTrue(app.staticTexts["rule-label:\(label)"].waitForExistence(timeout: 10), "Missing \(label)")
    }

    /// Old requests may have the same status. Require a hit on this test's one-shot rule.
    @MainActor
    private func waitForHit(_ label: String) throws -> Int64 {
        let prefix = "rule-hits:\(label):"
        let hit = app.staticTexts.matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND (label == '1 of 1' OR value == '1 of 1')", prefix
        )).element
        XCTAssertTrue(hit.waitForExistence(timeout: 90), "No request matched \(label)")
        return try XCTUnwrap(Int64(hit.identifier.dropFirst(prefix.count)))
    }

    /// Rule IDs are new within each app process, and a one-shot rule identifies a single request.
    @MainActor
    private func request(matchingRule id: Int64) -> XCUIElement {
        app.outlines.outlineRows.containing(.staticText, identifier: "request-rule:\(id)").element
    }

    // ⌘1 preserves the current pane. The macOS picker exposes radio buttons.
    @MainActor
    private func openPane(_ name: String) {
        let pane = app.radioGroups["requests-pane"].radioButtons[name]
        XCTAssertTrue(pane.waitForExistence(timeout: 10))
        pane.click()
    }
}
