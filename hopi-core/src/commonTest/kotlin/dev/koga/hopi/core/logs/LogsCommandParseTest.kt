package dev.koga.hopi.core.logs

import dev.koga.hopi.core.bridge.BridgeCommand
import dev.koga.hopi.core.bridge.BridgeParseResult
import dev.koga.hopi.logs.HopiLogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LogsCommandParseTest {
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
    fun listAndTailTakeTheFiltersAndDefaults() {
        assertEquals(BridgeCommand.LogsList(0, LogLimits.DEFAULT_LIMIT, null, null), parsed("""{"cmd":"logs.list"}"""))
        assertEquals(
            BridgeCommand.LogsList(4, 5, HopiLogLevel.WARN, "Net"),
            parsed("""{"cmd":"logs.list","since":4,"limit":5,"level":"WARN","tag":"Net"}"""),
        )
        assertEquals(BridgeCommand.LogsTail(0, null, null), parsed("""{"cmd":"logs.tail"}"""))
        assertEquals(BridgeCommand.LogsTail(9, HopiLogLevel.ERROR, null), parsed("""{"cmd":"logs.tail","since":9,"level":"error"}"""))
    }

    @Test
    fun badArgumentsAreRefused() {
        assertEquals("invalid \"limit\"", invalid("""{"cmd":"logs.list","limit":0}"""))
        assertEquals("invalid \"limit\"", invalid("""{"cmd":"logs.list","limit":${LogLimits.MAX_LIMIT + 1}}"""))
        assertEquals("invalid \"level\"", invalid("""{"cmd":"logs.list","level":"loud"}"""))
        assertEquals("invalid \"level\"", invalid("""{"cmd":"logs.tail","level":3}"""))
        assertEquals("invalid \"tag\"", invalid("""{"cmd":"logs.tail","tag":3}"""))
        assertEquals("invalid \"seq\"", invalid("""{"cmd":"logs.get"}"""))
    }

    @Test
    fun onlyClearIsAWrite() {
        assertTrue(parsed("""{"cmd":"logs.clear"}""").isWrite)
        assertFalse(parsed("""{"cmd":"logs.list"}""").isWrite)
        assertFalse(parsed("""{"cmd":"logs.get","seq":1}""").isWrite)
        assertFalse(parsed("""{"cmd":"logs.tail"}""").isWrite)
    }
}
