import Foundation

/// How serious a finding is: an error is a real gap for a screen reader user, a warning is a
/// likely one (a small target, an order that may surprise).
nonisolated enum AuditSeverity: String, CaseIterable, Identifiable, Sendable {
    case error, warning

    var id: String { rawValue }

    var title: String {
        switch self {
        case .error: "Errors"
        case .warning: "Warnings"
        }
    }

    var symbol: String {
        switch self {
        case .error: "xmark.octagon.fill"
        case .warning: "exclamationmark.triangle.fill"
        }
    }
}

/// One finding of `a11y.audit`. Its node is not in the JSON: a finding is matched to a tree node by
/// [className] and [bounds] (see `A11yNode.matches`), because the audit and the tree are two walks.
nonisolated struct A11yFinding: Decodable, Sendable, Hashable {
    let check: String
    let severity: String
    let message: String
    let className: String
    let bounds: [Int]
    let text: String?
    let description: String?
    let hint: String?
    let path: String

    enum CodingKeys: String, CodingKey {
        case check, severity, message, bounds, text, description, hint, path
        case className = "class"
    }

    /// Unknown severities count as warnings: a newer app may add one, and the viewer still shows it.
    var level: AuditSeverity { AuditSeverity(rawValue: severity) ?? .warning }

    /// The check's name for people: `missingLabel` reads as "Missing label".
    var checkTitle: String {
        switch check {
        case "missingLabel": "Missing label"
        case "touchTarget": "Small touch target"
        case "unlabeledInput": "Unlabeled input"
        case "focusOrder": "Focus order"
        default: check
        }
    }

    var simpleName: String { className.split(separator: ".").last.map(String.init) ?? className }

    var boundsText: String { "[" + bounds.map(String.init).joined(separator: ",") + "]" }
}

/// The one line `a11y.audit` answers with: the screen's facts, then its findings.
nonisolated struct A11yAudit: Decodable, Sendable {
    let screen: String
    let nodes: Int
    let truncated: Bool
    /// Absent when every node was read.
    let unread: Int?
    /// `activity-window` (Android: the focused window, no dialogs or popups) or `all-windows` (iOS).
    /// Absent in builds before this field existed.
    let scope: String?
    let screenReader: Bool?
    let ms: Int64
    let findings: [A11yFinding]

    /// Why this is not the whole screen; empty when it is.
    var warnings: [String] {
        var warnings: [String] = []
        if truncated { warnings.append("The walk stopped at a limit, so this is not the whole screen.") }
        if let unread, unread > 0 {
            warnings.append("At least \(unread) more not read because the screen changed, so this is not the whole screen.")
        }
        if scope == "activity-window" {
            warnings.append("Only the focused window was checked: dialogs and popups above it are not.")
        }
        return warnings
    }

    func count(_ level: AuditSeverity) -> Int {
        findings.filter { $0.level == level }.count
    }
}

extension A11yNode {
    /// The tree node a finding points at: the same class at the same bounds. Nil when the screen
    /// changed since the audit, or when no node matches exactly.
    nonisolated func matches(_ finding: A11yFinding) -> Bool {
        className == finding.className && bounds == finding.bounds
    }
}
