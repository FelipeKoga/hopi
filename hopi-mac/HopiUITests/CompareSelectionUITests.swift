import XCTest

/// Selecting rows against a real app: a plain click on a row of a multiple selection leaves only
/// that row, with its detail in the inspector.
///
/// Needs a running debug app with Hopi and at least two requests, named through the test runner
/// like `DeviceFlowUITests`: TEST_RUNNER_HOPI_E2E_APP and TEST_RUNNER_HOPI_E2E_PATH (text the paths hold, default /items).
final class CompareSelectionUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch()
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
        try XCTSkipIf(rows.count < 2, "the app has made fewer than two requests")

        rows.element(boundBy: 0).click()
        XCTAssertTrue(app.staticTexts["detail-path"].waitForExistence(timeout: 15))

        // Command-click adds the second row: the comparison.
        XCUIElement.perform(withKeyModifiers: .command) { rows.element(boundBy: 1).click() }
        XCTAssertTrue(app.descendants(matching: .any)["compare-view"].waitForExistence(timeout: 15))

        // A plain click on one of the two: that row alone, with its detail.
        rows.element(boundBy: 1).click()
        XCTAssertTrue(app.staticTexts["detail-path"].waitForExistence(timeout: 15),
                      "the inspector closed or did not show the clicked row")
        XCTAssertFalse(app.descendants(matching: .any)["compare-view"].exists)
    }
}
