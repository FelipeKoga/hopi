import AppKit
import SwiftUI

/// The accessibility check and the platform tree of the screen in front, in one view. The findings
/// are on the left. The tree is on the right, with a dot on each node that has findings, and the node
/// in focus is described below it. Picking a finding selects its node; picking a node lists its findings.
struct AccessibilityView: View {
    let session: AccessibilitySession

    var body: some View {
        Group {
            switch session.status {
            case .unavailable(let message):
                ContentUnavailableView("No Accessibility Check", systemImage: "accessibility",
                                       description: Text(message))
            case .failed(let message):
                ContentUnavailableView {
                    Label("Could Not Read the Screen", systemImage: "exclamationmark.triangle")
                } description: {
                    Text(message)
                } actions: {
                    Button("Try Again") { session.read() }.buttonStyle(.glassProminent)
                }
            case .reading, .ready:
                if let audit = session.audit, let tree = session.tree {
                    content(audit, tree)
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
                    Label("Read Again", systemImage: "arrow.clockwise")
                }
                .disabled(session.status == .reading)
                .help("Check the screen in front again and read its tree")
            }
        }
    }

    private func content(_ audit: A11yAudit, _ tree: A11yTree) -> some View {
        VStack(spacing: 0) {
            header(audit, tree)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
            Divider()
            HSplitView {
                findings(audit)
                    .frame(minWidth: 300, idealWidth: 360, maxHeight: .infinity, alignment: .top)
                VStack(spacing: 0) {
                    if tree.tree.isEmpty {
                        ContentUnavailableView("No Nodes", systemImage: "list.bullet",
                                               description: Text("Open a screen in the app and choose Read Again."))
                    } else {
                        treeList(tree)
                            .id(session.revision)
                        Divider()
                        detail(audit)
                    }
                }
                .frame(minWidth: 380, maxWidth: .infinity, maxHeight: .infinity)
            }
        }
    }

    private func header(_ audit: A11yAudit, _ tree: A11yTree) -> some View {
        // The audit and the tree each say why the walk may not be the whole screen: each reason once.
        let warnings = audit.warnings + tree.warnings.filter { !audit.warnings.contains($0) }
        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(audit.screen).font(.headline).textSelection(.enabled)
                Spacer()
                if session.status == .reading { ProgressView().controlSize(.small) }
                Text("\(tree.nodes) nodes, \(audit.ms) ms").foregroundStyle(.secondary)
                    .accessibilityIdentifier("a11y-count")
            }
            Text("\(audit.count(.error)) errors, \(audit.count(.warning)) warnings")
                .foregroundStyle(.secondary)
                .accessibilityIdentifier("a11y-counts")
            ForEach(warnings, id: \.self) { warning in
                Label(warning, systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.orange)
            }
        }
    }

    // MARK: Findings

    private func findings(_ audit: A11yAudit) -> some View {
        VStack(spacing: 0) {
            Picker("Severity", selection: Bindable(session).filter) {
                ForEach(AuditFilter.allCases) { filter in
                    Text(filter.rawValue).tag(filter)
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .padding(8)
            .accessibilityIdentifier("a11y-filter")
            let indices = session.visibleIndices
            if indices.isEmpty {
                ContentUnavailableView(
                    audit.findings.isEmpty ? "No Findings" : "Nothing Matches",
                    systemImage: "checkmark.seal",
                    description: Text(audit.findings.isEmpty
                                      ? "No issues were reported for the nodes checked."
                                      : "No finding has this severity. Choose All to see them.")
                )
            } else {
                List(indices, id: \.self) { index in
                    let node = session.node(ofFinding: index)
                    Button {
                        session.select(finding: index)
                    } label: {
                        FindingRow(finding: audit.findings[index])
                    }
                    .buttonStyle(.plain)
                    .help(node == nil ? "Its node is not on the screen now" : "Select this finding's node in the tree")
                    .listRowBackground(node != nil && node == session.selected ? Color.accentColor.opacity(0.18) : nil)
                }
                .listStyle(.plain)
                .accessibilityIdentifier("a11y-list")
                .id(session.revision)
            }
        }
    }

    // MARK: Tree

    private func treeList(_ tree: A11yTree) -> some View {
        // Once per tree, not once per row: `parents` walks every node.
        let parents = tree.parents
        return ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(session.rows) { node in
                        TreeRow(node: node,
                                folded: session.collapsed.contains(node.id),
                                hasChildren: parents.contains(node.id),
                                worst: session.worstOfNode[node.id]) { session.toggle(node.id) }
                            .padding(.horizontal, 10)
                            .frame(minHeight: 24)
                            .background(node.id == session.selected ? Color.accentColor.opacity(0.18) : Color.clear)
                            .contentShape(Rectangle())
                            .onTapGesture { session.select(node: node.id) }
                            .accessibilityAction { session.select(node: node.id) }
                            .id(node.id)
                    }
                }
            }
            .accessibilityIdentifier("a11y-tree")
            .task(id: session.selected) {
                // The list must install newly unfolded rows before scrolling to them.
                await Task.yield()
                guard !Task.isCancelled, let selected = session.selected else { return }
                proxy.scrollTo(selected, anchor: .center)
            }
        }
        .frame(maxHeight: .infinity)
    }

    // MARK: Detail

    /// The node in focus: its id, its text and its findings. Below the tree, so it is in view while the tree is.
    private func detail(_ audit: A11yAudit) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 8) {
                if let notice = session.notice {
                    Label(notice, systemImage: "questionmark.circle")
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("a11y-notice")
                }
                if let node = session.node(session.selected) {
                    nodeDetail(node, audit)
                } else {
                    Text("Pick a finding or a node to see what it is.")
                        .foregroundStyle(.secondary)
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .frame(minHeight: 95, idealHeight: 150, maxHeight: 180)
        .id(session.selected)
    }

    private func nodeDetail(_ node: A11yNode, _ audit: A11yAudit) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(node.simpleName).font(.headline)
                Text(node.boundsText).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                Spacer()
            }
            if let id = node.resourceId {
                HStack {
                    Text(id)
                        .font(.callout.monospaced())
                        .textSelection(.enabled)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    Spacer()
                    Button("Copy ID") { copy(id) }
                        .buttonStyle(.glass)
                        .help("Copy the view's id, to search for it in the app's code")
                }
            } else {
                Text("No view id set on this node: give the view an id to find it in the code.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            if let label = node.label {
                Text(label).textSelection(.enabled)
            }
            if !node.flags.isEmpty {
                Text(node.flags.joined(separator: "  "))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            ForEach(session.findings(for: node.id), id: \.self) { index in
                let finding = audit.findings[index]
                Label {
                    Text("\(finding.checkTitle): \(finding.message)").textSelection(.enabled)
                } icon: {
                    Image(systemName: finding.level.symbol)
                        .foregroundStyle(finding.level == .error ? .red : .orange)
                }
            }
        }
    }

    private func copy(_ text: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
    }
}

private struct FindingRow: View {
    let finding: A11yFinding

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: finding.level.symbol)
                .foregroundStyle(finding.level == .error ? .red : .orange)
                .padding(.top, 2)
                .accessibilityLabel(finding.level == .error ? "Error" : "Warning")
            VStack(alignment: .leading, spacing: 3) {
                Text(finding.checkTitle).fontWeight(.medium)
                Text(finding.message)
                Text("\(finding.simpleName) \(finding.boundsText)")
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
                if let id = finding.resourceId {
                    Text(id)
                        .font(.caption.monospaced())
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
    }
}

private struct TreeRow: View {
    let node: A11yNode
    let folded: Bool
    let hasChildren: Bool
    /// The worst finding on this node, when it has any.
    let worst: AuditSeverity?
    let toggle: () -> Void

    var body: some View {
        HStack(spacing: 6) {
            Group {
                if hasChildren {
                    Button(action: toggle) {
                        Image(systemName: folded ? "chevron.right" : "chevron.down")
                            .frame(width: 12, height: 16)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(folded ? "Expand" : "Collapse")
                } else {
                    Color.clear.frame(width: 12, height: 16)
                }
            }
            .padding(.leading, CGFloat(min(node.depth, 10)) * 10)
            if let worst {
                Image(systemName: worst.symbol)
                    .font(.caption)
                    .foregroundStyle(worst == .error ? .red : .orange)
                    .accessibilityLabel(worst == .error ? "Has an error" : "Has a warning")
            }
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(node.simpleName).fontWeight(.medium).layoutPriority(1)
                    if let label = node.label { Text(label) }
                    if let id = node.shortId {
                        Text(id).font(.caption.monospaced()).foregroundStyle(.secondary)
                    }
                }
                if !node.flags.isEmpty {
                    Text(node.flags.joined(separator: " · "))
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 0)
            Text(node.boundsText)
                .font(.caption.monospacedDigit())
                .foregroundStyle(.secondary)
                .fixedSize()
        }
        .lineLimit(1)
        .padding(.vertical, 2)
        .help(node.className)
    }
}
