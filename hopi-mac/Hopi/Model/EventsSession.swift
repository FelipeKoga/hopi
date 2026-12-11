import Foundation
import Observation

/// The app's analytics events over an `events.tail` connection of its own: the held ones, then live
/// ones (docs/design/analytics-debugger.md, "Viewer").
@Observable
final class EventsSession {
    enum Status: Equatable {
        case connecting
        case live
        case unavailable(String)
        case closed(String?)
    }

    let target: Target
    private(set) var status: Status = .connecting
    /// Oldest first, as the app sends them.
    private(set) var events: [AnalyticsEvent] = []

    @ObservationIgnored private var connection: LineConnection?
    @ObservationIgnored private var lastSeq: Int64 = 0
    /// What the app's ring holds.
    private static let window = 1000

    init(target: Target) {
        self.target = target
    }

    /// Opens the tail, or opens it again after the last event seen.
    func start() {
        connection?.close()
        status = .connecting
        let connection = LineConnection(endpoint: target.endpoint)
        self.connection = connection
        var greeted = false
        connection.start { [weak self, weak connection] event in
            guard let self, let connection, self.connection === connection else { return }
            switch event {
            case .line(let data):
                if !greeted {
                    greeted = true
                    // The events carry values: asked for only once the hello proves this is the app's bridge.
                    guard let hello = try? JSONDecoder().decode(Hello.self, from: data),
                          self.target.endpoint.accepts(hello) else {
                        self.status = .unavailable("This is not \(self.target.app)'s bridge: its hello lacks the app's proof.")
                        connection.close()
                        return
                    }
                    if hello.analytics != true {
                        self.status = .unavailable("This build of \(self.target.app) records no analytics events (add hopi-analytics and turn it on).")
                        connection.close()
                        return
                    }
                    self.status = .live
                    connection.send(["cmd": "events.tail", "since": self.lastSeq])
                    return
                }
                self.line(data)
            case .closed(let reason):
                if case .unavailable = self.status { return }
                self.status = .closed(reason)
            }
        }
        connection.send(["cmd": "hello"])
    }

    func stop() {
        connection?.close()
        connection = nil
    }

    /// Drops the list: the app's own events are cleared by `Session.clearEvents`.
    func removeAll(through seq: Int64) {
        events.removeAll { $0.seq <= seq }
    }

    private func line(_ data: Data) {
        let decoder = JSONDecoder()
        guard let type = (try? decoder.decode(WireType.self, from: data))?.type else { return }
        switch type {
        case "event":
            guard let event = try? decoder.decode(AnalyticsEvent.self, from: data), event.seq > lastSeq else { return }
            lastSeq = event.seq
            events.append(event)
            if events.count > Self.window { events.removeFirst(events.count - Self.window) }
        case "error":
            let error = try? decoder.decode(WireError.self, from: data)
            // SLOW_CLIENT is not a refusal: the stream fell behind, and Reconnect resumes it.
            status = error?.code == "SLOW_CLIENT"
                ? .closed(error?.message)
                : .unavailable(error?.message ?? "The app refused events.tail.")
            connection?.close()
        default:
            break
        }
    }
}
