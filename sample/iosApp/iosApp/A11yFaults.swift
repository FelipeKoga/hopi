#if DEBUG
import SwiftUI
import UIKit

/// `-a11y uikit|swiftui` replaces the sample's screen with one for `hopi a11y`
/// (docs/design/accessibility-audit.md, "iOS"): each holds one fault per check next to controls that
/// must not be flagged. The UIKit screen also hides an unlabeled button two ways (a hidden view and
/// `accessibilityElementsHidden`), which VoiceOver never reaches and the audit must not report.
enum A11yFaults {
    static var screen: String? {
        let arguments = ProcessInfo.processInfo.arguments
        guard let index = arguments.firstIndex(of: "-a11y"), index + 1 < arguments.count else { return nil }
        return arguments[index + 1]
    }
}

struct A11yFaultsView: View {
    let screen: String

    var body: some View {
        if screen == "swiftui" {
            SwiftUIFaults()
        } else {
            UIKitFaults().ignoresSafeArea()
        }
    }
}

/// A square drawn in code: an image with no name, so UIKit and SwiftUI derive no label from it.
private func plainImage() -> UIImage {
    UIGraphicsImageRenderer(size: CGSize(width: 24, height: 24)).image { context in
        UIColor.darkGray.setFill()
        context.fill(CGRect(x: 4, y: 4, width: 16, height: 16))
    }
}

private struct UIKitFaults: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController { UIKitFaultsController() }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

private final class UIKitFaultsController: UIViewController {
    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .white
        let stack = UIStackView()
        stack.axis = .vertical
        stack.alignment = .leading
        stack.spacing = 12
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 16),
            stack.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 16),
            stack.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -16),
        ])

        // Fault: an image button with no label.
        let unlabeled = UIButton(type: .custom)
        unlabeled.setImage(plainImage(), for: .normal)
        unlabeled.accessibilityIdentifier = "send-button"
        add(unlabeled, to: stack, width: 56, height: 56)
        // Not a fault: the same with a label.
        let labeled = UIButton(type: .custom)
        labeled.setImage(plainImage(), for: .normal)
        labeled.accessibilityLabel = "Delete"
        add(labeled, to: stack, width: 56, height: 56)
        // Fault: a 24 pt target.
        let small = UIButton(type: .system)
        small.setTitle("?", for: .normal)
        add(small, to: stack, width: 24, height: 24)
        // Not a fault: 44 pt.
        let enough = UIButton(type: .system)
        enough.setTitle("OK", for: .normal)
        add(enough, to: stack, width: 44, height: 44)
        // Fault: an input with no label.
        let bare = UITextField()
        bare.borderStyle = .roundedRect
        add(bare, to: stack, width: 240, height: 44)
        // Not a fault: an input with a placeholder.
        let search = UITextField()
        search.borderStyle = .roundedRect
        search.placeholder = "Search"
        add(search, to: stack, width: 240, height: 44)
        // Fault: focus order. VoiceOver is told to read the right button before the left one.
        let row = UIView()
        let left = UIButton(type: .system)
        left.setTitle("Left", for: .normal)
        let right = UIButton(type: .system)
        right.setTitle("Right", for: .normal)
        left.frame = CGRect(x: 0, y: 0, width: 100, height: 44)
        right.frame = CGRect(x: 120, y: 0, width: 100, height: 44)
        row.addSubview(left)
        row.addSubview(right)
        row.accessibilityElements = [right, left]
        add(row, to: stack, width: 220, height: 44)
        // Not faults: an unlabeled, small button inside a hidden view, and one inside a view whose
        // elements are hidden from accessibility. VoiceOver reaches neither.
        let hidden = UIView()
        hidden.isHidden = true
        let hiddenButton = UIButton(type: .custom)
        hiddenButton.setImage(plainImage(), for: .normal)
        hiddenButton.frame = CGRect(x: 0, y: 0, width: 20, height: 20)
        hidden.addSubview(hiddenButton)
        add(hidden, to: stack, width: 44, height: 44)
        let muted = UIView()
        muted.accessibilityElementsHidden = true
        let mutedButton = UIButton(type: .custom)
        mutedButton.setImage(plainImage(), for: .normal)
        mutedButton.frame = CGRect(x: 0, y: 0, width: 20, height: 20)
        muted.addSubview(mutedButton)
        add(muted, to: stack, width: 44, height: 44)
    }

    private func add(_ view: UIView, to stack: UIStackView, width: CGFloat, height: CGFloat) {
        view.translatesAutoresizingMaskIntoConstraints = false
        stack.addArrangedSubview(view)
        NSLayoutConstraint.activate([
            view.widthAnchor.constraint(equalToConstant: width),
            view.heightAnchor.constraint(equalToConstant: height),
        ])
    }
}

/// The same faults in SwiftUI, which may publish its accessibility nodes in full only while an
/// assistive technology runs (the design doc, "iOS"). SwiftUI's controls are smaller than they
/// look, so this screen gives more touch-target warnings than the UIKit one, all of them real.
private struct SwiftUIFaults: View {
    @State private var bare = ""
    @State private var search = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            // Fault: an image button with no label.
            Button(action: {}) { Image(uiImage: plainImage()) }.frame(width: 56, height: 56)
                .accessibilityIdentifier("send-button")
            // Labeled, so no missing label; still a 24 pt target: SwiftUI taps the label, not the frame.
            Button(action: {}) { Image(uiImage: plainImage()) }.frame(width: 56, height: 56)
                .accessibilityLabel("Delete")
            // Fault: a 24 pt target.
            Button("?") {}.frame(width: 24, height: 24)
            // Fault: an input with no label.
            TextField("", text: $bare).textFieldStyle(.roundedBorder).frame(width: 240)
            // Labeled by its placeholder; still a 34 pt tall target (a rounded-border field's height).
            TextField("Search", text: $search).textFieldStyle(.roundedBorder).frame(width: 240)
            // Fault: focus order. The right button is read first.
            HStack(spacing: 20) {
                Button("Left") {}.accessibilitySortPriority(0)
                Button("Right") {}.accessibilitySortPriority(1)
            }
            .accessibilityElement(children: .contain)
            Spacer()
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.white)
    }
}
#endif
