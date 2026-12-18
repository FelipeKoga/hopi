import SwiftUI

@main
struct HopiApp: App {
    @State private var viewer = Viewer()

    init() {
        // Bodies opened in an editor live in this viewer's own folder until it quits; the folders of viewers that crashed go at launch.
        BodyFile.removeStale()
        NotificationCenter.default.addObserver(forName: NSApplication.willTerminateNotification,
                                               object: nil, queue: .main) { _ in
            BodyFile.removeAll()
            Forwards.removeAll()
        }
        // `kill` (SIGTERM) quits like Quit, so the adb forwards this viewer made go with it.
        signal(SIGTERM, SIG_IGN)
        let terminate = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
        terminate.setEventHandler { NSApplication.shared.terminate(nil) }
        terminate.resume()
        Self.terminateSource = terminate
    }

    /// Kept alive for the whole run: a released source stops delivering the signal.
    nonisolated(unsafe) private static var terminateSource: DispatchSourceSignal?

    var body: some Scene {
        WindowGroup("Hopi") {
            ContentView(viewer: viewer)
                .frame(minWidth: 960, minHeight: 560)
        }
        .defaultSize(width: 1280, height: 800)
        .commands {
            CommandGroup(before: .toolbar) {
                ForEach(Array(Viewer.Mode.allCases.enumerated()), id: \.offset) { index, mode in
                    Button(mode.rawValue) { viewer.mode = mode }
                        .keyboardShortcut(KeyEquivalent(Character("\(index + 1)")))
                }
                Divider()
            }
            CommandGroup(after: .textEditing) {
                Button("Find Requests") { viewer.findRequests += 1 }
                    .keyboardShortcut("f")
            }
            CommandGroup(after: .newItem) {
                Button("Find Apps") { Task { await viewer.scan() } }
                    .keyboardShortcut("r", modifiers: [.command, .shift])
                Button("Reconnect") { viewer.reconnect() }
                    .keyboardShortcut("r")
                    .disabled(viewer.session == nil)
                Divider()
                Button("Clear Requests") { Task { await viewer.session?.clear() } }
                    .keyboardShortcut("k")
                    .disabled(viewer.session == nil)
            }
        }
    }
}
