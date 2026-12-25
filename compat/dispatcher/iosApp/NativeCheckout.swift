import Foundation
import class CheckoutKit.Checkout

final class NativeCheckout {
    private let a = Destination()
    private let b = Destination()
    private var other = 0

    func exercise() -> String {
        track("denied", allowed: false)
        track("purchase", allowed: true)
        let json = #"{"value":42,"currency":"BRL","token":"synthetic","internalId":"private","email":"ignored"}"#
        let data = try! JSONSerialization.jsonObject(with: Data(json.utf8)) as! [String: Any]
        dispatch("purchase", data: data)
        dispatch("overload")
        precondition(a.calls == 2 && b.calls == 2 && other == 1)
        return "A=2 B=2 overload=1"
    }

    private func track(_ name: String, allowed: Bool) {
        guard allowed else { return }
        dispatch(name, data: Checkout().purchase())
    }

    private func dispatch(_ name: String, data params: [String: Any]) {
        a.send(name, params)
        b.send(name, params)
    }

    private func dispatch(_ name: String) {
        precondition(name == "overload")
        other += 1
    }
}

private final class Destination {
    private(set) var calls = 0

    func send(_ name: String, _ params: [String: Any]) {
        precondition(name == "purchase" && params["token"] as? String == "synthetic")
        precondition(params["internalId"] as? String == "private" && params["email"] as? String == "ignored")
        calls += 1
    }
}
