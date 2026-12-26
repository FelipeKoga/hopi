import Foundation

/// The diff between two transactions, as pure values: no SwiftUI, no actor. A is the older
/// transaction (smaller id), B the newer.
nonisolated enum Compare {
    /// Past this many UTF-16 code units on either side a body is not compared (it would stall the diff).
    static let bodyLimit = 1_000_000

    // MARK: Fields

    /// What the status column says: the code, ERR when it failed, or pending.
    static func status(code: Int?, state: TransactionState) -> String {
        switch state {
        case .pending: "pending"
        case .failed: "ERR"
        case .complete: code.map(String.init) ?? "—"
        }
    }

    // MARK: Headers

    enum HeaderStatus: Sendable, Equatable {
        case same, onlyA, onlyB, changed
    }

    struct HeaderRow: Sendable, Equatable, Identifiable {
        /// The name as first sent (A's spelling when both have it).
        let name: String
        /// Every value of this name, in the order received; nil when that side has none.
        let a: [String]?
        let b: [String]?
        let status: HeaderStatus
        var id: String { name.lowercased() }
    }

    /// Matches by name, ignoring case. A repeated name compares as the list of its values in order.
    /// Rows follow A's order, then the names only B has.
    static func headers(_ a: [[String]], _ b: [[String]]) -> [HeaderRow] {
        func group(_ pairs: [[String]]) -> (order: [String], names: [String: String], values: [String: [String]]) {
            var order: [String] = []
            var names: [String: String] = [:]
            var values: [String: [String]] = [:]
            for pair in pairs {
                guard let name = pair.first else { continue }
                let key = name.lowercased()
                if values[key] == nil {
                    order.append(key)
                    names[key] = name
                }
                values[key, default: []].append(pair.dropFirst().first ?? "")
            }
            return (order, names, values)
        }
        let left = group(a), right = group(b)
        var rows: [HeaderRow] = []
        for key in left.order {
            let va = left.values[key], vb = right.values[key]
            let status: HeaderStatus = vb == nil ? .onlyA : (va == vb ? .same : .changed)
            rows.append(HeaderRow(name: left.names[key] ?? key, a: va, b: vb, status: status))
        }
        for key in right.order where left.values[key] == nil {
            rows.append(HeaderRow(name: right.names[key] ?? key, a: nil, b: right.values[key], status: .onlyB))
        }
        return rows
    }

    // MARK: Bodies

    enum LineKind: Sendable, Equatable {
        case same, removed, added

        var marker: String {
            switch self {
            case .same: " "
            case .removed: "-"
            case .added: "+"
            }
        }
    }

    struct Line: Sendable, Equatable, Identifiable {
        let id: Int
        let kind: LineKind
        let text: String
    }

    /// Line diff of two texts: lines only in `a` are removed, only in `b` added. Empty text has no lines.
    static func lines(_ a: String, _ b: String) -> [Line] {
        func split(_ text: String) -> [String] {
            text.isEmpty ? [] : text.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
        }
        let old = split(a), new = split(b)
        let difference = new.difference(from: old)
        var removed = Set<Int>(), inserted = Set<Int>()
        for change in difference {
            switch change {
            case .remove(let offset, _, _): removed.insert(offset)
            case .insert(let offset, _, _): inserted.insert(offset)
            }
        }
        var result: [Line] = []
        result.reserveCapacity(old.count + new.count)
        var i = 0, j = 0
        while i < old.count || j < new.count {
            if i < old.count, removed.contains(i) {
                result.append(Line(id: result.count, kind: .removed, text: old[i]))
                i += 1
            } else if j < new.count, inserted.contains(j) {
                result.append(Line(id: result.count, kind: .added, text: new[j]))
                j += 1
            } else if i < old.count, j < new.count {
                result.append(Line(id: result.count, kind: .same, text: new[j]))
                i += 1
                j += 1
            } else if i < old.count {
                // Unreachable for a consistent difference; keep the line rather than lose it.
                result.append(Line(id: result.count, kind: .removed, text: old[i]))
                i += 1
            } else {
                result.append(Line(id: result.count, kind: .added, text: new[j]))
                j += 1
            }
        }
        return result
    }

    enum BodyDiff: Sendable, Equatable {
        /// Not comparable as text: why, per side.
        case unavailable(String)
        case identical
        /// Bigger than `bodyLimit` on a side: the sizes only (UTF-16 code units).
        case tooLarge(a: Int, b: Int)
        case diff([Line])
    }

    struct BodyComparison: Sendable, Equatable {
        let result: BodyDiff
        /// The sides whose bodies were cut during capture.
        let truncated: [String]

        var truncationNotice: String? {
            guard !truncated.isEmpty else { return nil }
            let notice = "Body truncated on \(truncated.joined(separator: " and "))."
            switch result {
            case .identical, .diff: return "\(notice) Compared as captured."
            case .unavailable, .tooLarge: return notice
            }
        }
    }

    /// Why a side's body cannot be read as text, or nil when it can.
    private static func reason(_ body: WireBody?) -> String? {
        guard let body else { return "none" }
        if let skipped = body.skippedReason {
            let suffix = ", not captured"
            let reason = skipped.hasSuffix(suffix) ? String(skipped.dropLast(suffix.count)) : skipped
            return "not captured (\(reason))"
        }
        if body.text == nil { return "binary" }
        return nil
    }

    /// Only identical input bytes can bypass formatting. Swift String equality also accepts
    /// canonically equivalent Unicode, which we still compare after formatting.
    private static func sameUTF8(_ a: String, _ b: String) -> Bool {
        var a = a, b = b
        return a.withUTF8 { left in
            b.withUTF8 { right in
                guard left.count == right.count else { return false }
                guard let lhs = left.baseAddress, let rhs = right.baseAddress else { return left.isEmpty }
                return memcmp(lhs, rhs, left.count) == 0
            }
        }
    }

    /// Compares the text that `Format.prettyBody` would display, so the same JSON with another
    /// indentation is equal.
    static func body(_ a: WireBody?, _ b: WireBody?, noun: String = "body") -> BodyComparison {
        let truncated = [(a, "A"), (b, "B")].compactMap { $0.0?.truncated == true ? $0.1 : nil }
        let ra = reason(a), rb = reason(b)
        if a == nil, b == nil {
            return BodyComparison(result: .unavailable("Neither A nor B has a \(noun)."), truncated: truncated)
        }
        if a == nil || b == nil {
            let side = a == nil ? "B" : "A"
            let why = (a == nil ? rb : ra).map { ". It was \($0)" } ?? ""
            return BodyComparison(result: .unavailable("Only \(side) has a \(noun)\(why)."),
                                  truncated: truncated)
        }
        if ra != nil || rb != nil {
            let parts = [ra.map { "A: \($0)" }, rb.map { "B: \($0)" }].compactMap { $0 }
            let message = "Not compared. " + parts.joined(separator: "; ")
            return BodyComparison(result: .unavailable(message), truncated: truncated)
        }
        guard let ta = a?.text, let tb = b?.text else {
            return BodyComparison(result: .unavailable("No text to compare."), truncated: truncated)
        }
        let ca = ta.utf16.count, cb = tb.utf16.count
        if ca > bodyLimit || cb > bodyLimit {
            return BodyComparison(result: .tooLarge(a: ca, b: cb), truncated: truncated)
        }
        if ca == cb, a?.contentType == b?.contentType, sameUTF8(ta, tb) {
            return BodyComparison(result: .identical, truncated: truncated)
        }
        let pa = Format.prettyBody(ta, contentType: a?.contentType)
        let pb = Format.prettyBody(tb, contentType: b?.contentType)
        if pa == pb { return BodyComparison(result: .identical, truncated: truncated) }
        return BodyComparison(result: .diff(lines(pa, pb)), truncated: truncated)
    }
}
