package dev.koga.hopi.analytics.internal

import platform.Foundation.NSNull
import platform.Foundation.NSNumber
import kotlin.test.Test
import kotlin.test.assertEquals

class SwiftValuesTest {
    @Test
    fun foundationNumbersAndNullShowAsPlainValues() {
        val params = mapOf<String, Any?>(
            "yes" to NSNumber(bool = true),
            "no" to NSNumber(bool = false),
            "one" to NSNumber(int = 1),
            "big" to NSNumber(longLong = 1_700_000_000_000),
            "price" to NSNumber(double = 12.5),
            "ratio" to NSNumber(float = 0.1f),
            "none" to NSNull(),
            "list" to listOf(NSNumber(int = 2)),
        )
        val copy = AnalyticsCopy.event("p", "n", params, emptyMap(), 0).params
        assertEquals(
            mapOf<String, Any?>(
                "yes" to true, "no" to false, "one" to 1L, "big" to 1_700_000_000_000L,
                "price" to 12.5, "ratio" to 0.1, "none" to null, "list" to listOf(2L),
            ),
            copy,
        )
    }
}
