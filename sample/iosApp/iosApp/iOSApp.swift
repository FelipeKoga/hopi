import Shared
import SwiftUI

@main
struct IOSApp: App {
    init() {
        #if DEBUG && !NO_HOPI
        Hopi.shared.start()
        InspectorSetupKt.installInspector()
        #endif
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-thirdPartySDK") {
            ThirdPartySDK.run()
        }
        // -verifyCapture, -captureBench, -idleCPU: the end-to-end capture check (CaptureVerification).
        CaptureVerification.runFromLaunchArguments()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            #if DEBUG
            // -a11y uikit|swiftui: a screen with one accessibility fault per check (A11yFaults).
            if ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil {
                // The shop's initial request would compete with the capture tests for /items.
                Color.clear
            } else if let screen = A11yFaults.screen {
                A11yFaultsView(screen: screen)
            } else {
                SampleView().ignoresSafeArea()
            }
            #else
            SampleView().ignoresSafeArea()
            #endif
        }
    }
}

/// Hosts the shared Compose UI (`sample/shared`), which handles the safe area itself.
struct SampleView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        #if DEBUG
        return MainViewControllerKt.MainViewController(debug: true)
        #else
        return MainViewControllerKt.MainViewController(debug: false)
        #endif
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
