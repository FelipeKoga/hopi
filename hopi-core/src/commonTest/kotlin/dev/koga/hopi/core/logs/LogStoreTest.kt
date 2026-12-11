package dev.koga.hopi.core.logs

import dev.koga.hopi.logs.HopiLogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LogStoreTest {
    private fun entry(message: String, level: HopiLogLevel = HopiLogLevel.INFO, tag: String = "App") =
        LogEntry.bounded(1, level, tag, message, LogSource.APP)

    private fun LogStore.messages(since: Long = 0, limit: Int = 100, filter: LogFilter = LogFilter()) =
        since(since, limit, filter).entries.map { it.message }

    @Test
    fun theOldestLeaveFirstAndSequenceNumbersGoOn() {
        val store = LogStore(maxEntries = 2)
        for (message in listOf("a", "b", "c")) store.add(entry(message))
        assertEquals(listOf("b", "c"), store.messages())
        assertEquals(1, store.evictedCount)
        assertEquals(1, store.since(0, 10).skipped)
        assertNull(store.get(1))
        assertEquals("c", store.get(3)?.message)
        assertNull(store.get(4))
        assertEquals(2, store.clear())
        assertEquals(4, store.add(entry("d")).seq)
        assertEquals(listOf("d"), store.messages())
    }

    @Test
    fun theByteCapEvictsToo() {
        val store = LogStore(maxBytes = 3 * entry("x".repeat(100)).approxBytes)
        repeat(5) { store.add(entry("x".repeat(100))) }
        assertEquals(3, store.size)
        assertEquals(2, store.evictedCount)
    }

    @Test
    fun sinceFiltersByLevelAndTagAndSaysWhereToGoOn() {
        val store = LogStore()
        store.add(entry("a", HopiLogLevel.DEBUG))
        store.add(entry("b", HopiLogLevel.ERROR, "Net"))
        store.add(entry("c", HopiLogLevel.WARN))
        store.add(entry("d", HopiLogLevel.VERBOSE))
        assertEquals(listOf("b", "c"), store.messages(filter = LogFilter(minLevel = HopiLogLevel.WARN)))
        assertEquals(listOf("b"), store.messages(filter = LogFilter(tag = "Net")))
        val page = store.since(0, 1, LogFilter(minLevel = HopiLogLevel.WARN))
        assertEquals(2, page.next)
        assertEquals(4, store.since(page.next, 10, LogFilter(tag = "Net")).next)
        assertEquals(9, store.since(9, 10).next)
    }

    @Test
    fun longMessagesAndTagsAreCut() {
        val long = entry("m".repeat(LogLimits.MAX_MESSAGE_CHARS + 1), tag = "t".repeat(500))
        assertTrue(long.truncated)
        assertEquals(LogLimits.MAX_MESSAGE_CHARS, long.message.length)
        assertEquals(LogLimits.MAX_TAG_CHARS, long.tag.length)
        assertFalse(entry("short").truncated)
    }

    @Test
    fun listenersAreToldUntilTheyCancel() {
        val store = LogStore()
        var told = 0
        val subscription = store.subscribe { told++ }
        store.add(entry("a"))
        subscription.cancel()
        store.add(entry("b"))
        assertEquals(1, told)
    }
}
