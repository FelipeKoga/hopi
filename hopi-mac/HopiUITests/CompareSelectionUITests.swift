import XCTest

/// Selecting rows against a real app: leaving a multiple selection for one row, by mouse or by
/// keyboard, leaves only that row, with its detail in the inspector.
///
/// Needs a running debug app with Hopi and at least two requests, named through the test runner
/// like `DeviceFlowUITests`: TEST_RUNNER_HOPI_E2E_APP and TEST_RUNNER_HOPI_E2E_PATH (text the paths hold, default /items).
final class CompareSelectionUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchViewer()
    }

    override func tearDown() {
        app.terminate()
    }

    @MainActor
    func testPlainClickOnARowOfASelectionOfTwoKeepsOnlyThatRow() throws {
        let appId = try XCTUnwrap(ProcessInfo.processInfo.environment["HOPI_E2E_APP"],
                                  "set TEST_RUNNER_HOPI_E2E_APP")
        try app.attach(to: appId)

        // The path text of each row, as in `DeviceFlowUITests`.
        let path = ProcessInfo.processInfo.environment["HOPI_E2E_PATH"] ?? "/items"
        let rows = app.outlines.staticTexts
            .matching(NSPredicate(format: "value CONTAINS %@ OR label CONTAINS %@", path, path))
        let deadline = Date().addingTimeInterval(30)
        while rows.count < 2 && Date() < deadline { _ = rows.firstMatch.waitForExistence(timeout: 1) }
        XCTAssertGreaterThanOrEqual(rows.count, 2, "the app has made fewer than two requests")

        // The table follows incoming traffic. Keep the same visible pair as new rows arrive.
        let second = rows.count - 1
        rows.element(boundBy: second - 1).click()
        XCTAssertTrue(app.staticTexts["detail-path"].waitForExistence(timeout: 5))

        // Command-click adds the second row: the comparison.
        XCUIElement.perform(withKeyModifiers: .command) { rows.element(boundBy: second).click() }
        XCTAssertTrue(app.descendants(matching: .any)["compare-view"].waitForExistence(timeout: 5))

        // A plain click on one of the two: that row alone, with its detail.
        rows.element(boundBy: second).click()
        XCTAssertTrue(app.staticTexts["detail-path"].waitForExistence(timeout: 5),
                      "the inspector closed or did not show the clicked row")
        XCTAssertFalse(app.descendants(matching: .any)["compare-view"].exists)
    }

    @MainActor
    func testArrowFromAMultipleSelectionKeepsOnlyTheRowItLandsOn() throws {
        let appId = try XCTUnwrap(ProcessInfo.processInfo.environment["HOPI_E2E_APP"],
                                  "set TEST_RUNNER_HOPI_E2E_APP")
        try app.attach(to: appId)

        let path = ProcessInfo.processInfo.environment["HOPI_E2E_PATH"] ?? "/items"
        let rows = app.outlines.staticTexts
            .matching(NSPredicate(format: "value CONTAINS %@ OR label CONTAINS %@", path, path))
        let deadline = Date().addingTimeInterval(30)
        while rows.count < 3 && Date() < deadline { _ = rows.firstMatch.waitForExistence(timeout: 1) }
        XCTAssertGreaterThanOrEqual(rows.count, 3, "the app has made fewer than three requests")

        // Leave a row below the pair for the final down arrow when available.
        rows.element(boundBy: max(1, rows.count - 3)).click()
        XCTAssertTrue(app.staticTexts["detail-path"].waitForExistence(timeout: 5))
        app.outlines.firstMatch.typeKey(.downArrow, modifierFlags: .shift)
        XCTAssertTrue(app.descendants(matching: .any)["compare-view"].waitForExistence(timeout: 5))

        // Up lands on a row of the selection: that row alone, as in Finder.
        app.outlines.firstMatch.typeKey(.upArrow, modifierFlags: [])
        XCTAssertTrue(app.staticTexts["detail-path"].waitForExistence(timeout: 5),
                      "the inspector closed or did not show the row the arrow landed on")
        XCTAssertFalse(app.descendants(matching: .any)["compare-view"].exists)

        // Shift-down again, then down: the row below the pair.
        app.outlines.firstMatch.typeKey(.downArrow, modifierFlags: .shift)
        XCTAssertTrue(app.descendants(matching: .any)["compare-view"].waitForExistence(timeout: 5))
        app.outlines.firstMatch.typeKey(.downArrow, modifierFlags: [])
        XCTAssertTrue(app.staticTexts["detail-path"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.descendants(matching: .any)["compare-view"].exists)
    }
}
