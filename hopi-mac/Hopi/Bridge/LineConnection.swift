import Foundation
import Network

/// The byte stream below both usbmuxd and the bridge.
protocol LineTransport: AnyObject {
    var stateUpdateHandler: (@Sendable (NWConnection.State) -> Void)? { get set }
    func start(queue: DispatchQueue)
    func write(_ data: Data)
    func receive(minimumIncompleteLength: Int, maximumLength: Int,
                 completion: @escaping @Sendable (Data?, NWConnection.ContentContext?, Bool, NWError?) -> Void)
    func cancel()
}

extension NWConnection: LineTransport {
    func write(_ data: Data) {
        send(content: data, completion: .contentProcessed { _ in })
    }
}

/// One connection to an app's bridge: the token as the first line, then NDJSON both ways.
///
/// Lines are split on raw bytes, never with a line reader: a `get` reply is a single line that can
/// hold a 16 MB body. Callbacks run on the main queue, so the viewer's state needs no locks.
final class LineConnection {
    enum Event {
        case line(Data)
        case closed(String?)
    }

    private let connection: any LineTransport
    private var buffer = Data()
    private var onEvent: ((Event) -> Void)?
    /// Commands stay here until the token has been submitted to the bridge.
    private var pending: [Data]? = []
    private var finished = false
    /// Set by [close]: lines still buffered are dropped, though `closed` comes when the cancel does.
    private var closing = false
    private var answered = false

    /// How long the bridge has to send its first line (the hello reply) before the connection fails.
    static let answerTimeout: TimeInterval = 10

    init(endpoint: BridgeEndpoint, connect: (NWEndpoint) -> any LineTransport = { NWConnection(to: $0, using: .tcp) }) {
        if let path = endpoint.unixSocket {
            // An app on APKSim: the host socket that stands in for its abstract socket.
            connection = connect(.unix(path: path))
            usbmuxConnect = nil
        } else if let device = endpoint.usbDevice {
            // An iPhone on USB: usbmuxd's socket, turned into a stream to the bridge's port.
            connection = connect(.unix(path: Usbmux.socketPath))
            usbmuxConnect = Usbmux.connect(device: device, port: endpoint.port)
        } else {
            connection = connect(.hostPort(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: endpoint.port) ?? 0))
            usbmuxConnect = nil
        }
        self.token = endpoint.token
    }

    private let token: String
    private let usbmuxConnect: Data?

    /// Opens the connection and sends the token. [onEvent] receives every line, then one `closed`.
    func start(_ onEvent: @escaping (Event) -> Void) {
        self.onEvent = onEvent
        connection.stateUpdateHandler = { [weak self] state in
            MainActor.assumeIsolated {
                switch state {
                case .failed(let error): self?.finish("\(error)")
                // Network retries a refused loopback connect in .waiting forever: nobody listens.
                case .waiting(let error): self?.finish("\(error)")
                case .cancelled: self?.finish(nil)
                default: break
                }
            }
        }
        connection.start(queue: .main)
        DispatchQueue.main.asyncAfter(deadline: .now() + Self.answerTimeout) { [weak self] in
            MainActor.assumeIsolated {
                guard let self, !self.answered else { return }
                self.finish("The app did not answer within \(Int(Self.answerTimeout)) s.")
            }
        }
        guard let usbmuxConnect else {
            startBridge()
            return
        }
        connection.write(usbmuxConnect)
        receiveExactly(16) { [weak self] header in
            guard let self, !self.closing else { return }
            guard let header, let length = Usbmux.bodyLength(header), length > 0 else {
                self.finish("usbmuxd did not answer")
                return
            }
            self.receiveExactly(length) { [weak self] body in
                guard let self, !self.closing else { return }
                guard let body, Usbmux.result(body) == 0 else {
                    self.finish("the iPhone refused the connection: is the app running?")
                    return
                }
                self.startBridge()
            }
        }
    }

    private func startBridge() {
        connection.write(Data((token + "\n").utf8))
        pending?.forEach(connection.write)
        pending = nil
        receive()
    }

    /// Exactly [count] bytes, before the stream becomes the bridge's; nil when it ends first.
    private func receiveExactly(_ count: Int, _ done: @escaping @MainActor @Sendable (Data?) -> Void) {
        connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, _ in
            MainActor.assumeIsolated { done(data?.count == count ? data : nil) }
        }
    }

    /// Sends one command as a JSON line.
    func send(_ command: [String: Any]) {
        guard !closing, var data = try? JSONSerialization.data(withJSONObject: command) else { return }
        data.append(0x0A)
        if pending != nil { pending?.append(data) } else { connection.write(data) }
    }

    func close() {
        guard !closing else { return }
        closing = true
        pending = nil
        connection.cancel()
    }

    private func receive() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [weak self] data, _, done, error in
            MainActor.assumeIsolated {
                guard let self else { return }
                if let data { self.consume(data) }
                if let error {
                    self.finish("\(error)")
                } else if done {
                    self.finish(nil)
                } else if !self.closing {
                    self.receive()
                }
            }
        }
    }

    private func consume(_ data: Data) {
        // Only the new bytes are searched: a 16 MB line arrives in 1 MB pieces, and searching the
        // whole buffer again for each would read it 16 times on the main thread.
        let searchFrom = buffer.count
        buffer.append(data)
        var start = buffer.startIndex
        var from = buffer.index(buffer.startIndex, offsetBy: searchFrom)
        while let newline = buffer[from...].firstIndex(of: 0x0A) {
            // A line's handler may close the connection: the rest of the chunk is not delivered.
            if closing || finished { return }
            let line = buffer[start..<newline]
            answered = true
            if !line.isEmpty { onEvent?(.line(Data(line))) }
            start = buffer.index(after: newline)
            from = start
        }
        if start != buffer.startIndex { buffer.removeSubrange(buffer.startIndex..<start) }
    }

    private func finish(_ reason: String?) {
        guard !finished else { return }
        finished = true
        close()
        onEvent?(.closed(reason))
        onEvent = nil
    }
}
