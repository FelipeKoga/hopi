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

    func testAnotherEmulatorOnTheSamePortIsNotTheOneChosen() {
        func emulator(_ avd: String) -> Target {
            target(.android, Adb.targetId(serial: "emulator-5554", app: "dev.koga.app", avd: avd))
        }
        XCTAssertNil(Viewer.match(for: emulator("Pixel_8"), in: [emulator("Tablet")]))
        XCTAssertEqual(Viewer.match(for: emulator("Pixel_8"), in: [emulator("Pixel_8")]), emulator("Pixel_8"))
        XCTAssertTrue(LaunchTarget(arguments: ["--device", "emulator-5554"]).matches(emulator("Pixel_8")))
    }

    func testAnAppReinstalledOnTheSameSimulatorIsFound() {
        let now = simulator("A", "2")
        XCTAssertEqual(Viewer.match(for: simulator("A", "1"), in: [simulator("A", "3", app: "other"), simulator("B", "1"), now]), now)
    }

    func testAnotherJvmProcessIsNotTheOneChosen() {
        let chosen = target(.jvm, "/hopi/10/bridge.json")
        XCTAssertNil(Viewer.match(for: chosen, in: [target(.jvm, "/hopi/11/bridge.json")]))
    }

    @MainActor
    func testTimelineReplacesEverySourceWhenSwitchingApps() async throws {
        let first = simulator("A", "1")
        let second = simulator("B", "2")
        let viewer = Viewer { [first, second] in [first, second] }
        viewer.mode = .logs
        await viewer.scan()
        let requests = try XCTUnwrap(viewer.session)
        let logs = try XCTUnwrap(viewer.logs)
        let events = try XCTUnwrap(viewer.events)
        viewer.selectedTarget = second.id
        XCTAssertTrue(requests !== viewer.session && logs !== viewer.logs && events !== viewer.events)
        XCTAssertEqual(viewer.session?.target, second)
        XCTAssertEqual(viewer.logs?.target, second)
        XCTAssertEqual(viewer.events?.target, second)
        viewer.selectedTarget = nil
        XCTAssertNil(viewer.session)
        XCTAssertNil(viewer.logs)
        XCTAssertNil(viewer.events)
    }

    @MainActor
    private final class Bridge: SessionConnection {
        var sent: [[String: Any]] = []
        var closed = false
        var commands: [String] { sent.compactMap { $0["cmd"] as? String } }
        private var event: (LineConnection.Event) -> Void = { _ in }

        func start(_ onEvent: @escaping (LineConnection.Event) -> Void) { event = onEvent }
        func send(_ command: [String: Any]) { sent.append(command) }
        func close() { closed = true }
        func reply(_ json: String) { event(.line(Data(json.utf8))) }
        func disconnect() { event(.closed(nil)) }
        func hello(supported: Bool = true, proof: String = "ok") {
            reply(#"{"type":"hello","app":"app","platform":"android","fullBodies":\#(supported),"proof":"\#(proof)"}"#)
        }
    }

    @MainActor
    private func attached(_ stream: Bridge, _ commands: Bridge, supported: Bool = true) -> Session {
        let target = Target(kind: .android, app: "app", device: "d", id: "1",
                            endpoint: BridgeEndpoint(port: 1, token: "t", proof: "ok"))
        var connections = [stream, commands]
        let session = Session(target: target) { _ in connections.removeFirst() }
        session.start()
        stream.hello(supported: supported)
        return session
    }

    @MainActor
    func testFullBodiesRequiresOptInAndConfirmationOnTheVerifiedCommandConnection() {
        let stream = Bridge(), commands = Bridge()
        let session = attached(stream, commands)
        XCTAssertEqual(stream.commands, ["hello", "tail"])
        XCTAssertTrue(commands.sent.isEmpty)
        XCTAssertFalse(session.fullBodies)

        session.setFullBodies(true)
        XCTAssertEqual(commands.commands, ["hello"])
        commands.hello()
        XCTAssertEqual(commands.commands, ["hello", "capture.set"])
        XCTAssertEqual(commands.sent.last?["fullBodies"] as? Bool, true)
        XCTAssertFalse(session.fullBodies)
        XCTAssertTrue(session.changingFullBodies)
        commands.reply(#"{"type":"capture","fullBodies":true,"maxBodyBytes":8388608}"#)
        XCTAssertTrue(session.fullBodies)
        XCTAssertFalse(session.changingFullBodies)

        session.setFullBodies(false)
        XCTAssertEqual(commands.sent.last?["fullBodies"] as? Bool, false)
        commands.reply(#"{"type":"capture","fullBodies":false,"maxBodyBytes":0}"#)
        XCTAssertFalse(session.fullBodies)
        XCTAssertNil(session.fullBodiesError)
        XCTAssertEqual(stream.commands, ["hello", "tail"])
        XCTAssertFalse(commands.closed)
    }

    @MainActor
    func testFullBodiesRejectsUnsupportedAppsBadProofAndUnconfirmedChanges() {
        let legacy = Bridge()
        let older = attached(Bridge(), legacy, supported: false)
        older.setFullBodies(true)
        XCTAssertTrue(legacy.sent.isEmpty)

        for (supported, proof) in [(true, "wrong"), (false, "ok")] {
            let commands = Bridge()
            let session = attached(Bridge(), commands)
            session.setFullBodies(true)
            commands.hello(supported: supported, proof: proof)
            XCTAssertEqual(commands.commands, ["hello"])
            XCTAssertTrue(commands.closed)
            commands.disconnect()
            XCTAssertFalse(session.changingFullBodies)
            XCTAssertFalse(session.fullBodies)
        }

        let commands = Bridge()
        let session = attached(Bridge(), commands)
        session.setFullBodies(true)
        commands.hello()
        commands.reply(#"{"type":"error","code":"UNSUPPORTED"}"#)
        XCTAssertTrue(commands.closed)
        XCTAssertNotNil(session.fullBodiesError)
        XCTAssertFalse(session.fullBodies)
    }

    @MainActor
    func testStoppingDuringOptInIgnoresALateConfirmation() {
        let stream = Bridge(), commands = Bridge()
        let session = attached(stream, commands)
        session.setFullBodies(true)
        commands.hello()
        session.stop()
        XCTAssertTrue(stream.closed)
        XCTAssertTrue(commands.closed)
        commands.reply(#"{"type":"capture","fullBodies":true}"#)
        XCTAssertFalse(session.changingFullBodies)
        XCTAssertFalse(session.fullBodies)
        XCTAssertNil(session.fullBodiesError)
    }

    @MainActor
    func testFullBodiesEndsWithEitherConnectionAndReconnectStartsOff() {
        for loseStream in [true, false] {
            let stream = Bridge(), commands = Bridge()
            let session = attached(stream, commands)
            session.setFullBodies(true)
            commands.hello()
            commands.reply(#"{"type":"capture","fullBodies":true}"#)
            XCTAssertTrue(session.fullBodies)
            if loseStream {
                stream.disconnect()
                XCTAssertTrue(commands.closed)
            } else {
                commands.disconnect()
                XCTAssertEqual(session.status, .live)
            }
            XCTAssertFalse(session.fullBodies)
            let replacement = Bridge()
            let next = attached(replacement, Bridge())
            XCTAssertFalse(next.fullBodies)
            XCTAssertEqual(replacement.commands, ["hello", "tail"])
        }
    }

    /// The scans a viewer asks for: each waits until the test answers it.
    private actor Scans {
        private(set) var started = 0
        private var waiting: [CheckedContinuation<[Target], Never>] = []

        func scan() async -> [Target] {
            started += 1
            return await withCheckedContinuation { waiting.append($0) }
        }

        func answer(_ targets: [Target]) async {
            for _ in 0..<500 where waiting.isEmpty { try? await Task.sleep(for: .milliseconds(10)) }
            guard !waiting.isEmpty else { return XCTFail("no scan was asked for") }
            waiting.removeFirst().resume(returning: targets)
        }
    }

    @MainActor
    private func until(_ what: String, _ condition: () -> Bool) async throws {
        for _ in 0..<500 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(condition(), what)
    }

    @MainActor
    func testReconnectAttachesToTheChosenAppOnlyAndLooksAgainAfterARunningScan() async throws {
        let scans = Scans()
        let viewer = Viewer { await scans.scan() }
        let chosen = simulator("A", "1")
        let other = target(.android, "android:x:dev.koga.app")

        let first = Task { await viewer.scan() }
        await scans.answer([chosen])
        await first.value
        XCTAssertEqual(viewer.selectedTarget, chosen.id)
        // Nothing listens on the test's port, so the session closes.
        try await until("the session closes") { viewer.disconnected }
        let closed = try XCTUnwrap(viewer.session)

        // A scan that started before the app was back, with Reconnect pressed while it runs.
        let early = Task { await viewer.scan() }
        try await until("the scan runs") { viewer.scanning }
        viewer.reconnect()
        await scans.answer([other])
        await early.value
        XCTAssertEqual(viewer.selectedTarget, chosen.id)
        XCTAssertTrue(viewer.session === closed, "no other app is attached")

        // Reconnect looks again by itself, and finds the app.
        await scans.answer([other, chosen])
        try await until("a new session") { viewer.session !== closed }
        XCTAssertEqual(viewer.session?.target, chosen)
        let started = await scans.started
        XCTAssertEqual(started, 3)
    }
}
