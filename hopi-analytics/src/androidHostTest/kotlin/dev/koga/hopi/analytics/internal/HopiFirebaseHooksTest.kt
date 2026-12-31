package dev.koga.hopi.analytics.internal

import android.os.Bundle
import dev.koga.hopi.analytics.HopiAnalytics
import dev.koga.hopi.analytics.HopiAnalyticsRuntime
import dev.koga.hopi.api.HopiRuntimes
import dev.koga.hopi.core.analytics.AnalyticsEvent
import dev.koga.hopi.core.analytics.AnalyticsHook
import dev.koga.hopi.core.analytics.AnalyticsLimits
import dev.koga.hopi.core.analytics.AnalyticsPipeline
import dev.koga.hopi.core.analytics.AnalyticsStore
import dev.koga.hopi.core.start.HopiToolContext
import dev.koga.hopi.core.start.StartConfig
import java.lang.reflect.Modifier
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HopiFirebaseHooksTest {
    private val store = AnalyticsStore()
    private val pipeline = AnalyticsPipeline(store, summaryLog = false)

    @BeforeTest
    fun startWithoutARuntime() = reset()

    @AfterTest
    fun leaveNoRuntime() = reset()

    private fun reset() {
        HopiRuntimes.resetForTests()
        AnalyticsHook.resetForTests()
    }

    /** The hook as the rewritten bytecode names it: HookDescriptors.FIREBASE_HOOKS and LOG_EVENT_DESCRIPTOR. */
    @Test
    fun theHookHasTheNameAndDescriptorTheRewriterCalls() {
        val hook = Class.forName("dev.koga.hopi.analytics.internal.HopiFirebaseHooks")
            .getMethod("logEvent", String::class.java, Bundle::class.java)
        assertEquals(Void.TYPE, hook.returnType)
        assertTrue(Modifier.isStatic(hook.modifiers) && Modifier.isPublic(hook.modifiers))
    }

    @Test
    fun anEventIsStoredOnceWithItsScalarsAsFirebaseGetsThem() {
        val params = Bundle().put("currency", "EUR").put("value", 12.5).put("quantity", 3).put("id", 9L).put("ratio", 0.1f).put("none", null)
        val before = params.contents()
        val event = record { logEvent("purchase", params) }
        assertEquals("firebase", event.provider)
        assertEquals("purchase", event.name)
        assertEquals(mapOf("currency" to "EUR", "value" to 12.5, "quantity" to 3L, "id" to 9L, "ratio" to 0.1, "none" to null), event.params)
        assertTrue(event.extras.isEmpty())
        assertFalse(event.partial)
        assertEquals(1, store.size)
        // Read through a copy: the app's Bundle is neither changed nor unparcelled.
        assertEquals(before, params.contents())
        assertEquals(0, params.reads)
    }

    @Test
    fun itemsAreShownFromAnArrayAnArrayListAndANestedBundle() {
        val sku = Bundle().put("item_id", "sku-1").put("price", 2.0)
        val list = arrayListOf(sku, Bundle().put("item_id", "sku-2"))
        val params = Bundle()
            .put("items", arrayOf(sku))
            .put("list", list)
            .put("outer", Bundle().put("inner", Bundle().put("deep", 1L)))
        val event = record { logEvent("view_cart", params) }
        val first = mapOf("item_id" to "sku-1", "price" to 2.0)
        assertEquals(listOf<Any?>(first), event.params["items"])
        assertEquals(listOf<Any?>(first, mapOf("item_id" to "sku-2")), event.params["list"])
        assertEquals(mapOf("inner" to mapOf("deep" to 1L)), event.params["outer"])
        assertSame(list, params.contents()["list"])
        assertEquals(2, list.size)
        assertEquals(0, sku.reads)
    }

    @Test
    fun firebaseTextValuesAreCopiedAndBounded() {
        val title = StringBuilder("Checkout")
        val long = StringBuilder("a".repeat(AnalyticsLimits.MAX_STRING_CHARS + 2))
        val params = Bundle().put("title", title).put("grade", 'A').put("long", long)
        val event = record { logEvent("text", params) }
        assertEquals("Checkout", event.params["title"])
        assertEquals("A", event.params["grade"])
        assertEquals(AnalyticsLimits.MAX_STRING_CHARS, (event.params["long"] as String).length)
        assertTrue(event.partial)
    }

    @Test
    fun manualEventsKeepBundlesOpaqueEvenWhenFirebaseIsEnabled() {
        val bundle = Bundle().put("detail", "private")
        val event = record { HopiAnalytics.track("firebase", "manual", mapOf("nested" to bundle)) }
        assertEquals("<Bundle>", event.params["nested"])
        assertEquals(0, bundle.reads)
    }

    @Test
    fun credentialsAreRedactedAtEveryDepth() {
        val nested = Bundle().put("access_token", "nested-secret").put("plan", "pro")
        val params = Bundle().put("password", "root-secret").put("items", arrayListOf(nested)).put("api_key", Bundle().put("a", "b"))
        val event = record { logEvent("login", params) }
        assertEquals("<redacted>", event.params["password"])
        assertEquals("<redacted>", event.params["api_key"])
        assertEquals(listOf<Any?>(mapOf("access_token" to "<redacted>", "plan" to "pro")), event.params["items"])
        assertEquals("root-secret", params.contents()["password"])
    }

    @Test
    fun firebaseMasksConfiguredHeadersAndTextBeforeStorage() {
        AnalyticsEntry().start(HopiToolContext(StartConfig(redactedHeaders = listOf("Client-Ref"), summaryLog = false), null))
        val captured = assertNotNull(AnalyticsHook.pipeline).store
        val params = Bundle()
            .put("X_Api_Key", "one").put("x_auth_token", "two").put("clientRef", "three")
            .put("page_location", "https://user:private@example.test?code=four&page=2")
            .put("metadata", Bundle().put("details", """{"token":"five","currency":"BRL"}"""))
        val event = record(captured) { logEvent("page_view", params) }
        for (key in listOf("X_Api_Key", "x_auth_token", "clientRef")) assertEquals("<redacted>", event.params[key])
        assertEquals("https://<redacted>@example.test?code=<redacted>&page=2", event.params["page_location"])
        assertEquals(mapOf("details" to """{"token":"<redacted>","currency":"BRL"}"""), event.params["metadata"])
        assertEquals("three", params.contents()["clientRef"])
    }

    @Test
    fun aNullNameOrBundleIsStillAnEvent() {
        val noParams = record { logEvent("screen_view", null) }
        assertTrue(noParams.params.isEmpty())
        assertEquals("<null>", record { logEvent(null, Bundle().put(null, "v")) }.name)
        assertEquals("v", assertNotNull(store.get(2)).params["null"])
    }

    @Test
    fun aValueThatCannotBeReadLosesOnlyItself() {
        val event = record { logEvent("open", Bundle().putFailing("bad").put("good", 1L).put("nested", Bundle().makeUnreadable())) }
        assertEquals(mapOf("bad" to "<unreadable>", "good" to 1L, "nested" to "<unreadable>"), event.params)
    }

    @Test
    fun aBundleThatCannotBeReadKeepsTheEventAndSaysSo() {
        val event = record { logEvent("open", Bundle().makeUnreadable()) }
        assertTrue(event.params.isEmpty())
        assertEquals(mapOf<String, Any?>("params" to "<unreadable>"), event.extras)
    }

    @Test
    fun oversizedParamsAreCutAndMarkedPartial() {
        val wide = Bundle().apply { repeat(AnalyticsLimits.MAX_ENTRIES + 1) { put("k$it", it) } }
        val wideEvent = record { logEvent("wide", wide) }
        assertEquals(AnalyticsLimits.MAX_ENTRIES, wideEvent.params.size)
        assertTrue(wideEvent.partial)

        // Exactly at the limit nothing is cut.
        val full = Bundle().apply { repeat(AnalyticsLimits.MAX_ENTRIES) { put("k$it", it) } }
        assertFalse(record { logEvent("full", full) }.partial)

        val long = record { logEvent("long", Bundle().put("text", "x".repeat(AnalyticsLimits.MAX_STRING_CHARS + 1))) }
        assertEquals(AnalyticsLimits.MAX_STRING_CHARS, (long.params["text"] as String).length)
        assertTrue(long.partial)
    }

    @Test
    fun aBundleInsideItselfEndsAtTheDepthLimit() {
        val cycle = Bundle().put("name", "n")
        cycle.put("self", cycle)
        val event = record { logEvent("cycle", cycle) }
        assertTrue(event.partial)
        assertEquals("n", event.params["name"])
    }

    @Test
    fun withoutARuntimeNothingIsReadAndTheEventIsCountedAsLost() {
        val params = Bundle().put("a", 1L)
        logEvent("early", params)
        assertEquals(0, params.reads)
        assertEquals(1, HopiRuntimes.droppedAnalyticsCalls)
    }

    @Test
    fun nothingARuntimeThrowsReachesTheApp() {
        var calls = 0
        HopiRuntimes.registerAnalytics(object : HopiAnalyticsRuntime {
            override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) {
                calls++
                throw StackOverflowError("runtime")
            }
        })
        logEvent("purchase", Bundle().put("a", 1L))
        assertEquals(1, calls, "the hook reached the throwing runtime")
    }

    /** Runs [call] with the real runtime and returns the one event it stored, redacted by Hopi's thread. */
    private fun record(store: AnalyticsStore = this.store, call: () -> Unit): AnalyticsEvent {
        if (HopiRuntimes.analytics == null) {
            pipeline.start()
            HopiRuntimes.registerAnalytics(AnalyticsRuntime(pipeline))
        }
        val seq = store.size + 1L
        call()
        val deadline = System.currentTimeMillis() + 5_000
        while (store.get(seq) == null && System.currentTimeMillis() < deadline) Thread.sleep(5)
        return assertNotNull(store.get(seq), "the event was stored")
    }
}
