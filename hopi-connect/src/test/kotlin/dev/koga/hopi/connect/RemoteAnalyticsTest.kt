package dev.koga.hopi.connect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The decoders for the `analytics` and `event` lines, without a bridge. */
class RemoteAnalyticsTest {
    private fun json(line: String) = Json.parseToJsonElement(line).jsonObject

    @Test
    fun decodesTheStatusLine() {
        val status = assertNotNull(RemoteAnalyticsStatus.decode(json("""{"type":"analytics","held":2,"evicted":1,"dropped":3,"limit":1000}""")))
        assertEquals(2, status.held)
        assertEquals(1L, status.evicted)
        assertEquals(3L, status.dropped)
        assertEquals(1000L, status.limit)
    }

    @Test
    fun aLineOfAnotherTypeIsNotAStatus() {
        assertNull(RemoteAnalyticsStatus.decode(json("""{"type":"event","held":2,"evicted":0,"dropped":0,"limit":1000}""")))
        assertNull(RemoteAnalyticsStatus.decode(json("""{"type":"analytics","evicted":0}""")), "held is required")
    }

    @Test
    fun decodesAnEventWithItsValuesAndPartialFlag() {
        val event = assertNotNull(
            RemoteAnalyticsEvent.decode(
                json("""{"type":"event","seq":3,"time":1700000000000,"provider":"amplitude","name":"purchase","params":{"plan":"pro","api_key":"<redacted>"},"extras":{"campaign":"spring"},"partial":true}"""),
            ),
        )
        assertEquals(3L, event.seq)
        assertEquals(1_700_000_000_000L, event.timeMs)
        assertEquals("amplitude", event.provider)
        assertEquals("purchase", event.name)
        assertEquals("pro", event.params["plan"]?.jsonPrimitive?.content)
        assertEquals("<redacted>", event.params["api_key"]?.jsonPrimitive?.content, "a redacted value is shown as the app sent it")
        assertEquals("spring", event.extras["campaign"]?.jsonPrimitive?.content)
        assertTrue(event.partial)
    }

    @Test
    fun missingParamsAndExtrasAreEmptyAndPartialDefaultsToFalse() {
        val event = assertNotNull(RemoteAnalyticsEvent.decode(json("""{"type":"event","seq":1,"time":5,"provider":"p","name":"n"}""")))
        assertTrue(event.params.isEmpty())
        assertTrue(event.extras.isEmpty())
        assertFalse(event.partial)
    }

    @Test
    fun aParamsValueThatIsNotAnObjectIsTreatedAsNone() {
        val event = assertNotNull(RemoteAnalyticsEvent.decode(json("""{"type":"event","seq":1,"time":5,"provider":"p","name":"n","params":"oops"}""")))
        assertTrue(event.params.isEmpty())
    }

    @Test
    fun anEventWithoutItsIdentityIsNotAnEvent() {
        assertNull(RemoteAnalyticsEvent.decode(json("""{"type":"event","time":5,"provider":"p","name":"n"}""")), "seq is required")
        assertNull(RemoteAnalyticsEvent.decode(json("""{"type":"event","seq":1,"time":5,"name":"n"}""")), "provider is required")
        assertNull(RemoteAnalyticsEvent.decode(json("""{"type":"analytics","seq":1,"time":5,"provider":"p","name":"n"}""")))
    }
}
