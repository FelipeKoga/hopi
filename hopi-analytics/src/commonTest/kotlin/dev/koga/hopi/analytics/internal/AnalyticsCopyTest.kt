package dev.koga.hopi.analytics.internal

import dev.koga.hopi.core.analytics.AnalyticsLimits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AnalyticsCopyTest {
    @Test
    fun copiesScalarsAndWidensNumbers() {
        val event = AnalyticsCopy.event(
            "amplitude", "purchase",
            mapOf("int" to 3, "short" to 4.toShort(), "float" to 1.5f, "long" to 9L, "bool" to true, "none" to null, "text" to "t"),
            emptyMap(), 10,
        )
        assertEquals("amplitude", event.provider)
        assertEquals("purchase", event.name)
        assertEquals(3L, event.params["int"])
        assertEquals(4L, event.params["short"])
        assertEquals(1.5, event.params["float"])
        assertEquals(9L, event.params["long"])
        assertEquals(true, event.params["bool"])
        assertEquals(null, event.params["none"])
        assertEquals("t", event.params["text"])
        assertFalse(event.partial)
    }

    @Test
    fun copiesNestedMapsAndLists() {
        val event = AnalyticsCopy.event("p", "n", mapOf("a" to mapOf("b" to listOf(1, "x"))), emptyMap(), 1)
        val a = event.params["a"] as Map<*, *>
        assertEquals(listOf<Any?>(1L, "x"), a["b"])
    }

    @Test
    fun cutsMoreThanTheEntryCapAndMarksPartial() {
        val params = (0 until AnalyticsLimits.MAX_ENTRIES + 44).associate { "k$it" to it }
        val event = AnalyticsCopy.event("p", "n", params, emptyMap(), 1)
        assertEquals(AnalyticsLimits.MAX_ENTRIES, event.params.size)
        assertTrue(event.partial)
    }

    @Test
    fun cutsStringsAtTheCharacterCap() {
        val event = AnalyticsCopy.event("p", "n", mapOf("long" to "x".repeat(5000)), emptyMap(), 1)
        assertEquals(AnalyticsLimits.MAX_STRING_CHARS, (event.params["long"] as String).length)
        assertTrue(event.partial)
    }

    @Test
    fun cutsNestingDeeperThanTheLimit() {
        var nested: Any? = "leaf"
        repeat(AnalyticsLimits.MAX_DEPTH + 2) { nested = mapOf("d" to nested) }
        val event = AnalyticsCopy.event("p", "n", mapOf("root" to nested), emptyMap(), 1)
        assertTrue(event.partial)
    }

    @Test
    fun showsAnUnsupportedValueByItsTypeName() {
        val event = AnalyticsCopy.event("p", "n", mapOf("u" to StringBuilder("x")), emptyMap(), 1)
        assertEquals("<StringBuilder>", event.params["u"])
    }

    @Test
    fun copyDoesNotKeepTheCallersMap() {
        val source = HashMap<String, Any?>()
        source["a"] = "1"
        val event = AnalyticsCopy.event("p", "n", source, emptyMap(), 1)
        source["a"] = "changed"
        source["b"] = "new"
        assertEquals("1", event.params["a"])
        assertFalse(event.params.containsKey("b"))
    }
}
