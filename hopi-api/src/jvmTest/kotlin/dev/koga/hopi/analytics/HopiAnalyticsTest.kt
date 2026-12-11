package dev.koga.hopi.analytics

import dev.koga.hopi.api.HopiRuntimes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HopiAnalyticsTest {
    @AfterTest
    fun reset() {
        HopiRuntimes.resetForTests()
    }

    @Test
    fun withoutARuntimeTrackDoesNothingAndIsNotActive() {
        assertFalse(HopiAnalytics.isActive)
        HopiAnalytics.track("amplitude", "purchase", mapOf("plan" to "pro"))
    }

    /** Off costs a slot read and a count: no copy, so a map that throws on any read goes through. */
    @Test
    fun withoutARuntimeTrackNeverReadsItsMapsAndOnlyCountsTheCall() {
        val unreadable = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>> get() = error("read while analytics is off")
        }
        repeat(3) { HopiAnalytics.track("amplitude", "purchase", unreadable, unreadable) }
        assertEquals(3, HopiRuntimes.droppedAnalyticsCalls)
    }

    @Test
    fun withARuntimeTrackForwardsEveryArgument() {
        val calls = ArrayList<List<Any?>>()
        assertTrue(HopiRuntimes.registerAnalytics(object : HopiAnalyticsRuntime {
            override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) {
                calls.add(listOf(provider, name, params, extras))
            }
        }))
        assertTrue(HopiAnalytics.isActive)
        HopiAnalytics.track("mixpanel", "signup", mapOf("plan" to "pro"), mapOf("session_id" to "s"))
        assertEquals(listOf<Any?>("mixpanel", "signup", mapOf("plan" to "pro"), mapOf("session_id" to "s")), calls.single())
    }

    @Test
    fun aSecondRegistrationIsRefused() {
        val runtime = object : HopiAnalyticsRuntime {
            override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) = Unit
        }
        assertTrue(HopiRuntimes.registerAnalytics(runtime))
        assertFalse(HopiRuntimes.registerAnalytics(runtime))
    }
}
