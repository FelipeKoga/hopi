package dev.example.flow

/** The app's dispatcher lives in a library. The two sinks simulate different providers. */
class Checkout {
    private val first = Destination()
    private val second = Destination()
    private var other = 0

    fun exercise(): String {
        track("denied", allowed = false)
        repeat(2) { track("purchase", allowed = true) }
        dispatch("overload")
        check(first.calls == 2 && second.calls == 2 && other == 1)
        return "A=2 B=2 overload=1"
    }

    private fun track(name: String, allowed: Boolean) {
        if (!allowed) return
        dispatch(name, purchase())
    }

    fun purchase(): Map<String, Any> =
        mapOf("value" to 42, "currency" to "BRL", "token" to "synthetic", "internalId" to "private", "email" to "ignored")

    private fun dispatch(name: String, params: Map<String, Any>) {
        first.send(name, params)
        second.send(name, params)
    }

    private fun dispatch(name: String) {
        check(name == "overload")
        other++
    }
}

private class Destination {
    var calls = 0

    fun send(name: String, params: Map<String, Any>) {
        check(name == "purchase" && params["token"] == "synthetic" && params["internalId"] == "private" && params["email"] == "ignored")
        calls++
    }
}
