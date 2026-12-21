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

/// Runs with the same app and traffic as CompareSelectionUITests. Never clears the app's store.
final class RequestMethodUITests: XCTestCase {
    @MainActor
    private func launch(_ e2e: E2E) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--app", e2e.appId]
        app.launchViewer()
        return app
    }

    @MainActor
    func testMoreKeepsMultipleChoicesOpenAndResetRestoresTraffic() throws {
        let e2e = try E2E()
        let app = launch(e2e)
        defer { app.terminate() }

        let row = app.outlines.staticTexts
            .matching(NSPredicate(format: "value CONTAINS %@ OR label CONTAINS %@", e2e.path, e2e.path)).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 30))
        app.typeKey("f", modifierFlags: .command)
        app.searchFields.firstMatch.typeText("hopi-no-match-\(UUID().uuidString)")
        let reset = app.buttons["request-reset-filters"]
        XCTAssertTrue(reset.waitForExistence(timeout: 5))
        XCTAssertFalse(app.descendants(matching: .any)["export"].isEnabled)

        let more = app.buttons["request-method-more"]
        more.click()
        let head = app.buttons["request-method:HEAD"]
        XCTAssertTrue(head.waitForExistence(timeout: 5))
        head.click()
        app.buttons["request-method:OPTIONS"].click()
        XCTAssertTrue(head.exists)
        app.typeKey(.escape, modifierFlags: [])
        XCTAssertTrue(head.waitForNonExistence(timeout: 5))
        XCTAssertEqual(more.value as? String, "2 selected")

        reset.click()
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertEqual(more.value as? String, "0 selected")
        XCTAssertTrue(app.descendants(matching: .any)["export"].isEnabled)
    }

    @MainActor
    func testFilteringAComparisonKeepsOnlyVisibleRowsSelected() throws {
        let e2e = try E2E()
        let app = launch(e2e)
        defer { app.terminate() }

        let get = app.outlines.staticTexts["GET"].firstMatch
        let post = app.outlines.staticTexts["POST"].firstMatch
        try XCTSkipUnless(get.waitForExistence(timeout: 10) && post.exists, "needs GET and POST traffic")
        let getChip = app.buttons["request-method:GET"]
        let postChip = app.buttons["request-method:POST"]
        let detail = app.staticTexts["detail-path"]
        let compare = app.descendants(matching: .any)["compare-view"]
        get.click()
        XCTAssertTrue(detail.waitForExistence(timeout: 5))
        XCUIElement.perform(withKeyModifiers: .command) { post.click() }
        XCTAssertTrue(compare.waitForExistence(timeout: 5))

        getChip.click()
        XCTAssertTrue(detail.waitForExistence(timeout: 5))
        XCTAssertFalse(post.exists)
        XCTAssertTrue(getChip.isSelected)
        postChip.click()
        XCTAssertTrue(post.waitForExistence(timeout: 5))
        XCTAssertTrue(detail.exists)
        XCTAssertFalse(compare.exists)
        XCUIElement.perform(withKeyModifiers: .option) { postChip.click() }
        XCTAssertTrue(detail.waitForNonExistence(timeout: 5))
        XCTAssertFalse(get.exists)
        XCTAssertTrue(post.exists)
        postChip.click()
        XCTAssertTrue(get.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["request-method-all"].isSelected)
        XCTAssertFalse(detail.exists)
    }

    @MainActor
    func testOpenHiddenRequestFromTimeline() throws {
        let e2e = try E2E()
        let app = launch(e2e)
        defer { app.terminate() }

        let get = app.outlines.staticTexts["GET"].firstMatch
        try XCTSkipUnless(get.waitForExistence(timeout: 10), "needs GET traffic")
        app.buttons["request-method:POST"].click()
        XCTAssertFalse(get.exists)
        app.typeKey("4", modifierFlags: .command)
        let hidden = app.outlines.staticTexts
            .matching(NSPredicate(format: "label BEGINSWITH 'GET ' OR value BEGINSWITH 'GET '")).firstMatch
        try XCTSkipUnless(hidden.waitForExistence(timeout: 8), "needs a GET in Timeline")
        hidden.click()
        let open = app.buttons["Open in Requests"]
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        open.click()
        XCTAssertTrue(app.buttons["request-method-all"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["request-method-all"].isSelected)
        XCTAssertTrue(get.exists)
        XCTAssertTrue(app.staticTexts["detail-path"].waitForExistence(timeout: 5))
    }

    @MainActor
    func testNarrowWindowKeepsEveryMethodReachableBesideTheInspector() throws {
        let e2e = try E2E()
        let app = launch(e2e)
        defer { app.terminate() }

        let row = app.outlines.staticTexts
            .matching(NSPredicate(format: "value CONTAINS %@ OR label CONTAINS %@", e2e.path, e2e.path)).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 30))
        let more = app.buttons["request-method-more"]
        let fullWidth = more.frame.maxX - app.outlines.firstMatch.frame.minX
        let window = app.windows.firstMatch
        let edge = window.coordinate(withNormalizedOffset: CGVector(dx: 1, dy: 0.75))
        let original = window.frame.width
        edge.click(forDuration: 0.2, thenDragTo: edge.withOffset(CGVector(dx: 960 - original, dy: 0)))
        defer {
            let right = window.coordinate(withNormalizedOffset: CGVector(dx: 1, dy: 0.75))
            right.click(forDuration: 0.2, thenDragTo: right.withOffset(CGVector(dx: original - window.frame.width, dy: 0)))
        }
        row.click()
        XCTAssertTrue(app.staticTexts["detail-path"].waitForExistence(timeout: 5))
        let table = app.outlines.firstMatch.frame
        XCTAssertLessThanOrEqual(more.frame.maxX, table.maxX)
        XCTAssertTrue(app.buttons["request-method-all"].isHittable)
        if table.width < fullWidth {
            XCTAssertFalse(app.buttons["request-method:DELETE"].exists)
        }
        add(app.screenshotAttachment("narrow-request-methods"))
        more.click()
        XCTAssertTrue(app.buttons["request-method:HEAD"].waitForExistence(timeout: 5))
        for method in ["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "CONNECT", "TRACE"] {
            XCTAssertEqual(app.buttons.matching(identifier: "request-method:\(method)").count, 1, method)
        }
        app.typeKey(.escape, modifierFlags: [])
    }
}
