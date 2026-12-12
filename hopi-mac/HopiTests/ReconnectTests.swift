import XCTest
@testable import Hopi

/// Which app Reconnect attaches to: the one that was chosen, never another.
final class ReconnectTests: XCTestCase {
    private func target(_ kind: Target.Kind, _ id: String, app: String = "dev.koga.app") -> Target {
        Target(kind: kind, app: app, device: "d", id: id, endpoint: BridgeEndpoint(port: 1, token: "t", proof: nil))
    }

    private func simulator(_ udid: String, _ container: String, app: String = "dev.koga.app") -> Target {
        target(.simulator, "/Devices/\(udid)/data/Containers/\(container)/bridge.json", app: app)
    }

    func testTheSameIdIsFound() {
        let chosen = simulator("A", "1")
        XCTAssertEqual(Viewer.match(for: chosen, in: [target(.android, "android:x:dev.koga.app"), chosen]), chosen)
    }

    func testTheSameAppOnAnotherDeviceIsNotTheOneChosen() {
        let others = [target(.android, "android:x:dev.koga.app"), simulator("B", "1")]
        XCTAssertNil(Viewer.match(for: simulator("A", "1"), in: others))
        XCTAssertNil(Viewer.match(for: target(.android, "android:y:dev.koga.app"), in: others))
    }

    func testAnAppReinstalledOnTheSameSimulatorIsFound() {
        let now = simulator("A", "2")
        XCTAssertEqual(Viewer.match(for: simulator("A", "1"), in: [simulator("A", "3", app: "other"), simulator("B", "1"), now]), now)
    }

    func testAnotherJvmProcessIsNotTheOneChosen() {
        let chosen = target(.jvm, "/hopi/10/bridge.json")
        XCTAssertNil(Viewer.match(for: chosen, in: [target(.jvm, "/hopi/11/bridge.json")]))
    }
}
