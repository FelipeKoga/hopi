import SwiftUI

/// Two requests side by side in the inspector (A above B): what differs in method, URL, status,
/// headers and bodies. Both come from `get`; the diff is `Compare`, run off the main thread.
struct CompareView: View {
    let session: Session
    @Bindable var viewer: Viewer
    /// The older request (smaller id) and the newer one.
    let a: Int64
    let b: Int64

    private enum Loaded {
        case ready(Detail, Detail, Computed)
        /// Which side(s) cannot be shown, and why.
        case problem(String)
        /// A side has not finished: not an error, the comparison follows once it does.
        case waiting(String)
    }

    private struct Computed {
        let requestHeaders: [Compare.HeaderRow]
        let responseHeaders: [Compare.HeaderRow]
        let requestBody: Compare.BodyComparison
        let responseBody: Compare.BodyComparison
    }

    @State private var loaded: Loaded?

    /// Both summaries' states, so a pending request is fetched again once it ends.
    private struct Key: Hashable {
        let a: TransactionState?
        let b: TransactionState?
    }

    private var key: Key {
        Key(a: session.transactions.last { $0.id == a }?.state, b: session.transactions.last { $0.id == b }?.state)
    }

    var body: some View {
        Group {
            switch loaded {
            case .none:
                ProgressView().controlSize(.small).frame(maxWidth: .infinity, maxHeight: .infinity)
            case .waiting(let message):
                VStack(spacing: 10) {
                    ProgressView().controlSize(.small)
                    Text("Waiting for Bodies").font(.headline)
                    Text(message).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                .padding(18)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            case .problem(let message):
                ContentUnavailableView("Cannot Compare", systemImage: "exclamationmark.triangle",
                                       description: Text(message))
            case .ready(let da, let db, let computed):
                content(da, db, computed)
            }
        }
        .accessibilityIdentifier("compare-view")
        .task(id: key) { await load() }
    }

    private func load() async {
        async let fa = session.detail(a)
        async let fb = session.detail(b)
        let (ra, rb) = await (fa, fb)
        guard !Task.isCancelled else { return }
        var problems: [String] = []
        var details: [Detail] = []
        for (name, fetched) in [("A (#\(a))", ra), ("B (#\(b))", rb)] {
            switch fetched {
            case .found(let detail): details.append(detail)
            case .gone: problems.append("\(name) is gone from the app.")
            case .failed(let message): problems.append("\(name) could not be loaded: \(message)")
            }
        }
        guard problems.isEmpty, details.count == 2 else {
            // A refetch that failed keeps what is shown.
            if loaded == nil || problems.contains(where: { $0.contains("gone") }) { loaded = .problem(problems.joined(separator: "\n")) }
            return
        }
        let (da, db) = (details[0], details[1])
        if da.state == .pending || db.state == .pending {
            let pending = [da.state == .pending ? "A (#\(a))" : nil, db.state == .pending ? "B (#\(b))" : nil]
                .compactMap { $0 }.joined(separator: " and ")
            loaded = .waiting("\(pending) still pending. The comparison shows when it ends.")
            return
        }
        let work = Task.detached(priority: .userInitiated) {
            Computed(
                requestHeaders: Compare.headers(da.request.headers, db.request.headers),
                responseHeaders: Compare.headers(da.response?.headers ?? [], db.response?.headers ?? []),
                requestBody: Compare.body(da.request.body, db.request.body, noun: "request body"),
                responseBody: Compare.body(da.response?.body, db.response?.body, noun: "response body"))
        }
        let computed = await withTaskCancellationHandler { await work.value } onCancel: { work.cancel() }
        guard !Task.isCancelled else { return }
        loaded = .ready(da, db, computed)
    }

    private func content(_ da: Detail, _ db: Detail, _ computed: Computed) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack {
                    Text("A  #\(da.id)  →  B  #\(db.id)").font(.headline)
                    Spacer()
                    Toggle("Only differences", isOn: $viewer.compareHideSame)
                        .toggleStyle(.checkbox)
                        .accessibilityIdentifier("compare-hide-same")
                }
                fields(da, db)
                headerSection("Request headers", computed.requestHeaders)
                if da.response != nil || db.response != nil {
                    headerSection("Response headers", computed.responseHeaders)
                }
                bodySection("Request body", computed.requestBody)
                if da.response != nil || db.response != nil {
                    bodySection("Response body", computed.responseBody)
                }
            }
            .padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    // MARK: Fields

    private func fields(_ da: Detail, _ db: Detail) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Request").font(.headline)
            VStack(spacing: 0) {
                fieldRow("Method", da.method, db.method)
                Divider()
                fieldRow("URL", da.url, db.url)
                Divider()
                fieldRow("Status", Compare.status(code: da.code, state: da.state),
                         Compare.status(code: db.code, state: db.state))
                if da.error != nil || db.error != nil {
                    Divider()
                    fieldRow("Error", da.error ?? "None", db.error ?? "None")
                }
            }
            .background(.quinary, in: .rect(cornerRadius: 10))
        }
    }

    private func fieldRow(_ title: String, _ va: String, _ vb: String) -> some View {
        let differs = va != vb
        return VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Text(title).font(.caption).foregroundStyle(.secondary)
                if differs { DiffTag(text: "Differs") }
            }
            valueLine("A", va, differs: differs)
            valueLine("B", vb, differs: differs)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(differs ? Color.orange.opacity(0.08) : .clear)
    }

    private func valueLine(_ side: String, _ value: String, differs: Bool) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(side).font(.caption.weight(.semibold)).foregroundStyle(.secondary).frame(width: 12)
                .accessibilityLabel("Request \(side)")
            Text(value).font(.system(.callout, design: .monospaced)).textSelection(.enabled)
        }
    }

    // MARK: Headers

    private func headerSection(_ title: String, _ rows: [Compare.HeaderRow]) -> some View {
        let shown = viewer.compareHideSame ? rows.filter { $0.status != .same } : rows
        return VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.headline)
            if rows.isEmpty {
                Text("None on either side").foregroundStyle(.secondary)
            } else if shown.isEmpty {
                Text("No differences").foregroundStyle(.secondary)
            } else {
                VStack(spacing: 0) {
                    ForEach(Array(shown.enumerated()), id: \.element.id) { index, row in
                        headerRow(row)
                        if index < shown.count - 1 { Divider().padding(.leading, 12) }
                    }
                }
                .background(.quinary, in: .rect(cornerRadius: 10))
            }
        }
    }

    private func headerRow(_ row: Compare.HeaderRow) -> some View {
        let tag: (String, Color)? = switch row.status {
        case .same: nil
        case .onlyA: ("Only in A", .red)
        case .onlyB: ("Only in B", .green)
        case .changed: ("Value differs", .orange)
        }
        return VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 6) {
                Text(row.name).font(.system(.callout, design: .monospaced).weight(.medium))
                if let tag { DiffTag(text: tag.0, color: tag.1) }
                else { Text("Same").font(.caption).foregroundStyle(.tertiary) }
            }
            if let va = row.a { valueLine("A", va.joined(separator: "\n"), differs: row.status != .same) }
            if let vb = row.b { valueLine("B", vb.joined(separator: "\n"), differs: row.status != .same) }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background((tag?.1 ?? .clear).opacity(0.08))
    }

    // MARK: Bodies

    private func bodySection(_ title: String, _ comparison: Compare.BodyComparison) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.headline)
            if !comparison.truncated.isEmpty {
                Label("Body cut by the capture on \(comparison.truncated.joined(separator: " and ")): compared as captured.",
                      systemImage: "scissors")
                    .font(.caption).foregroundStyle(.secondary)
            }
            switch comparison.result {
            case .unavailable(let reason):
                Text(reason.hasPrefix("Only ") ? reason : "Not compared. \(reason)").foregroundStyle(.secondary)
            case .identical:
                Text("Identical").foregroundStyle(.secondary)
            case .tooLarge(let ca, let cb):
                Text("Too large to compare (limit \(Compare.bodyLimit.formatted()) characters per side). A: \(ca.formatted()) characters, B: \(cb.formatted()) characters.")
                    .foregroundStyle(.secondary)
            case .diff(let lines):
                let changed = lines.filter { $0.kind != .same }.count
                Text("\(changed) changed \(changed == 1 ? "line" : "lines")")
                    .font(.caption).foregroundStyle(.secondary)
                ScrollView(.horizontal) {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        ForEach(lines) { line in
                            HStack(alignment: .firstTextBaseline, spacing: 6) {
                                Text(line.kind.marker).foregroundStyle(color(line.kind))
                                Text(line.text.isEmpty ? " " : line.text)
                            }
                            .font(.system(.callout, design: .monospaced))
                            .padding(.horizontal, 8)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(color(line.kind).opacity(line.kind == .same ? 0 : 0.14))
                        }
                    }
                    .textSelection(.enabled)
                    .fixedSize(horizontal: true, vertical: false)
                }
                .frame(maxHeight: 420)
                .padding(.vertical, 6)
                .background(.quinary, in: .rect(cornerRadius: 10))
            }
        }
    }

    private func color(_ kind: Compare.LineKind) -> Color {
        switch kind {
        case .same: .secondary
        case .removed: .red
        case .added: .green
        }
    }
}

/// A small pill that says what differs, in words and not only in color.
private struct DiffTag: View {
    let text: String
    var color: Color = .orange

    var body: some View {
        Text(text)
            .font(.caption2.weight(.semibold))
            .foregroundStyle(color)
            .padding(.horizontal, 6)
            .padding(.vertical, 1)
            .background(color.opacity(0.15), in: .capsule)
            .fixedSize()
    }
}
