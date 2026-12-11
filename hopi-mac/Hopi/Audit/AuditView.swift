import SwiftUI

/// The findings of `a11y.audit` for the screen in front: a severity filter, one row per finding,
/// and Show in Tree, which opens the tree view on the node the finding points at.
struct AuditView: View {
    let session: AuditSession
    let showInTree: (A11yFinding) -> Void

    var body: some View {
        Group {
            switch session.status {
            case .unavailable(let message):
                ContentUnavailableView("No Accessibility Audit", systemImage: "checklist",
                                       description: Text(message))
            case .failed(let message):
                ContentUnavailableView {
                    Label("Could Not Check the Screen", systemImage: "exclamationmark.triangle")
                } description: {
                    Text(message)
                } actions: {
                    Button("Try Again") { session.read() }.buttonStyle(.glassProminent)
                }
            case .reading, .ready:
                if let audit = session.audit {
                    content(audit)
                } else {
                    ProgressView("Checking the screen…")
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .toolbar {
            ToolbarItem {
                Button {
                    session.read()
                } label: {
                    Label("Check Again", systemImage: "arrow.clockwise")
                }
                .disabled(session.status == .reading)
                .help("Check the screen in front again")
            }
        }
    }

    private func content(_ audit: A11yAudit) -> some View {
        VStack(spacing: 0) {
            header(audit)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
            Divider()
            if session.visible.isEmpty {
                ContentUnavailableView(
                    audit.findings.isEmpty ? "No Findings" : "Nothing Matches",
                    systemImage: "checkmark.seal",
                    description: Text(audit.findings.isEmpty
                                      ? "Every checked node has a label, a big enough target and a sensible order."
                                      : "No finding has this severity. Choose All to see them.")
                )
            } else {
                List(Array(session.visible.enumerated()), id: \.offset) { _, finding in
                    FindingRow(finding: finding) { showInTree(finding) }
                }
                .listStyle(.plain)
                .accessibilityIdentifier("audit-list")
            }
        }
    }

    private func header(_ audit: A11yAudit) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(audit.screen).font(.headline).textSelection(.enabled)
                Spacer()
                if session.status == .reading { ProgressView().controlSize(.small) }
                Text("\(audit.nodes) nodes, \(audit.ms) ms").foregroundStyle(.secondary)
            }
            HStack {
                Picker("Severity", selection: Bindable(session).filter) {
                    ForEach(AuditFilter.allCases) { filter in
                        Text(filter.rawValue).tag(filter)
                    }
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .frame(maxWidth: 260)
                .accessibilityIdentifier("audit-filter")
                Spacer()
                Text("\(audit.count(.error)) errors, \(audit.count(.warning)) warnings")
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("audit-counts")
            }
            ForEach(audit.warnings, id: \.self) { warning in
                Label(warning, systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.orange)
            }
        }
    }
}

private struct FindingRow: View {
    let finding: A11yFinding
    let showInTree: () -> Void

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: finding.level.symbol)
                .foregroundStyle(finding.level == .error ? .red : .orange)
                .padding(.top, 2)
                .accessibilityLabel(finding.level == .error ? "Error" : "Warning")
            VStack(alignment: .leading, spacing: 3) {
                Text(finding.checkTitle).fontWeight(.medium)
                Text(finding.message).textSelection(.enabled)
                Text("\(finding.simpleName) \(finding.boundsText)  \(finding.path)")
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                    .textSelection(.enabled)
            }
            Spacer(minLength: 8)
            Button("Show in Tree", action: showInTree)
                .buttonStyle(.glass)
                .help("Open the tree view on this node")
        }
        .padding(.vertical, 4)
    }
}
