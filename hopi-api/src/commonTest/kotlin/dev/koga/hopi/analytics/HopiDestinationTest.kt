package dev.koga.hopi.analytics

import dev.koga.hopi.api.HopiRuntimes
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HopiDestinationTest {
    @BeforeTest
    fun startWithoutARuntime() = HopiRuntimes.resetForTests()

    @AfterTest
    fun leaveNoRuntime() = HopiRuntimes.resetForTests()

    @Test
    fun invalidFieldsFailAtCreationBeforeTheNamesAreJoined() {
        val invalid = listOf("", " ", "a,b", ",a", "a,", "1a", ".a", "-a", "é", "a b", "a\n", "a*", "a".repeat(65))
        for (field in invalid) {
            assertFailsWith<IllegalArgumentException>("[$field]") { HopiAnalytics.destination(field) }
        }
        assertFailsWith<IllegalArgumentException> { HopiAnalytics.destination("value", "value") }
        assertFailsWith<IllegalArgumentException> { HopiAnalytics.destination(*Array(33) { "k$it" }) }
        assertEquals(0, HopiRuntimes.droppedDestinationCalls)
    }

    @Test
    fun validFieldsKeepTheirSelectionOrderAndCase() {
        val selections = mutableListOf<String>()
        HopiRuntimes.registerAnalytics(FakeRuntime { _, _, fields -> selections += fields })
        val longest = Array(32) { ("k$it" + "_.-".repeat(30)).take(64) }
        HopiAnalytics.destination()("empty", emptyMap())
        HopiAnalytics.destination("_", "Z", "z", "a9.b-c_d")("symbols", emptyMap())
        HopiAnalytics.destination(*longest)("longest", emptyMap())
        assertEquals(listOf("", "_,Z,z,a9.b-c_d", longest.joinToString(",")), selections)
    }

    @Test
    fun theSameDestinationCountsEarlyCallsWithoutReadingThenForwardsAfterStartup() {
        var reads = 0
        val params = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>> get() {
                reads++
                return emptySet()
            }
        }
        val destination: (String, Map<String, Any?>) -> Unit = HopiAnalytics.destination("value", "currency")
        repeat(2) { destination("early", params) }
        assertEquals(0, reads)
        assertEquals(2, HopiRuntimes.droppedDestinationCalls)
        assertEquals(0, HopiRuntimes.droppedAnalyticsCalls)

        val calls = mutableListOf<Triple<String, Map<String, Any?>, String>>()
        HopiRuntimes.registerAnalytics(FakeRuntime { name, map, fields -> calls += Triple(name, map, fields) })
        destination("purchase", params)
        val (name, map, fields) = calls.single()
        assertEquals("purchase", name)
        assertSame(params, map)
        assertEquals("value,currency", fields)
        HopiRuntimes.resetForTests()
        assertEquals(0, HopiRuntimes.droppedDestinationCalls)
    }

    @Test
    fun appTrackBeforeStartupCountsEachCallWithoutReadingTheMap() {
        var reads = 0
        val params = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>> get() {
                reads++
                return emptySet()
            }
        }
        HopiAnalytics.track("purchase")
        HopiAnalytics.track(name = "purchase", params = params)
        assertFalse(HopiAnalytics.isActive)
        assertEquals(0, reads)
        assertEquals(2, HopiRuntimes.droppedAnalyticsCalls)
        assertEquals(0, HopiRuntimes.droppedDestinationCalls)
    }

    @Test
    fun aRuntimeThatOnlyTracksNeverReceivesTheUnfilteredEventAsTrack() {
        var tracked = false
        HopiRuntimes.registerAnalytics(object : HopiAnalyticsRuntime {
            override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) {
                tracked = true
            }
        })
        HopiAnalytics.destination()("purchase", mapOf("email" to "a@b.c"))
        HopiAnalytics.track("purchase", mapOf("email" to "a@b.c"))
        assertFalse(tracked)
        assertEquals(1, HopiRuntimes.droppedDestinationCalls)
        assertEquals(1, HopiRuntimes.droppedAnalyticsCalls)
    }

    @Test
    fun nothingTheRuntimeThrowsReachesTheApp() {
        var called = false
        HopiRuntimes.registerAnalytics(FakeRuntime { _, _, _ ->
            called = true
            throw Error("runtime")
        })
        HopiAnalytics.destination()("purchase", emptyMap())
        assertTrue(called)
    }

    private class FakeRuntime(
        private val onCapture: (String, Map<String, Any?>, String) -> Unit,
    ) : HopiAnalyticsRuntime {
        override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) = Unit

        override fun capture(name: String, params: Map<String, Any?>, fields: String) = onCapture(name, params, fields)
    }
}
