import Foundation

/// APKSim (droidsim), as the host detects it: never from what the app or a peer says (docs/APKSIM.md).
///
/// Every step must match, or the device is a common one with the normal adb flow:
/// 1. adb lists it ready, with model `droidsim`, at a loopback serial `127.0.0.1:PORT`;
/// 2. exactly one process listens on that port, run by this user: `apksim adbd … --instance NAME`;
/// 3. exactly one process of this user is the engine of that instance (`apksim_engine --config
///    …/.apksim/run/NAME/launcher.conf … --run=PACKAGE`).
///
/// Then the app's bridge socket and proof file are host files of this user, read without run-as or
/// adb forward (APKSim serves neither). The key still goes first and `hello.proof` is still checked.
nonisolated enum Apksim {
    struct App: Sendable, Hashable {
        let serial: String
        let instance: String
        let packageName: String
        let runDirectory: String
        let enginePid: Int
    }

    struct HostProcess {
        let pid: Int
        let uid: Int
        let args: [String]
        var program: String { args.first.map { ($0 as NSString).lastPathComponent } ?? "" }

        /// `--flag value` or `--flag=value`.
        func value(of flag: String) -> String? {
            if let index = args.firstIndex(of: flag) { return args.indices.contains(index + 1) ? args[index + 1] : nil }
            return args.first { $0.hasPrefix("\(flag)=") }.map { String($0.dropFirst(flag.count + 1)) }
        }
    }

    static let model = "droidsim"
    static let offSwitch = "--no-trust-host-simulator"

    /// Host trust for a detected APKSim device: on unless the viewer was started with the switch.
    static var trusted: Bool { !ProcessInfo.processInfo.arguments.contains(offSwitch) }

    static func refusal(serial: String) -> String {
        "\(serial) is an APKSim device and host trust is off (\(offSwitch)): its app runs as a macOS "
            + "process without Android uid isolation, so Hopi does not connect to it (docs/APKSIM.md)."
    }

    /// `ps -A -o pid=,uid=,command=`; a path with a space splits, which then matches nothing.
    static func parse(processes output: String) -> [HostProcess] {
        output.split(separator: "\n").compactMap { line in
            let fields = line.split(whereSeparator: \.isWhitespace).map(String.init)
            guard fields.count >= 3, let pid = Int(fields[0]), let uid = Int(fields[1]) else { return nil }
            return HostProcess(pid: pid, uid: uid, args: Array(fields.dropFirst(2)))
        }
    }

    /// The pure part of the detection: [listeners] is `lsof -t` for the serial's port, [processes] `ps`.
    static func detect(serial: String, model: String?, listeners: String?, processes: String?, uid: Int, app: String?) -> App? {
        guard model == Self.model, let match = serial.wholeMatch(of: /127\.0\.0\.1:(\d{1,5})/),
              let port = Int(match.1), (1...65535).contains(port),
              let listeners, let processes else { return nil }
        let pids = Set(listeners.split(whereSeparator: \.isNewline).compactMap { Int($0.trimmingCharacters(in: .whitespaces)) })
        guard pids.count == 1, let listener = pids.first else { return nil }
        let table = parse(processes: processes)
        guard let adbd = table.first(where: { $0.pid == listener }), adbd.uid == uid,
              adbd.program == "apksim", adbd.args.contains("adbd"),
              let instance = adbd.value(of: "--instance"), instance.wholeMatch(of: /[A-Za-z0-9._-]{1,128}/) != nil
        else { return nil }
        let config = "/.apksim/run/\(instance)/launcher.conf"
        let package = app.map { String($0.split(separator: ":").first ?? Substring($0)) }
        let engines = table.filter { process in
            process.uid == uid && process.program == "apksim_engine"
                && process.value(of: "--config")?.hasSuffix(config) == true
                && process.value(of: "--run").map { package == nil || $0 == package } == true
        }
        guard engines.count == 1, let engine = engines.first,
              let runPackage = engine.value(of: "--run"), runPackage.wholeMatch(of: Adb.appPattern) != nil,
              let conf = engine.value(of: "--config") else { return nil }
        return App(serial: serial, instance: instance, packageName: runPackage,
                   runDirectory: (conf as NSString).deletingLastPathComponent, enginePid: engine.pid)
    }

    static func detect(serial: String, model: String?, app: String?) -> App? {
        guard model == Self.model, let match = serial.wholeMatch(of: /127\.0\.0\.1:(\d{1,5})/) else { return nil }
        let listeners = Shell.text("/usr/sbin/lsof", ["-nP", "-t", "-a", "-iTCP@127.0.0.1:\(match.1)", "-sTCP:LISTEN"])
        let processes = Shell.text("/bin/ps", ["-A", "-o", "pid=,uid=,command="])
        return detect(serial: serial, model: model, listeners: listeners, processes: processes, uid: Int(getuid()), app: app)
    }

    /// The host socket that stands in for `@hopi.<appId>` in the app's engine:
    /// `ds-abs-<engine pid>-<FNV-1a 64 of the name, hex>.sock`, a socket this user owns. Only that
    /// exact name is used, so the key never goes to another socket; nil when it is absent.
    static func socket(_ app: App, appId: String, directory: String = "/tmp") -> String? {
        let path = "\(directory)/ds-abs-\(app.enginePid)-\(fnv1a64("hopi.\(appId)")).sock"
        guard let attributes = try? FileManager.default.attributesOfItem(atPath: path),
              attributes[.type] as? FileAttributeType == .typeSocket,
              (attributes[.ownerAccountID] as? NSNumber)?.intValue == Int(getuid()) else { return nil }
        return path
    }

    /// 64-bit FNV-1a of the UTF-8 bytes, as 16 lowercase hex digits.
    static func fnv1a64(_ text: String) -> String {
        var hash: UInt64 = 0xcbf2_9ce4_8422_2325
        for byte in text.utf8 {
            hash ^= UInt64(byte)
            hash = hash &* 0x0000_0100_0000_01b3
        }
        let hex = String(hash, radix: 16)
        return String(repeating: "0", count: 16 - hex.count) + hex
    }

    /// The proof file the app's bridge wrote, read as the host file it is (APKSim has no run-as).
    static func readProof(_ app: App, appId: String) -> (proof: String, key: String)? {
        let path = "\(app.runDirectory)/data/data/\(app.packageName)/cache/hopi/\(appId).proof"
        guard let attributes = try? FileManager.default.attributesOfItem(atPath: path),
              attributes[.type] as? FileAttributeType == .typeRegular,
              (attributes[.ownerAccountID] as? NSNumber)?.intValue == Int(getuid()),
              let text = try? String(contentsOfFile: path, encoding: .utf8),
              let match = text.trimmingCharacters(in: .whitespacesAndNewlines).wholeMatch(of: /([0-9a-f]{64})\n([0-9a-f]{64})/)
        else { return nil }
        return (String(match.1), String(match.2))
    }
}
