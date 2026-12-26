import Darwin
import Foundation

/// A session written as HAR 1.2 or NDJSON (one `get` line per request, as `hopi get --json`
/// prints it). Each request is fetched in full with `get`, one at a time.
enum Export {
    enum Format: String, CaseIterable, Identifiable {
        case har = "HAR", ndjson = "NDJSON"
        var id: String { rawValue }
        var fileExtension: String { self == .har ? "har" : "ndjson" }
    }

    struct Result {
        let written: Int
        let gone: Int
    }

    private nonisolated enum Failure: LocalizedError {
        case unavailable(Int64)
        case destination

        var errorDescription: String? {
            switch self {
            case .unavailable(let id): "Could not read request \(id) from the app. The export was not saved."
            case .destination: "Choose a new file or a writable regular file for the export."
            }
        }
    }

    // Exports require an explicit transaction type, even for a line the inspector could display.
    private nonisolated enum Reply: Decodable, Sendable {
        case detail(Detail)
        case gone
        case invalid

        init(from decoder: any Decoder) throws {
            switch try WireType(from: decoder).type {
            case "error":
                self = try WireError(from: decoder).code == "NOT_FOUND" ? .gone : .invalid
            case "transaction":
                self = (try? Detail(from: decoder)).map(Self.detail) ?? .invalid
            default:
                self = .invalid
            }
        }

        @concurrent static func decode(_ raw: Data) async throws -> Self {
            try JSONDecoder().decode(Self.self, from: raw)
        }
    }

    /// Writes [ids] to [url]; [progress] gets the count done so far.
    static func write(_ format: Format, ids: [Int64], session: Session, to url: URL,
                      progress: (Int) -> Void) async throws -> Result {
        try await write(format, ids: ids, to: url, fetch: session.rawDetail, progress: progress)
    }

    static func write(_ format: Format, ids: [Int64], to url: URL, fetch: @MainActor (Int64) async -> Data?,
                      progress: (Int) -> Void) async throws -> Result {
        var gone = 0
        var entries: [[String: Any]] = []
        var lines = Data()
        for (index, id) in ids.enumerated() {
            try Task.checkCancellation()
            progress(index)
            guard let raw = await fetch(id) else { throw Failure.unavailable(id) }
            let reply = try await Reply.decode(raw)
            if case .gone = reply {
                gone += 1
                continue
            }
            guard case .detail(let detail) = reply, detail.id == id else { throw Failure.unavailable(id) }
            switch format {
            case .ndjson:
                lines.append(raw)
                lines.append(0x0A)
            case .har:
                entries.append(entry(detail))
            }
        }
        progress(ids.count)
        let data: Data
        switch format {
        case .ndjson:
            data = lines
        case .har:
            let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "dev"
            let har: [String: Any] = ["log": [
                "version": "1.2",
                "creator": ["name": "Hopi", "version": version],
                "pages": [],
                "entries": entries,
            ]]
            data = try JSONSerialization.data(withJSONObject: har, options: [.prettyPrinted, .withoutEscapingSlashes])
        }
        try Task.checkCancellation()
        try save(data, to: url)
        return Result(written: ids.count - gone, gone: gone)
    }

    /// Requests and Timeline share the same save-panel contract. Never open the destination
    /// for writing or copy permissions from an older export.
    nonisolated static func save(_ data: Data, to url: URL) throws {
        guard url.isFileURL else { throw Failure.destination }
        let path = url.path
        var info = stat()
        if lstat(path, &info) == 0 {
            guard info.st_mode & S_IFMT == S_IFREG, access(path, W_OK) == 0 else { throw Failure.destination }
        } else if errno != ENOENT {
            throw fileError
        }

        let temporary = url.deletingLastPathComponent().appendingPathComponent(".hopi-\(UUID()).tmp").path
        let fd = open(temporary, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0o600)
        guard fd >= 0 else { throw fileError }
        let handle = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
        do {
            // macOS can inherit access rules from the parent directory in addition to POSIX mode.
            guard let acl = acl_init(0) else { throw fileError }
            defer { acl_free(UnsafeMutableRawPointer(acl)) }
            guard acl_set_fd(fd, acl) == 0, fchmod(fd, 0o600) == 0, fstat(fd, &info) == 0 else { throw fileError }
            guard info.st_mode & 0o777 == 0o600 else { throw POSIXError(.EACCES) }
            try handle.write(contentsOf: data)
            try handle.close()
            try Task.checkCancellation()
            guard rename(temporary, path) == 0 else { throw fileError }
        } catch {
            unlink(temporary)
            throw error
        }
    }

    private nonisolated static var fileError: NSError {
        NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
    }

    nonisolated static func entry(_ detail: Detail) -> [String: Any] {
        let started = detail.startedAt.map { Date(timeIntervalSince1970: Double($0) / 1000) } ?? Date()
        let ms = Double(detail.ms ?? 0)
        let httpVersion = detail.protocol ?? "HTTP/1.1"
        var request: [String: Any] = [
            "method": detail.method,
            "url": detail.url,
            "httpVersion": httpVersion,
            "cookies": [],
            "headers": headers(detail.request.headers),
            "queryString": query(detail.url),
            "headersSize": -1,
            "bodySize": detail.request.body.map { Int($0.totalBytes ?? $0.capturedBytes) } ?? 0,
        ]
        if let body = detail.request.body {
            if let reason = body.skippedReason {
                request["comment"] = "not captured: \(reason)"
            } else if let text = body.text ?? body.data {
                var post = ["mimeType": body.contentType ?? "", "text": text]
                if body.truncated { post["comment"] = "cut at \(body.capturedBytes) bytes by Hopi" }
                request["postData"] = post
            }
        }
        var response: [String: Any] = [
            "status": detail.code ?? 0,
            "statusText": detail.code.map { HTTPURLResponse.localizedString(forStatusCode: $0).capitalized } ?? "",
            "httpVersion": httpVersion,
            "cookies": [],
            "headers": headers(detail.response?.headers ?? []),
            "redirectURL": detail.response?.headers.first { $0.first?.lowercased() == "location" }?.last ?? "",
            "headersSize": -1,
            "bodySize": detail.response?.body.map { Int($0.totalBytes ?? $0.capturedBytes) } ?? -1,
        ]
        var content: [String: Any] = [
            "size": detail.response?.body.map { Int($0.totalBytes ?? $0.capturedBytes) } ?? 0,
            "mimeType": detail.response?.body?.contentType ?? "",
        ]
        if let body = detail.response?.body {
            if let text = body.text {
                content["text"] = text
            } else if let data = body.data {
                content["text"] = data
                content["encoding"] = "base64"
            }
            var notes: [String] = []
            if body.truncated { notes.append("cut at \(body.capturedBytes) bytes by Hopi") }
            if let reason = body.skippedReason { notes.append("not captured: \(reason)") }
            if !notes.isEmpty { content["comment"] = notes.joined(separator: "; ") }
        }
        response["content"] = content
        var entry: [String: Any] = [
            "_hopiId": detail.id,
            "startedDateTime": ISO8601DateFormatter.har.string(from: started),
            "time": ms,
            "request": request,
            "response": response,
            "cache": [:],
            "timings": ["send": 0, "wait": ms, "receive": 0],
        ]
        if let rule = detail.rule { entry["_rule"] = rule }
        if let applied = detail.applied { entry["_ruleApplied"] = applied }
        if let error = detail.error { entry["comment"] = error }
        return entry
    }

    nonisolated private static func headers(_ pairs: [[String]]) -> [[String: String]] {
        pairs.compactMap { pair in
            guard pair.count == 2 else { return nil }
            return ["name": pair[0], "value": pair[1]]
        }
    }

    nonisolated private static func query(_ url: String) -> [[String: String]] {
        (URLComponents(string: url)?.queryItems ?? []).map { ["name": $0.name, "value": $0.value ?? ""] }
    }
}

extension ISO8601DateFormatter {
    nonisolated(unsafe) static let har: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()
}
