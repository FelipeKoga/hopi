import XCTest
@testable import Hopi

final class ApksimTests: XCTestCase {
    func testApksimIsDetectedOnlyFromTheHostsOwnProcesses() {
        let uid = 501
        let ps = """
          4100 501 /opt/apksim/bin/apksim adbd --port 16191 --instance probe --headless
          4242 501 /opt/apksim/host/bin/apksim_engine --config /tmp/h/.apksim/run/probe/launcher.conf --set sysprop = a=b -- --run=dev.example.app --install=
          4243 501 /opt/apksim/host/bin/apksim_engine --config /tmp/h/.apksim/run/other/launcher.conf -- --run=dev.example.app
        """
        func detect(serial: String = "127.0.0.1:16191", model: String? = "droidsim", listeners: String? = "4100\n",
                    processes: String = ps, uid: Int = uid, app: String? = "dev.example.app") -> Apksim.App? {
            Apksim.detect(serial: serial, model: model, listeners: listeners, processes: processes, uid: uid, app: app)
        }
        let found = detect()
        XCTAssertEqual(found?.instance, "probe")
        XCTAssertEqual(found?.packageName, "dev.example.app")
        XCTAssertEqual(found?.enginePid, 4242)
        XCTAssertEqual(found?.runDirectory, "/tmp/h/.apksim/run/probe")
        XCTAssertEqual(detect(app: nil)?.packageName, "dev.example.app")
        // Anything that only looks like APKSim is a common device (normal adb flow).
        XCTAssertNil(detect(serial: "emulator-5554"))
        XCTAssertNil(detect(model: "sdk_gphone64_arm64"))
        XCTAssertNil(detect(listeners: nil))
        XCTAssertNil(detect(listeners: "4100\n4101\n"))
        XCTAssertNil(detect(uid: 502))
        XCTAssertNil(detect(processes: ps.replacingOccurrences(of: "/opt/apksim/bin/apksim adbd", with: "/usr/bin/nc adbd")))
        XCTAssertNil(detect(processes: ps.replacingOccurrences(of: "--instance probe", with: "--instance missing")))
        XCTAssertNil(detect(app: "dev.example.other"))
    }

    /// APKSim names an abstract socket's host file after the name's 64-bit FNV-1a, as it did for
    /// `@hopi.dev.koga.hopi.sample` (`ds-abs-<pid>-7e5139aa078f01ba.sock`).
    func testTheBridgeSocketIsNamedAfterItsAbstractName() {
        XCTAssertEqual(Apksim.fnv1a64("hopi.dev.koga.hopi.sample"), "7e5139aa078f01ba")
        XCTAssertEqual(Apksim.fnv1a64("hopi.dev.koga.hopi.sample.second"), "d7810f6b7b0ced68")
        XCTAssertEqual(Apksim.fnv1a64(""), "cbf29ce484222325")
    }

    /// A USB iPhone's Connect answer: usbmuxd spells the code `Number` in a `Result` message.
    func testUsbmuxResultReadsTheNumber() throws {
        func body(_ plist: [String: Any]) throws -> Data {
            try PropertyListSerialization.data(fromPropertyList: plist, format: .xml, options: 0)
        }
        XCTAssertEqual(Usbmux.result(try body(["MessageType": "Result", "Number": 0])), 0)
        XCTAssertEqual(Usbmux.result(try body(["MessageType": "Result", "Number": 3])), 3)
        XCTAssertNil(Usbmux.result(try body(["MessageType": "Attached", "Number": 0])))
        XCTAssertNil(Usbmux.result(try body(["Result": 0])))
    }
}
