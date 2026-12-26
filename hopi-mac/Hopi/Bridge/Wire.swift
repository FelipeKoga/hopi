import Foundation

// The bridge's wire format (docs/ARCHITECTURE.md, "Wire protocol"): NDJSON, one object per line.
// Unknown fields are ignored, so additive fields on the app's side never break the viewer.

/// The first field of every reply, read before deciding how to decode the rest.
nonisolated struct WireType: Decodable, Sendable {
    let type: String?
}

nonisolated struct Hello: Decodable, Sendable {
    let app: String
    let platform: String
    let count: Int?
    let rules: Bool?
    /// Whether `rules.persist` works here: the app saves its rules across restarts.
    let rulesPersistence: Bool?
    let perf: Bool?
    /// Whether the viewer may start and stop monitors.
    let perfControl: Bool?
    /// Whether `capture.set` is available. Each connection starts with its hold off.
    let fullBodies: Bool?
    /// Whether `a11y.audit` and `a11y.tree` work here (`hopi-a11y`, on Android and iOS).
    let a11y: Bool?
    /// Whether `events.*` work here (`hopi-analytics`).
    let analytics: Bool?
    /// Whether `logs.*` work here (`hopi-logs`).
    let logs: Bool?
    /// Android only: what the app wrote to its private storage.
    let proof: String?
}

/// One node of `a11y.tree`: [parent] is -1 for the root, [bounds] left, top, right, bottom in screen pixels.
nonisolated struct A11yNode: Decodable, Sendable, Identifiable, Hashable {
    let id: Int
    let parent: Int
    let depth: Int
    let className: String
    let bounds: [Int]
    let text: String?
    let description: String?
    let hint: String?
    /// The view's id in the app's code (`package:id/name` on Android, `accessibilityIdentifier` on iOS): what
    /// to search for in the source.
    let resourceId: String?
    let flags: [String]

    enum CodingKeys: String, CodingKey {
        case id, parent, depth, bounds, text, description, hint, flags, resourceId
        case className = "class"
    }

    var simpleName: String { className.split(separator: ".").last.map(String.init) ?? className }

    /// [resourceId] without Android's `package:id/`. An iOS identifier stays whole, slashes included.
    var shortId: String? {
        guard let resourceId, let prefix = resourceId.range(of: ":id/") else { return resourceId }
        return String(resourceId[prefix.upperBound...])
    }

    /// Its text, content description and hint, each when it has one.
    var label: String? {
        let parts = [
            text.map { "\"\($0)\"" },
            description.map { "description \"\($0)\"" },
            hint.map { "hint \"\($0)\"" },
        ].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " ")
    }

    var boundsText: String { "[" + bounds.map(String.init).joined(separator: ",") + "]" }
}

/// The one line `a11y.tree` answers with.
nonisolated struct A11yTree: Decodable, Sendable {
    let screen: String
    let nodes: Int
    let truncated: Bool
    /// Absent when every node was read.
    let unread: Int?
    let ms: Int64
    let tree: [A11yNode]

    /// Why this is not the whole screen; empty when it is.
    var warnings: [String] {
        var warnings: [String] = []
        if truncated { warnings.append("The walk stopped at a limit, so this is not the whole screen.") }
        if let unread, unread > 0 {
            warnings.append("At least \(unread) more not read because the screen changed, so this is not the whole screen.")
        }
        return warnings
    }

    /// The ids that have children.
    var parents: Set<Int> { Set(tree.map(\.parent)) }
}

nonisolated enum TransactionState: String, Decodable, Sendable {
    case pending, complete, failed
}

/// One line of `list` or `tail`: what the request table shows. No headers, no bodies.
nonisolated struct Summary: Decodable, Sendable, Identifiable, Hashable {
    let id: Int64
    let method: String
    let url: String
    let code: Int?
    let ms: Int64?
    let reqBytes: Int64
    let resBytes: Int64
    let state: TransactionState
    let source: String?
    let error: String?
    let rule: Int64?
    let applied: String?
    /// Epoch ms; absent from an app with an older Hopi. A `var` so it may be left out of `init`.
    var startedAt: Int64? = nil
}

nonisolated struct WireBody: Decodable, Sendable, Hashable {
    let encoding: String
    let text: String?
    let data: String?
    let truncated: Bool
    let capturedBytes: Int64
    let totalBytes: Int64?
    let contentType: String?
    let skippedReason: String?
}

nonisolated struct Exchange: Decodable, Sendable, Hashable {
    /// `[name, value]` pairs: order and duplicates survive.
    let headers: [[String]]
    let body: WireBody?
}

/// The reply to `get`: everything about one transaction.
nonisolated struct Detail: Decodable, Sendable, Hashable {
    let id: Int64
    let startedAt: Int64?
    let method: String
    let url: String
    let state: TransactionState
    let code: Int?
    let ms: Int64?
    let `protocol`: String?
    let error: String?
    let request: Exchange
    let response: Exchange?
    let rule: Int64?
    let applied: String?
}

nonisolated struct WireError: Decodable, Sendable, Error {
    let code: String
    let message: String
}

/// The reply to `rules.persist`.
nonisolated struct PersistReply: Decodable, Sendable {
    let enabled: Bool
}

nonisolated struct CaptureReply: Decodable, Sendable {
    let type: String
    let fullBodies: Bool
}

nonisolated struct ClearReply: Decodable, Sendable {
    let type: String
    let through: Int64
}

/// Both `events.clear` and `logs.clear` return a count.
nonisolated struct ClearedCount: Decodable, Sendable {
    let type: String
    let cleared: Int64

    var confirmed: Bool { type == "ok" && cleared >= 0 }
}

// MARK: - Rules

/// One rule as `rules.*` replies carry it. Bodies arrive as their size only, never their bytes.
nonisolated struct Rule: Decodable, Sendable, Identifiable, Hashable {
    struct Match: Decodable, Sendable, Hashable {
        let shorthand: String
    }

    struct Delay: Decodable, Sendable, Hashable {
        let beforeRequestMs: Int64
        let beforeResponseMs: Int64
    }

    struct Size: Decodable, Sendable, Hashable {
        let bytes: Int64
    }

    struct Mock: Decodable, Sendable, Hashable {
        let status: Int
        let body: Size?
    }

    /// One side of an edit: decoded only to know it is there and what it changes.
    struct Side: Decodable, Sendable, Hashable {
        let status: Int?
        let method: String?
        let host: String?
        let path: String?
        let setHeaders: [[String]]?
        let removeHeaders: [String]?
        let body: Size?
    }

    struct Edit: Decodable, Sendable, Hashable {
        let request: Side?
        let response: Side?
    }

    struct Unsupported: Decodable, Sendable, Hashable {
        let source: String
        let reason: String
        let applies: Bool
    }

    let id: Int64
    let label: String?
    let enabled: Bool
    let priority: Int
    let times: Int?
    let hits: Int64
    let exhausted: Bool
    let match: Match
    let delay: Delay?
    let mock: Mock?
    let fail: String?
    let edit: Edit?
    let unsupported: [Unsupported]
    /// Read back from the app's last run, and not changed since.
    let restored: Bool?

    /// `mock 500 (61 B)`, `fail timeout`, `edit response`, `delay 2000 ms before response`.
    var action: String {
        var parts: [String] = []
        if let mock { parts.append("mock \(mock.status)" + (mock.body.map { " (\(Format.bytes($0.bytes)))" } ?? "")) }
        if let fail { parts.append("fail \(fail)") }
        if let edit {
            let sides = [edit.request.map { _ in "request" }, edit.response.map { _ in "response" }].compactMap { $0 }
            parts.append("edit " + sides.joined(separator: "+"))
        }
        if let delay, delay.beforeRequestMs > 0 || delay.beforeResponseMs > 0 {
            let when = [
                delay.beforeRequestMs > 0 ? "\(delay.beforeRequestMs) ms before request" : nil,
                delay.beforeResponseMs > 0 ? "\(delay.beforeResponseMs) ms before response" : nil,
            ].compactMap { $0 }
            parts.append("delay " + when.joined(separator: ", "))
        }
        return parts.joined(separator: ", ")
    }
}

// MARK: - Performance

/// `perf.status`: what the app can monitor and what runs.
nonisolated struct PerfStatus: Decodable, Sendable, Hashable {
    struct Running: Decodable, Sendable, Hashable {
        let since: Int64?
        let expiresAt: Int64?
    }

    let platform: String
    let available: [String]
    let remoteControl: Bool
    let running: [String: Running]
    let notices: [String]?
}

/// `perf.sample`: CPU in percent of one core, memory in bytes.
nonisolated struct PerfSample: Decodable, Sendable, Hashable {
    struct Cpu: Decodable, Sendable, Hashable {
        let process: Double
        let hopi: Double?
        let cores: Int?
    }

    struct Memory: Decodable, Sendable, Hashable {
        let javaHeap: Int64?
        let javaMax: Int64?
        let nativeHeap: Int64?
        let resident: Int64?
        let available: Int64?
    }

    let at: Int64
    let cpu: Cpu?
    let memory: Memory?
}

/// `perf.frames`: one closed second of frames.
nonisolated struct PerfFrames: Decodable, Sendable, Hashable {
    let sec: Int64
    let frames: Int
    let slow: Int
    let janky: Int
    let frozen: Int
    let screen: String?
}

/// `perf.event`: a hang, a janky frame, a stall, a memory signal or an earlier ANR.
nonisolated struct PerfEvent: Decodable, Sendable, Hashable, Identifiable {
    /// Android sends an integer for trim. Also accept levels supplied as text.
    struct MemoryLevel: Decodable, Sendable, Hashable {
        let text: String

        init(from decoder: any Decoder) throws {
            let value = try decoder.singleValueContainer()
            if let number = try? value.decode(Int.self) {
                text = String(number)
            } else {
                text = try value.decode(String.self)
            }
        }
    }

    let kind: String
    let seq: Int64
    let at: Int64
    let state: String?
    let ms: Double?
    let screen: String?
    let stacks: [[String]]?
    let event: String?
    let level: MemoryLevel?
    let detail: String?
    let description: String?
    let trace: String?

    var id: Int64 { seq }
}

// MARK: - Analytics

/// Any JSON value of an event's params or extras.
nonisolated indirect enum JSONValue: Decodable, Sendable, Hashable {
    case null
    case bool(Bool)
    case integer(Int64)
    case number(Double)
    case string(String)
    case array([JSONValue])
    case object([String: JSONValue])

    init(from decoder: any Decoder) throws {
        let value = try decoder.singleValueContainer()
        if value.decodeNil() {
            self = .null
        } else if let bool = try? value.decode(Bool.self) {
            self = .bool(bool)
        } else if let integer = try? value.decode(Int64.self) {
            self = .integer(integer)
        } else if let number = try? value.decode(Double.self) {
            self = .number(number)
        } else if let string = try? value.decode(String.self) {
            self = .string(string)
        } else if let array = try? value.decode([JSONValue].self) {
            self = .array(array)
        } else {
            self = .object(try value.decode([String: JSONValue].self))
        }
    }

    /// The value on one line.
    var text: String {
        switch self {
        case .null: "null"
        case .bool(let value): String(value)
        case .integer(let value): String(value)
        case .number(let value): String(value)
        case .string(let value): value
        case .array(let values): "[" + values.map(\.text).joined(separator: ", ") + "]"
        case .object(let fields): "{" + fields.sorted { $0.key < $1.key }.map { "\($0.key): \($0.value.text)" }.joined(separator: ", ") + "}"
        }
    }
}

/// One `{"type":"event",…}` line of `events.tail`.
nonisolated struct AnalyticsEvent: Decodable, Sendable, Hashable, Identifiable {
    let seq: Int64
    let time: Int64
    let provider: String
    let name: String
    let params: [String: JSONValue]
    let extras: [String: JSONValue]
    /// A bound cut something from the values.
    let partial: Bool?

    var id: Int64 { seq }

    /// One row per leaf value, nested ones under their path (`items[0].sku`), keys sorted.
    static func rows(_ fields: [String: JSONValue]) -> [ValueRow] {
        var rows: [ValueRow] = []
        func add(_ path: String, _ value: JSONValue) {
            switch value {
            case .object(let nested) where !nested.isEmpty:
                for (key, child) in nested.sorted(by: { $0.key < $1.key }) { add("\(path).\(key)", child) }
            case .array(let items) where !items.isEmpty:
                for (index, child) in items.enumerated() { add("\(path)[\(index)]", child) }
            default:
                rows.append(ValueRow(key: path, value: value.text))
            }
        }
        for (key, value) in fields.sorted(by: { $0.key < $1.key }) { add(key, value) }
        return rows
    }

    struct ValueRow: Hashable, Identifiable {
        let key: String
        let value: String
        var id: String { key }
    }

    /// `key=value` of every leaf, params then extras: the table's preview and what the filter reads.
    var summary: String {
        (Self.rows(params) + Self.rows(extras)).map { "\($0.key)=\($0.value)" }.joined(separator: " ")
    }

    func matches(_ query: String) -> Bool {
        query.isEmpty || name.localizedCaseInsensitiveContains(query)
            || provider.localizedCaseInsensitiveContains(query)
            || summary.localizedCaseInsensitiveContains(query)
    }
}

// MARK: - Logs

/// How severe a log line is, least first: the wire's `level`.
nonisolated enum LogLevel: String, CaseIterable, Identifiable, Codable, Sendable, Comparable {
    case verbose, debug, info, warn, error, fatal

    var id: String { rawValue }
    var letter: String { String(rawValue.prefix(1)).uppercased() }
    var title: String { rawValue.capitalized }

    static func < (a: LogLevel, b: LogLevel) -> Bool {
        allCases.firstIndex(of: a)! < allCases.firstIndex(of: b)!
    }
}

/// One `{"type":"log",…}` line of `logs.tail`.
nonisolated struct LogLine: Codable, Sendable, Hashable, Identifiable {
    let seq: Int64
    let time: Int64
    let level: LogLevel
    let tag: String
    let message: String
    let source: String
    var tid: Int64? = nil
    /// The app cut the message to its size cap.
    var truncated: Bool? = nil

    var id: Int64 { seq }
}

/// `{"type":"gap",…}`: lines that left the app's ring before this viewer read them.
nonisolated struct LogGap: Decodable, Sendable {
    let skipped: Int64
}

extension WireError: LocalizedError {
    nonisolated var errorDescription: String? { message }
}
