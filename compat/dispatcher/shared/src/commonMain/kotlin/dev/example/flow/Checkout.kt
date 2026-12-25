package dev.example.flow

import dev.koga.hopi.analytics.HopiAnalytics

/** The same service and analytics calls run in every build. */
class Checkout {
    private val first = Destination()
    private val second = Destination()

    fun exercise(): String {
        track("denied", allowed = false)
        track("purchase", allowed = true)
        track("revoked", allowed = false)
        track("purchase", allowed = true)
        check(first.calls == 2 && second.calls == 2)
        return "A=2 B=2"
    }

    private fun track(name: String, allowed: Boolean) {
        if (!allowed) return
        val params = mapOf(
            "value" to 42, "currency" to "BRL", "token" to "synthetic", "internalId" to "private",
            "X-Api-Key" to "sample-key", "clientRef" to "sample-ref", "email" to "ignored",
        )
        first.send(name, params)
        HopiAnalytics.track(name, params)
        second.send(name, params)
    }
}

private class Destination {
    var calls = 0

    fun send(name: String, params: Map<String, Any?>) {
        check(name == "purchase" && params["token"] == "synthetic" && params["internalId"] == "private" && params["email"] == "ignored")
        check(params["X-Api-Key"] == "sample-key" && params["clientRef"] == "sample-ref")
        calls++
    }
}
