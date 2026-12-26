import Network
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

    @MainActor
    private final class Transport: LineTransport {
        var stateUpdateHandler: (@Sendable (NWConnection.State) -> Void)?
        var writes: [Data] = []
        var cancelled = false
        private var read: (@Sendable (Data?, NWConnection.ContentContext?, Bool, NWError?) -> Void)?

        func start(queue: DispatchQueue) {}
        func cancel() { cancelled = true }
        func write(_ data: Data) { writes.append(data) }
        func receive(minimumIncompleteLength: Int, maximumLength: Int,
                     completion: @escaping @Sendable (Data?, NWConnection.ContentContext?, Bool, NWError?) -> Void) {
            XCTAssertNil(read)
            read = completion
        }

        func reply(_ bytes: Data) {
            guard let read else { return XCTFail("no read pending") }
            self.read = nil
            read(bytes, nil, false, nil)
        }
    }

    @MainActor
    func testUsbWaitsForConnectResultBeforeTokenAndQueuedCommands() throws {
        var endpoint = BridgeEndpoint(port: 1234, token: "TOKEN", proof: nil)
        endpoint.usbDevice = 42
        let connect = Usbmux.connect(device: 42, port: 1234)
        for (code, cancel) in [(0, false), (3, false), (0, true)] {
            let transport = Transport()
            let line = LineConnection(endpoint: endpoint) { _ in transport }
            var closed = 0
            line.start { if case .closed = $0 { closed += 1 } }
            line.send(["cmd": "hello"])
            line.send(["cmd": "list"])
            XCTAssertEqual(transport.writes, [connect])
            let body = try PropertyListSerialization.data(fromPropertyList: ["MessageType": "Result", "Number": code],
                                                          format: .xml, options: 0)
            var header = Data()
            for field in [UInt32(16 + body.count), 1, 8, 1] {
                withUnsafeBytes(of: field.littleEndian) { header.append(contentsOf: $0) }
            }
            transport.reply(header)
            XCTAssertEqual(transport.writes, [connect])
            if cancel { line.close() }
            transport.reply(body)
            if code == 0 && !cancel {
                let lines = transport.writes.dropFirst().map { String(decoding: $0, as: UTF8.self) }
                XCTAssertEqual(lines, ["TOKEN\n", "{\"cmd\":\"hello\"}\n", "{\"cmd\":\"list\"}\n"])
                line.close()
            } else {
                XCTAssertTrue(transport.cancelled)
                XCTAssertEqual(transport.writes, [connect])
            }
            let sent = transport.writes
            line.send(["cmd": "hello"])
            XCTAssertEqual(transport.writes, sent)
            transport.stateUpdateHandler?(.cancelled)
            XCTAssertEqual(closed, 1)
        }
    }

    @MainActor
    func testTCPAndApksimSendTokenThenHelloImmediately() {
        for path in [nil, "/tmp/apksim.sock"] {
            var endpoint = BridgeEndpoint(port: 1234, token: "TOKEN", proof: nil)
            endpoint.unixSocket = path
            let transport = Transport()
            let line = LineConnection(endpoint: endpoint) { _ in transport }
            line.start { _ in }
            line.send(["cmd": "hello"])
            XCTAssertEqual(transport.writes.map { String(decoding: $0, as: UTF8.self) }, ["TOKEN\n", "{\"cmd\":\"hello\"}\n"])
            line.close()
        }
    }

    @MainActor
    func testProbeReleasesItsConnectionOnHelloFailureAndTimeout() async {
        let endpoint = BridgeEndpoint(port: 1234, token: "TOKEN", proof: nil)
        enum Result { case hello, failure, timeout }
        for result in [Result.hello, .failure, .timeout] {
            let transport = Transport()
            weak var probe: LineConnection?
            let hello = await Discovery.probe(endpoint, timeout: result == .timeout ? 0 : 2) { endpoint in
                let line = LineConnection(endpoint: endpoint) { _ in transport }
                probe = line
                DispatchQueue.main.async {
                    switch result {
                    case .hello:
                        let reply = #"{"type":"hello","app":"test","platform":"ios"}"# + "\n"
                        transport.reply(Data(reply.utf8))
                        transport.stateUpdateHandler?(.cancelled)
                    case .failure: transport.stateUpdateHandler?(.failed(.posix(.ECONNREFUSED)))
                    case .timeout: break
                    }
                }
                return line
            }
            XCTAssertEqual(hello?.app, result == .hello ? "test" : nil)
            XCTAssertTrue(transport.cancelled)
            XCTAssertNil(probe)
        }
    }
}
