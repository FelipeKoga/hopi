package dev.koga.hopi.analytics.internal

import dev.koga.hopi.analytics.HopiAnalyticsRuntime
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_calls
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_foreign_restore
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_foreign_swizzle
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_log
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_log_mutable
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_log_nested
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_log_raising_parameters
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_log_reentrant_parameters
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_log_sdk_raises
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_log_unusual_values
import dev.koga.hopi.analytics.internal.firebase.fixtures.hopi_fx_reset
import dev.koga.hopi.api.HopiRuntimes
import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsLimits
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsStore
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.usleep
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The observer over an Objective-C stand-in for the SDK's FIRAnalytics (hopi_firebase_fixtures.m).
 * It stays installed for the whole process, so every test after the first installs it again.
 */
@OptIn(ExperimentalForeignApi::class)
class FirebaseAnalyticsObserverTest {
    private val events = ArrayList<AnalyticsEvent>()

    @BeforeTest
    fun install() {
        HopiRuntimes.resetForTests()
        HopiRuntimes.registerAnalytics(object : HopiAnalyticsRuntime {
            override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) {
                events.add(AnalyticsCopy.event(provider, name, params, extras, 0))
            }
        })
        assertTrue(installFirebaseAnalyticsObserver())
        hopi_fx_reset()
    }

    @AfterTest
    fun reset() {
        HopiRuntimes.resetForTests()
    }

    @Test
    fun oneCallIsOneEventAndOneSdkCallHoweverManyTimesItIsInstalled() {
        assertTrue(installFirebaseAnalyticsObserver())
        hopi_fx_log("purchase", mapOf("plan" to "pro", "count" to 2, "price" to 12.5))
        val event = events.single()
        assertEquals("firebase", event.provider)
        assertEquals("purchase", event.name)
        assertEquals(mapOf<String, Any?>("plan" to "pro", "count" to 2L, "price" to 12.5), event.params)
        assertFalse(event.partial)
        assertEquals(1, hopi_fx_calls())
    }

    @Test
    fun noParametersIsAnEventWithoutParameters() {
        hopi_fx_log("app_open", null)
        assertEquals("app_open", events.single().name)
        assertTrue(events.single().params.isEmpty())
        assertEquals(1, hopi_fx_calls())
    }

    @Test
    fun anAbsentOrIncompatibleClassIsRefused() {
        val refused = listOf(
            "HopiFxAbsent", "HopiFxNoMethod", "HopiFxInstanceMethod", "HopiFxOtherSignature", "HopiFxInheritedMethod", "HopiFxSecondClass",
        )
        for (name in refused) assertFalse(observeLogEvent(name), name)
        hopi_fx_log("still_observed", null)
        assertEquals(1, events.size)
        assertEquals(1, hopi_fx_calls())
    }

    @Test
    fun theSdkGetsTheCallersArgumentsAndHopiTheValuesAtTheCall() {
        assertTrue(hopi_fx_log_mutable())
        assertEquals("mutable", events.single().name)
        assertEquals(mapOf<String, Any?>("value" to "before"), events.single().params)
        assertEquals(1, hopi_fx_calls())
    }

    @Test
    fun anSdkExceptionReachesTheCallerAndTheNextCallIsObserved() {
        assertTrue(hopi_fx_log_sdk_raises())
        assertEquals(1, hopi_fx_calls())
        hopi_fx_log("next", null)
        assertEquals(listOf("raises", "next"), events.map { it.name })
    }

    @Test
    fun aCallTheSdkMakesInsideACallIsItsOwnEvent() {
        hopi_fx_log_nested()
        assertEquals(listOf("outer", "inner"), events.map { it.name })
        assertEquals(2, hopi_fx_calls())
    }

    @Test
    fun aCallMadeWhileHopiReadsTheParametersReachesTheSdkOnly() {
        hopi_fx_log_reentrant_parameters()
        assertEquals(listOf("reentrant"), events.map { it.name })
        assertEquals(mapOf<String, Any?>("key" to "value"), events.single().params)
        assertEquals(2, hopi_fx_calls())
    }

    @Test
    fun parametersThatRaiseLoseHopisCopyOnly() {
        hopi_fx_log_raising_parameters()
        assertTrue(events.isEmpty())
        assertEquals(1, hopi_fx_calls())
        hopi_fx_log("next", null)
        assertEquals("next", events.single().name)
    }

    @Test
    fun itemsAreCopiedAndOtherValuesShowTheirClass() {
        hopi_fx_log_unusual_values()
        assertEquals(
            mapOf<String, Any?>(
                "date" to "<NSDate>",
                "set" to "<NSSet>",
                "opaque" to "<HopiFxOpaque>",
                "items" to listOf(mapOf("item_id" to "sku", "quantity" to 2L, "none" to null, "gift" to true)),
                "7" to 1.5,
            ),
            events.single().params,
        )
    }

    /** The library cuts one past each limit, so AnalyticsCopy still marks the event partial. */
    @Test
    fun whatIsOverALimitIsCutAndMarksTheEventPartial() {
        val atDepth = nested(AnalyticsLimits.MAX_DEPTH - 1)
        hopi_fx_log("within", (0 until AnalyticsLimits.MAX_ENTRIES).associate { "k$it" to it })
        hopi_fx_log("within", mapOf("text" to "x".repeat(AnalyticsLimits.MAX_STRING_CHARS)))
        hopi_fx_log("within", atDepth)
        assertEquals(listOf(false, false, false), events.map { it.partial })
        assertEquals(AnalyticsLimits.MAX_ENTRIES, events[0].params.size)
        assertEquals<Map<*, *>>(atDepth, events[2].params)
        events.clear()

        hopi_fx_log("over", (0..AnalyticsLimits.MAX_ENTRIES).associate { "k$it" to it })
        hopi_fx_log("over", mapOf("text" to "x".repeat(AnalyticsLimits.MAX_STRING_CHARS * 2)))
        hopi_fx_log("over", nested(AnalyticsLimits.MAX_DEPTH))
        hopi_fx_log("over", (0 until 3).associate { "list$it" to List(200) { n -> n } })
        assertEquals(listOf(true, true, true, true), events.map { it.partial })
        assertEquals(AnalyticsLimits.MAX_ENTRIES, events[0].params.size)
        assertEquals(AnalyticsLimits.MAX_STRING_CHARS, (events[1].params["text"] as String).length)
        assertEquals(AnalyticsLimits.MAX_NESTED_VALUES, events[3].params.size + events[3].params.values.sumOf { (it as List<*>).size })
    }

    @Test
    fun anotherLibrarysSwizzleOverHopisKeepsOneEventPerCall() {
        hopi_fx_foreign_swizzle()
        val installed = installFirebaseAnalyticsObserver()
        hopi_fx_log("purchase", null)
        val foreignCalls = hopi_fx_foreign_restore()
        assertTrue(installed)
        assertEquals(1, foreignCalls)
        assertEquals(1, events.size)
        assertEquals(1, hopi_fx_calls())
    }

    @Test
    fun theRuntimeStoresTheEventWithItsCredentialsRedacted() {
        val pipeline = AnalyticsPipeline(AnalyticsStore(), summaryLog = false)
        pipeline.start()
        HopiRuntimes.resetForTests()
        assertTrue(HopiRuntimes.registerAnalytics(AnalyticsRuntime(pipeline)))
        hopi_fx_log("login", mapOf("method" to "email", "nested" to mapOf("access_token" to "a"), "password" to "b"))
        var waits = 0
        while (pipeline.store.get(1) == null && waits++ < 500) usleep(10_000u)
        val event = pipeline.store.since(0, 10, "firebase", "login").single()
        assertEquals(
            mapOf<String, Any?>(
                "method" to "email",
                "nested" to mapOf("access_token" to AnalyticsLimits.REDACTED),
                "password" to AnalyticsLimits.REDACTED,
            ),
            event.params,
        )
    }

    /** Parameters holding [levels] maps, one inside the other. */
    private fun nested(levels: Int): Map<Any?, Any?> {
        var value: Any = "leaf"
        repeat(levels) { value = mapOf("d" to value) }
        return mapOf("root" to value)
    }
}
