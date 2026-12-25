package dev.koga.hopi.analytics

import kotlin.test.Test
import kotlin.test.assertEquals

class NoopTrackTest {
    @Test
    fun bothOverloadsReturnWithoutInspectingParameters() {
        var reads = 0
        val params = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>>
                get() {
                    reads++
                    error("The noop must never inspect the app's parameters")
                }
        }
        HopiAnalytics.track("checkout")
        repeat(100) { HopiAnalytics.track(name = "purchase", params = params) }
        assertEquals(0, reads)
    }
}
