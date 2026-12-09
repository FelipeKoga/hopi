import Foundation

/// A captured body as a file for an external editor: named after the transaction and side, with
/// the extension its content type implies, private to the user, in one folder the viewer removes.
nonisolated enum BodyFile {
    enum Failure: Error, LocalizedError {
        case undecodable
        case io(String)

        var errorDescription: String? {
            switch self {
            case .undecodable: "The body could not be decoded."
            case .io(let message): message
            }
        }
    }

    /// `hopi-bodies` in the user's own temporary directory: one subfolder per viewer process.
    static var root: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("hopi-bodies", isDirectory: true)
    }

    /// This process's own folder, named by its pid, so a second viewer never touches it.
    static var directory: URL {
        root.appendingPathComponent(String(getpid()), isDirectory: true)
    }

    /// Whether there is anything to open: captured, and not empty.
    static func canOpen(_ body: WireBody?) -> Bool {
        guard let body, body.skippedReason == nil else { return false }
        if let text = body.text { return !text.isEmpty }
        if let data = body.data { return !data.isEmpty }
        return false
    }

    /// The bytes as the app sent them: the text as UTF-8, or the base64 data decoded.
    static func contents(_ body: WireBody) -> Data? {
        if let text = body.text { return Data(text.utf8) }
        if let data = body.data { return Data(base64Encoded: data, options: .ignoreUnknownCharacters) }
        return nil
    }

    /// For example `42-response.json`, or `42-response-truncated.json` when the body was cut.
    static func name(id: Int64, side: String, body: WireBody) -> String {
        let ext = fileExtension(contentType: body.contentType, binary: body.text == nil)
        return "\(id)-\(side.lowercased())\(body.truncated ? "-truncated" : "").\(ext)"
    }

    static func fileExtension(contentType: String?, binary: Bool) -> String {
        let type = (contentType ?? "").split(separator: ";").first
            .map { $0.trimmingCharacters(in: .whitespaces).lowercased() } ?? ""
        if binary {
            switch type {
            case "image/png": return "png"
            case "image/jpeg", "image/jpg", "image/pjpeg": return "jpg"
            case "application/pdf": return "pdf"
            case "image/gif": return "gif"
            case "image/webp": return "webp"
            default: return "bin"
            }
        }
        if type == "application/json" || type == "text/json" || type.hasSuffix("+json") { return "json" }
        if type == "application/xml" || type == "text/xml" || type.hasSuffix("+xml") { return "xml" }
        if type == "text/html" || type == "application/xhtml+xml" { return "html" }
        return "txt"
    }

    /// Writes the body (0600) into the folder (0700), replacing an earlier copy of the same body.
    static func write(_ body: WireBody, id: Int64, side: String) throws -> URL {
        guard let bytes = contents(body) else { throw Failure.undecodable }
        let folder = try prepareDirectory()
        let url = folder.appendingPathComponent(name(id: id, side: side, body: body), isDirectory: false)
        // No symlink followed, the file truncated in place and its mode set even if it existed.
        let fd = open(url.path, O_WRONLY | O_CREAT | O_TRUNC | O_NOFOLLOW | O_CLOEXEC, 0o600)
        guard fd >= 0 else { throw Failure.io("Could not write \(url.lastPathComponent): \(String(cString: strerror(errno)))") }
        let handle = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
        do {
            guard fchmod(fd, 0o600) == 0 else { throw Failure.io("Could not protect \(url.lastPathComponent)") }
            try handle.write(contentsOf: bytes)
            try handle.close()
        } catch let failure as Failure {
            throw failure
        } catch {
            throw Failure.io("Could not write \(url.lastPathComponent): \(error.localizedDescription)")
        }
        return url
    }

    /// The folders, created 0700 or checked to be real directories of this user and made 0700.
    private static func prepareDirectory() throws -> URL {
        try preparePrivate(root)
        let url = directory
        try preparePrivate(url)
        return url
    }

    private static func preparePrivate(_ url: URL) throws {
        if mkdir(url.path, 0o700) != 0 && errno != EEXIST {
            throw Failure.io("Could not create \(url.lastPathComponent): \(String(cString: strerror(errno)))")
        }
        var info = stat()
        guard lstat(url.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFDIR, info.st_uid == getuid(),
              chmod(url.path, 0o700) == 0 else {
            throw Failure.io("the temporary folder \(url.lastPathComponent) is not private to this user.")
        }
    }

    /// Removes this process's folder and what is in it: when the viewer quits.
    static func removeAll() {
        try? FileManager.default.removeItem(at: directory)
    }

    /// At launch: removes the folders of viewers that are no longer running (a crash's leftovers),
    /// never one that is.
    static func removeStale() {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []
        for name in names {
            let url = root.appendingPathComponent(name)
            var info = stat()
            guard lstat(url.path, &info) == 0 else { continue }
            // A loose file is a body left by the flat layout; folders follow the pid rule.
            if (info.st_mode & S_IFMT) == S_IFREG || isStale(name) && (info.st_mode & S_IFMT) == S_IFDIR {
                try? FileManager.default.removeItem(at: url)
            }
        }
    }

    /// A folder named by a pid that is gone. Anything else (another name, a live pid, a pid we may
    /// not signal) stays.
    static func isStale(_ name: String, own: Int32 = getpid()) -> Bool {
        guard let pid = Int32(name), pid > 0, pid != own else { return false }
        return kill(pid, 0) != 0 && errno == ESRCH
    }
}
