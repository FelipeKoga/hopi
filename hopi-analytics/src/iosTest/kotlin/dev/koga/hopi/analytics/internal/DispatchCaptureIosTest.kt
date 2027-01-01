package dev.koga.hopi.analytics.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.TestTimeSource
import platform.Foundation.NSCopyingProtocol
import platform.Foundation.NSDate
import platform.Foundation.NSMutableDictionary
import platform.Foundation.NSNull
import platform.Foundation.NSNumber
import platform.Foundation.setObject

class DispatchCaptureIosTest {
    /** The values a Swift caller's dictionary arrives with. */
    @Test
    fun foundationScalarsAreKeptAndOtherObjectsAreNot() {
        val params = mapOf<Any?, Any?>(
            "yes" to NSNumber(bool = true),
            "one" to NSNumber(int = 1),
            "price" to NSNumber(double = 12.5),
            "ratio" to NSNumber(float = 0.1f),
            "none" to NSNull(),
            "text" to "EUR",
            "token" to "s3cr3t",
            "date" to NSDate(),
        )
        val event = assertNotNull(DispatchProjection(emptyList(), TestTimeSource()).event("purchase", params, "yes,one,price,ratio,none,text,token", 1))
        assertEquals(
            mapOf<String, Any?>(
                "yes" to true, "one" to 1L, "price" to 12.5, "ratio" to 0.1, "none" to null, "text" to "EUR", "token" to "<redacted>",
            ),
            event.params,
        )
        assertFalse(event.partial)
        val withDate = assertNotNull(DispatchProjection(emptyList(), TestTimeSource()).event("purchase", params, "one,date", 1))
        assertEquals(mapOf<String, Any?>("one" to 1L), withDate.params)
        assertTrue(withDate.partial)
        val app = assertNotNull(DispatchProjection(emptyList(), TestTimeSource()).event("purchase", params, fields = null, timeMs = 1))
        assertEquals(event.params, app.params)
        assertTrue(app.partial)
    }

    /** The view of a Foundation dictionary reads every value when its entries are walked; Hopi must not. */
    @Test
    fun aFoundationDictionarysValueIsFetchedOnlyWhenAsked() {
        val dictionary = NSMutableDictionary()
        dictionary.setObject("before", forKey = "value".asKey())
        @Suppress("UNCHECKED_CAST") // Kotlin/Native views the object as a map.
        val entry = dispatchEntries(dictionary as Map<Any?, *>).next()
        dictionary.setObject("after", forKey = "value".asKey())
        assertEquals("value", entry.key)
        assertEquals("after", entry.value)
    }

    @Test
    fun aFoundationDictionaryIsProjected() {
        val dictionary = NSMutableDictionary()
        dictionary.setObject(NSNumber(double = 12.5), forKey = "value".asKey())
        dictionary.setObject("s3cr3t", forKey = "user.api.key.value".asKey())
        dictionary.setObject("a@b.c", forKey = "email".asKey())
        @Suppress("UNCHECKED_CAST")
        val params = dictionary as Map<Any?, *>
        val event = assertNotNull(DispatchProjection(emptyList(), TestTimeSource()).event("purchase", params, "value,user.api.key.value,absent", 1))
        assertEquals(mapOf<String, Any?>("value" to 12.5, "user.api.key.value" to "<redacted>"), event.params)
        assertFalse(event.partial)
        val app = assertNotNull(DispatchProjection(listOf("email"), TestTimeSource()).event("purchase", params, fields = null, timeMs = 1))
        assertEquals(event.params + ("email" to "<redacted>"), app.params)
        assertFalse(app.partial)
    }

    /** A Kotlin map may be the app's own, whose lookup can be a write: it is walked by entries. */
    @Test
    fun aKotlinMapIsNotLookedUp() {
        val content = mapOf<String, Any?>("value" to 1)
        val params = object : Map<String, Any?> by content {
            override fun get(key: String): Any? = error("get")
        }
        val event = assertNotNull(DispatchProjection(emptyList(), TestTimeSource()).event("purchase", params, "value", 1))
        assertEquals(mapOf<String, Any?>("value" to 1L), event.params)
    }

    @Suppress("CAST_NEVER_SUCCEEDS")
    private fun String.asKey(): NSCopyingProtocol = this as NSCopyingProtocol

    @Test
    fun theGuardRefusesOnlyANestedEntry() {
        assertTrue(enterDispatchCapture())
        assertFalse(enterDispatchCapture())
        exitDispatchCapture()
        assertTrue(enterDispatchCapture())
        exitDispatchCapture()
    }
}
