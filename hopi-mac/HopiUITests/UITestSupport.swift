import XCTest

extension XCUIApplication {
    func launchViewer() {
        // A previous session may have closed its last window.
        launchArguments += ["-ApplePersistenceIgnoreState", "YES"]
        launch()
    }

    /// Wait for discovery to attach its first target before clicking the toolbar.
    /// The picker moves when the requests pane appears.
    func attach(to appId: String, file: StaticString = #filePath, line: UInt = #line) throws {
        XCTAssertTrue(radioGroups["requests-pane"].waitForExistence(timeout: 40), file: file, line: line)
        buttons["app-picker"].click()
        let target = buttons["target:\(appId)"]
        XCTAssertTrue(target.waitForExistence(timeout: 10), "\(appId) is not in the picker", file: file, line: line)
        target.click()
    }

    func screenshotAttachment(_ name: String) -> XCTAttachment {
        let shot = XCTAttachment(screenshot: windows.firstMatch.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        return shot
    }
}

/// The app and request path the end-to-end tests run against, from the test runner's environment.
struct E2E {
    let appId: String
    let path: String

    init() throws {
        let env = ProcessInfo.processInfo.environment
        appId = try XCTUnwrap(env["HOPI_E2E_APP"], "set TEST_RUNNER_HOPI_E2E_APP")
        path = try XCTUnwrap(env["HOPI_E2E_PATH"], "set TEST_RUNNER_HOPI_E2E_PATH")
    }
}
