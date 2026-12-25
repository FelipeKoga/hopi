package dev.koga.hopi.analytics

import dev.koga.hopi.api.HopiRuntimes
import java.lang.reflect.Modifier
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HopiDispatchTest {
    private val unreadable = object : AbstractMap<String, Any?>() {
        override val entries: Set<Map.Entry<String, Any?>> get() = error("the map was read")
    }

    @BeforeTest
    fun startWithoutARuntime() = HopiRuntimes.resetForTests()

    @AfterTest
    fun leaveNoRuntime() = HopiRuntimes.resetForTests()

    /** What the rewritten bytecode names: the object's INSTANCE and an instance method of this descriptor. */
    @Test
    fun theEntryPointHasTheNameAndSignatureTheInstrumentationCalls() {
        val type = Class.forName("dev.koga.hopi.analytics.HopiDispatch")
        val capture = type.getMethod("capture", String::class.java, Map::class.java, String::class.java)
        assertEquals(Void.TYPE, capture.returnType)
        assertFalse(Modifier.isStatic(capture.modifiers))
        val instance = type.getField("INSTANCE")
        assertTrue(Modifier.isStatic(instance.modifiers) && Modifier.isPublic(instance.modifiers))
        assertEquals(type, instance.type)
    }

    @Test
    fun withoutARuntimeNothingIsReadAndTheCallIsCountedApartFromTrack() {
        repeat(2) { HopiDispatch.capture("purchase", unreadable, "value") }
        assertEquals(2, HopiRuntimes.droppedDispatchCalls)
        assertEquals(0, HopiRuntimes.droppedAnalyticsCalls)
        HopiRuntimes.resetForTests()
        assertEquals(0, HopiRuntimes.droppedDispatchCalls)
    }

    @Test
    fun aRuntimeThatOnlyTracksIsNotGivenTheCall() {
        HopiRuntimes.registerAnalytics(object : HopiAnalyticsRuntime {
            override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) = error("tracked")
        })
        HopiDispatch.capture("purchase", unreadable, "value")
        assertEquals(1, HopiRuntimes.droppedDispatchCalls)
    }

    @Test
    fun theRuntimeGetsTheArgumentsAsGiven() {
        val runtime = FakeDispatchRuntime { }
        HopiRuntimes.registerAnalytics(runtime)
        HopiDispatch.capture("purchase", unreadable, "value,currency")
        HopiDispatch.capture(null, null, "")
        val (first, second) = runtime.calls
        assertEquals("purchase", first.first)
        assertSame(unreadable, first.second)
        assertEquals("value,currency", first.third)
        assertEquals(Triple(null, null, ""), second)
        assertEquals(0, HopiRuntimes.droppedDispatchCalls)
    }

    @Test
    fun nothingTheRuntimeThrowsReachesTheApp() {
        HopiRuntimes.registerAnalytics(FakeDispatchRuntime { throw StackOverflowError("runtime") })
        HopiDispatch.capture("purchase", null, "")
    }

    private class FakeDispatchRuntime(private val onCapture: () -> Unit) : HopiAnalyticsRuntime, HopiDispatchRuntime {
        val calls = ArrayList<Triple<String?, Map<*, *>?, String>>()

        override fun track(provider: String, name: String, params: Map<String, Any?>, extras: Map<String, Any?>) = Unit

        override fun capture(name: String?, params: Map<*, *>?, fields: String) {
            calls += Triple(name, params, fields)
            onCapture()
        }
    }
}
