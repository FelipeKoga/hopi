package dev.koga.hopi.cli

import dev.koga.hopi.connect.RemoteAnalyticsEvent
import dev.koga.hopi.connect.RemoteAnalyticsStatus
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The human text of `hopi events` (EventsRender): the shape of each line, with every value in full. */
class EventsRenderTest {
    private val utc = ZoneId.of("UTC")
    private val at = Instant.parse("2026-01-02T10:31:05.120Z").toEpochMilli()

    private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(mapOf(*pairs))

    private fun event(
        params: JsonObject = obj(),
        extras: JsonObject = obj(),
        partial: Boolean = false,
    ) = RemoteAnalyticsEvent(seq = 12, timeMs = at, provider = "amplitude", name = "purchase", params = params, extras = extras, partial = partial)

    @Test
    fun aLineShowsSeqTimeProviderNameAndEveryValueInOrder() {
        val line = EventsRender.line(
            event(params = obj("plan" to JsonPrimitive("pro"), "count" to JsonPrimitive(3)), extras = obj("campaign" to JsonPrimitive("spring"))),
            utc,
        )
        assertEquals("12  10:31:05.120  amplitude  purchase  params: plan=\"pro\" count=3  extras: campaign=\"spring\"", line)
    }

    @Test
    fun noParamsOrExtrasShowADash() {
        assertEquals("12  10:31:05.120  amplitude  purchase  params: -  extras: -", EventsRender.line(event(), utc))
    }

    @Test
    fun aPartialEventIsMarkedOnItsLine() {
        assertTrue(EventsRender.line(event(partial = true), utc).endsWith("  (partial)"))
    }

    @Test
    fun aRedactedValueIsShownAsTheAppKeptIt() {
        val line = EventsRender.line(event(params = obj("api_key" to JsonPrimitive("<redacted>"))), utc)
        assertTrue("params: api_key=\"<redacted>\"" in line, line)
    }

    @Test
    fun aLineBreakInAValueCannotSplitTheLine() {
        val line = EventsRender.line(event(params = obj("note" to JsonPrimitive("first\nsecond"))), utc)
        assertFalse('\n' in line, line)
    }

    @Test
    fun theDetailListsEveryParamAndExtraOnItsOwnLine() {
        val lines = EventsRender.detail(
            event(params = obj("plan" to JsonPrimitive("pro")), extras = obj(), partial = true),
            utc,
        )
        assertEquals(
            listOf(
                "event 12  10:31:05.120  (partial)",
                "  provider  amplitude",
                "  name      purchase",
                "  params",
                "    plan = \"pro\"",
                "  extras  none",
            ),
            lines,
        )
    }

    @Test
    fun noticeNamesWhatTheRingOrTheQueueLost() {
        assertNull(EventsRender.notice(RemoteAnalyticsStatus(held = 1, evicted = 0, dropped = 0, limit = 1000)))
        assertEquals(
            "hopi: 5 older events left the ring (it keeps the newest 1000)",
            EventsRender.notice(RemoteAnalyticsStatus(held = 1000, evicted = 5, dropped = 0, limit = 1000)),
        )
        assertEquals(
            "hopi: 2 events dropped before they were stored (the queue was full)",
            EventsRender.notice(RemoteAnalyticsStatus(held = 1, evicted = 0, dropped = 2, limit = 1000)),
        )
        assertEquals(
            "hopi: 1 older event left the ring (it keeps the newest 4)\nhopi: 2 events dropped before they were stored (the queue was full)",
            EventsRender.notice(RemoteAnalyticsStatus(held = 4, evicted = 1, dropped = 2, limit = 4)),
        )
        assertEquals(
            "hopi: 1 event dropped before it was stored (the queue was full)",
            EventsRender.notice(RemoteAnalyticsStatus(held = 1, evicted = 0, dropped = 1, limit = 1000)),
        )
    }
}
