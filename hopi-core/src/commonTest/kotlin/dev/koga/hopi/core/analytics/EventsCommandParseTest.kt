package dev.koga.hopi.core.analytics

import dev.koga.hopi.core.bridge.BridgeCommand
import dev.koga.hopi.core.bridge.BridgeParseResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class EventsCommandParseTest {
    private fun parsed(line: String): BridgeCommand {
        val result = BridgeCommand.parse(line)
        assertIs<BridgeParseResult.Ok>(result, line)
        return result.command
    }

    private fun invalid(line: String): String {
        val result = BridgeCommand.parse(line)
        assertIs<BridgeParseResult.Invalid>(result, line)
        return result.message
    }

    @Test
    fun listTakesTheFiltersAndDefaults() {
        assertEquals(BridgeCommand.EventsList(0, AnalyticsLimits.DEFAULT_LIMIT, null, null), parsed("""{"cmd":"events.list"}"""))
        assertEquals(
            BridgeCommand.EventsList(4, 5, "amplitude", "purchase"),
            parsed("""{"cmd":"events.list","since":4,"limit":5,"provider":"amplitude","name":"purchase"}"""),
        )
    }

    @Test
    fun listRefusesABadLimitOrFilter() {
        assertEquals("invalid \"limit\"", invalid("""{"cmd":"events.list","limit":0}"""))
        assertEquals("invalid \"limit\"", invalid("""{"cmd":"events.list","limit":${AnalyticsLimits.MAX_LIMIT + 1}}"""))
        assertEquals("invalid \"provider\"", invalid("""{"cmd":"events.list","provider":7}"""))
    }

    @Test
    fun getNeedsASequenceNumber() {
        assertEquals(BridgeCommand.EventsGet(3), parsed("""{"cmd":"events.get","seq":3}"""))
        assertEquals("invalid \"seq\"", invalid("""{"cmd":"events.get"}"""))
    }

    @Test
    fun tailTakesTheSinceAndFilters() {
        assertEquals(BridgeCommand.EventsTail(0, null, null), parsed("""{"cmd":"events.tail"}"""))
        assertEquals(BridgeCommand.EventsTail(9, "ga4", null), parsed("""{"cmd":"events.tail","since":9,"provider":"ga4"}"""))
    }

    @Test
    fun clearIsAWriteThatNeedsHello() {
        val command = parsed("""{"cmd":"events.clear"}""")
        assertEquals(BridgeCommand.EventsClear, command)
        assertTrue(command.isWrite)
    }

    @Test
    fun readsDoNotNeedHello() {
        assertTrue(!parsed("""{"cmd":"events.list"}""").isWrite)
        assertTrue(!parsed("""{"cmd":"events.get","seq":1}""").isWrite)
        assertTrue(!parsed("""{"cmd":"events.tail"}""").isWrite)
    }
}
