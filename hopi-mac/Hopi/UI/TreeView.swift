import SwiftUI

/// The platform accessibility tree of the app's screen in front, as a screen reader gets it:
/// one row per node, indented under its parent. Refresh reads the screen again.
struct TreeView: View {
    let session: TreeSession

    var body: some View {
        Group {
            switch session.status {
            case .unavailable(let message):
                ContentUnavailableView("No Accessibility Tree", systemImage: "accessibility",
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
                if let tree = session.tree {
                    content(tree)
                } else {
                    ProgressView("Reading the screen…")
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .toolbar {
            ToolbarItem {
                Button {
                    session.read()
                } label: {
                    Label("Refresh", systemImage: "arrow.clockwise")
                }
                .disabled(session.status == .reading)
                .help("Read the screen in front again")
            }
        }
    }

    private func content(_ tree: A11yTree) -> some View {
        // Once per tree, not once per row: `parents` walks every node.
        let parents = tree.parents
        return VStack(spacing: 0) {
            header(tree)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
            Divider()
            ScrollViewReader { proxy in
                List(session.rows) { node in
                    TreeRow(node: node, folded: session.collapsed.contains(node.id),
                            hasChildren: parents.contains(node.id)) { session.toggle(node.id) }
                        .id(node.id)
                        .listRowBackground(node.id == session.selected ? Color.accentColor.opacity(0.18) : nil)
                }
                .listStyle(.plain)
                .environment(\.defaultMinListRowHeight, 22)
                .accessibilityIdentifier("a11y-tree")
                .onAppear { scroll(proxy) }
                .onChange(of: session.selected) { _, _ in scroll(proxy) }
            }
        }
    }

    /// Brings the selected node into view, when there is one.
    private func scroll(_ proxy: ScrollViewProxy) {
        guard let selected = session.selected else { return }
        proxy.scrollTo(selected, anchor: .center)
    }

    private func header(_ tree: A11yTree) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(tree.screen).font(.headline).textSelection(.enabled)
                Spacer()
                if session.status == .reading { ProgressView().controlSize(.small) }
                Text("\(tree.nodes) nodes, \(tree.ms) ms").foregroundStyle(.secondary)
                    .accessibilityIdentifier("a11y-tree-count")
            }
            ForEach(tree.warnings, id: \.self) { warning in
                Label(warning, systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.orange)
            }
            if let notice = session.notice {
                Label(notice, systemImage: "questionmark.circle")
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("a11y-tree-notice")
            }
        }
    }
}

private struct TreeRow: View {
    let node: A11yNode
    let folded: Bool
    let hasChildren: Bool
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
            .padding(.leading, CGFloat(min(node.depth, 40)) * 14)
            Text(node.simpleName).fontWeight(.medium)
            if let label = node.label {
                Text(label).lineLimit(1).truncationMode(.tail)
            }
            ForEach(node.flags, id: \.self) { flag in
                Text(flag)
                    .font(.caption)
                    .padding(.horizontal, 5)
                    .background(.quaternary, in: Capsule())
            }
            Spacer(minLength: 8)
            Text(node.boundsText)
                .font(.caption.monospacedDigit())
                .foregroundStyle(.secondary)
        }
        .textSelection(.enabled)
        .help(node.className)
    }
}
