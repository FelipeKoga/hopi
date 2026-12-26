package dev.koga.hopi.android

import dev.koga.hopi.android.internal.BoundedCapture
import dev.koga.hopi.network.internal.CaptureBudget
import dev.koga.hopi.network.internal.ktor.BoundedBuffer
import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import okio.Buffer

class BoundedCaptureTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    @Test
    fun nothingIsAllocatedBeforeTheFirstCopy() {
        // A body known to reach the cap, closed unread: no cap-sized array.
        val capture = BoundedCapture(256 * 1024, sizeHint = 20L * 1024 * 1024)
        assertEquals(emptyList(), blocks(capture))
        assertEquals(0, capture.bytes().size)
        capture.take(ByteArray(10) { it.toByte() }, 0, 10)
        // Then one block at the cap, which never grows; a body shorter than its length is trimmed.
        assertEquals(listOf(256 * 1024), blocks(capture))
        assertEquals(10, capture.kept)
        assertContentEquals(ByteArray(10) { it.toByte() }, capture.bytes())
    }

    @Test
    fun manyIncompleteStreamsWithLargeHintsOnlyHoldTheirFirstBlock() {
        val captures = List(24) { index ->
            val hint = if (index % 2 == 0) Long.MAX_VALUE else 8L * 1024 * 1024
            val capture = BoundedCapture(64 * 1024 * 1024, hint)
            capture.takeByte(index)
            assertEquals(8 * 1024, capture.held)
            capture
        }
        val tail = byteArrayOf(7, 8)
        for (capture in captures) capture.take(tail, 0, tail.size)
        assertEquals(captures.size * 8 * 1024, captures.sumOf { it.held })
        captures.forEachIndexed { index, capture ->
            capture.freeze()
            assertContentEquals(byteArrayOf(index.toByte(), 7, 8), capture.bytes())
            assertEquals(3L, capture.total)
            assertFalse(capture.truncated)
        }
    }

    @Test
    fun simultaneousAndroidAndKtorStreamsShareOneBudgetAndReturnItOnHandoff() {
        val core = CaptureBudget.BASE
        val cap = 2 * core
        val body = ByteArray(cap) { (it % 251).toByte() }
        val start = CountDownLatch(1)
        val android = List(6) { BoundedCapture(cap, body.size.toLong()) }
        val ktor = List(6) { BoundedBuffer(cap, body.size.toLong()) }
        // Leave four full grants and an uneven final one for twelve concurrent captures.
        val remaining = 4 * core + 37
        val occupied = CaptureBudget.capacity - remaining
        val busy = CaptureBudget(this)
        try {
            assertEquals(occupied, busy.allow(core, occupied))
            val readers = android.map { capture ->
                thread {
                    start.await()
                    capture.take(Buffer().write(body), 0, body.size.toLong())
                }
            } + ktor.map { buffer ->
                thread {
                    start.await()
                    buffer.append(body, 0, body.size)
                }
            }
            start.countDown()
            readers.forEach { it.join() }

            val lengths = android.map { capture ->
                assertEquals(body.size.toLong(), capture.total)
                assertEquals(capture.kept < body.size, capture.truncated)
                assertEquals(capture.kept, capture.held)
                capture.freeze()
                assertContentEquals(body.copyOf(capture.kept), capture.bytes())
                capture.kept
            } + ktor.map { buffer ->
                val result = buffer.body(null)
                assertEquals(body.size.toLong(), result.totalBytes)
                assertEquals(result.bytes.size < body.size, result.truncated)
                assertContentEquals(body.copyOf(result.bytes.size), result.bytes)
                result.bytes.size
            }
            assertEquals(List(7) { core } + (core + 37) + List(4) { cap }, lengths.sorted())
            assertEquals(remaining, busy.allow(core, remaining))
            assertEquals(0, busy.allow(core, 1))
        } finally {
            android.forEach { it.freeze() }
            ktor.forEach { it.body(null) }
            busy.release()
        }
    }

    @Test
    fun aLargeCaptureGrowsWithArrivalsButAnAlreadyBufferedOneNeedsNoJoin() {
        val cap = 512 * 1024
        val body = ByteArray(cap + 13) { (it % 251).toByte() }
        val capture = BoundedCapture(cap, sizeHint = body.size.toLong())
        capture.take(body, 0, 10_000)
        assertEquals(16 * 1024, capture.held)
        capture.take(body, 10_000, body.size - 10_000)
        assertEquals(cap, capture.held)
        assertTrue(blocks(capture).all { it <= 64 * 1024 })
        assertContentEquals(body.copyOf(cap), capture.bytes())
        assertEquals(body.size.toLong(), capture.total)
        assertTrue(capture.truncated)

        val ready = BoundedCapture(cap, sizeHint = body.size.toLong())
        ready.take(Buffer().write(body), 0, body.size.toLong())
        assertSame(ready.bytes(), ready.bytes())
        assertContentEquals(body.copyOf(cap), ready.bytes())
        assertEquals(body.size.toLong(), ready.total)
        assertTrue(ready.truncated)
    }

    @Test
    fun heldIsWhatTheBlocksTakeAsTheyGrow() {
        // What a record queued to the store counts: the blocks, not only the bytes kept in them.
        val capture = BoundedCapture(64 * 1024)
        assertEquals(0, capture.held)
        capture.take(ByteArray(10), 0, 10)
        assertEquals(8 * 1024, capture.held)
        capture.take(ByteArray(9 * 1024), 0, 9 * 1024)
        assertEquals(16 * 1024, capture.held)
        assertEquals(listOf(8 * 1024, 8 * 1024), blocks(capture))
        assertEquals(blocks(capture).sum(), capture.held)
        assertEquals(10 + 9 * 1024, capture.kept)
    }

    @Test
    fun aBodyOfItsContentLengthIsOneExactBlockThatNeedsNoJoin() {
        val body = ByteArray(100_000) { (it % 251).toByte() }
        val capture = BoundedCapture(256 * 1024, sizeHint = body.size.toLong())
        capture.take(body, 0, 60_000)
        capture.take(body, 60_000, 40_000)
        assertEquals(listOf(body.size), blocks(capture))
        assertEquals(body.size, capture.held)
        assertContentEquals(body, capture.bytes())
        assertSame(capture.bytes(), capture.bytes(), "the block itself, not a copy")
    }

    @Test
    fun aBodyKnownToPassTheCapIsOneCapSizedBlockThatNeedsNoJoin() {
        // The usual giant body: a Content-Length past the cap. One block at the cap, never a second
        // one at it (whose join would copy the cap on the store's thread), and the count goes on.
        val cap = 256 * 1024
        val body = ByteArray(300_001) { (it % 251).toByte() }
        val capture = BoundedCapture(cap, sizeHint = 20L * 1024 * 1024)
        capture.take(body, 0, 200_000)
        capture.take(body, 200_000, 100_000) // across the cap
        capture.takeByte(body[300_000].toInt() and 0xff)
        assertEquals(listOf(cap), blocks(capture))
        assertEquals(cap, capture.held)
        assertEquals(cap, capture.kept)
        assertEquals(300_001L, capture.total)
        assertTrue(capture.truncated)
        assertContentEquals(body.copyOf(cap), capture.bytes())
        assertSame(capture.bytes(), capture.bytes(), "the block itself, not a copy")
    }

    @Test
    fun aChunkedBodyUnderTheCapAllocatesItsBlocksThenOneJoin() {
        // No size to start from: blocks of 8 KB growing to 64 KB hold the body plus at most one
        // unfilled block, and the store's join copies it once: about 2x the body in all. One array
        // grown by doubling allocated 2 MB on the reader for this body, and its trim 1 MB more.
        val body = ByteArray(1_000_000) { (it % 251).toByte() }
        fun captureOnce(): Triple<BoundedCapture, Long, Long> {
            val capture = BoundedCapture(8 * 1024 * 1024)
            val start = allocated()
            var offset = 0
            while (offset < body.size) {
                val size = minOf(3_001, body.size - offset)
                capture.take(body, offset, size)
                offset += size
            }
            val taken = allocated()
            capture.bytes()
            return Triple(capture, taken - start, allocated() - taken)
        }
        repeat(3) { captureOnce() } // warm-up
        val (capture, taking, joining) = captureOnce()
        assertTrue(taking < body.size + 128 * 1024, "the takes allocated $taking bytes for a ${body.size}-byte body")
        assertTrue(joining in body.size.toLong()..body.size + 16L * 1024, "the join allocated $joining bytes for a ${body.size}-byte body")
        assertEquals(listOf(8, 8, 16, 32).map { it * 1024 } + List(15) { 64 * 1024 }, blocks(capture))
        assertEquals(blocks(capture).sum(), capture.held)
        assertContentEquals(body, capture.bytes())
        assertEquals(body.size.toLong(), capture.total)
        assertFalse(capture.truncated)
    }

    @Test
    fun aChunkedBodyThatEndsOnABlockBoundaryOpensNoBlockMore() {
        val body = ByteArray(64 * 1024 + 1) { (it % 251).toByte() }
        val capture = BoundedCapture(1024 * 1024)
        // Single bytes fill the first block exactly: the only block, so it is the body as it is.
        for (i in 0 until 8 * 1024) capture.takeByte(body[i].toInt() and 0xff)
        assertEquals(listOf(8 * 1024), blocks(capture))
        assertSame(capture.bytes(), capture.bytes(), "one full block needs no join")
        // Up to the end of the fourth block: nothing allocated past it.
        capture.take(body, 8 * 1024, 56 * 1024)
        assertEquals(listOf(8, 8, 16, 32).map { it * 1024 }, blocks(capture))
        assertEquals(capture.kept, capture.held)
        assertContentEquals(body.copyOf(64 * 1024), capture.bytes())
        // One byte more opens the next block, as large as what is kept (64 KB at most).
        capture.takeByte(body[64 * 1024].toInt() and 0xff)
        assertEquals(listOf(8, 8, 16, 32, 64).map { it * 1024 }, blocks(capture))
        assertContentEquals(body, capture.bytes())
        assertEquals(body.size.toLong(), capture.total)
        assertFalse(capture.truncated)
    }

    @Test
    fun aChunkedBodyPastTheCapFillsItsBlocksToTheCapExactly() {
        // As OkHttp's tee takes them: from a buffer it does not consume, at offsets inside a segment
        // or on its boundary. The last block stops at the cap, so the blocks take the cap and no more.
        val body = ByteArray(300_000) { (it % 251).toByte() }
        val cap = 200_000
        val source = Buffer()
        val capture = BoundedCapture(cap)
        var offset = 0
        for (size in listOf(1, 8191, 8192, 3, 20_000, 65_536, 77, 100_000, 97_999, 1)) {
            source.write(body, offset, size)
            capture.take(source, offset.toLong(), size.toLong())
            offset += size
        }
        assertEquals(body.size, offset)
        assertContentEquals(body, source.readByteArray(), "the source is not consumed")
        assertEquals(listOf(8, 8, 16, 32, 64, 64).map { it * 1024 } + (cap - 192 * 1024), blocks(capture))
        assertEquals(cap, capture.held)
        assertEquals(cap, capture.kept)
        assertContentEquals(body.copyOf(cap), capture.bytes())
        assertEquals(body.size.toLong(), capture.total)
        assertTrue(capture.truncated)
    }

    @Test
    fun byteArrayCaptureAndFieldInspectionWorkWithoutOkio() {
        val loader = RewritingClassLoader(javaClass.classLoader, hidden = listOf("okio.", "okhttp3."))
        val probe = loader.loadClass(NoOkioProbe::class.java.name).getDeclaredConstructor().newInstance() as Runnable
        probe.run()
    }

    class NoOkioProbe : Runnable {
        override fun run() {
            assertFailsWith<ClassNotFoundException> { javaClass.classLoader.loadClass("okio.Buffer") }
            val capture = BoundedCapture(3)
            capture.take("abcd".encodeToByteArray(), 0, 4)
            assertTrue(capture.freeze())
            assertEquals(4L, capture.total)
            assertTrue(capture.truncated)
            assertContentEquals("abc".encodeToByteArray(), capture.bytes())
            assertTrue(BoundedCapture::class.java.declaredFields.isNotEmpty())
        }
    }

    @Test
    fun accumulatedTailsWorkWithTheAppsOwnOkio() {
        TailProbe().run()
        // The same compiled capture on Okio 1.x and 3.x. Even 3.12's Okio can load the
        // capture, though the interceptor deliberately leaves that OkHttp version alone.
        for (name in listOf("okhttp312", "okhttp314", "ktorOkhttp")) {
            val loader = RewritingClassLoader(javaClass.classLoader, jars = testJars(name))
            val probe = loader.loadClass(TailProbe::class.java.name).getDeclaredConstructor().newInstance() as Runnable
            probe.run()
        }
    }

    class TailProbe : Runnable {
        override fun run() {
            val prefix = CaptureBudget.BASE
            val cap = prefix + 8192 + 21
            val body = ByteArray(prefix + 3 * 8192 + 5) { (it % 251).toByte() }
            val capture = BoundedCapture(cap, body.size.toLong())
            val field = BoundedCapture::class.java.getDeclaredField("readCursor").apply { isAccessible = true }
            // Shift the first segment so the next append starts three bytes before a boundary.
            val source = Buffer().write(ByteArray(8189)).write(body, 0, prefix)
            source.skip(8189)
            capture.take(source, 0, prefix.toLong())
            assertNull(field.get(capture), "no cursor for the default prefix")
            var offset = prefix
            var previous: Buffer.UnsafeCursor? = null
            for (n in listOf(3, 1, 3 * 8192, 1)) {
                source.write(body, offset, n)
                capture.take(source, offset.toLong(), n.toLong())
                offset += n
                assertEquals(offset.toLong(), source.size)
                assertEquals(offset.toLong(), capture.total)
                assertEquals(minOf(offset, cap), capture.kept)
                val cursor = assertNotNull(field.get(capture) as Buffer.UnsafeCursor?)
                if (previous != null) assertSame(previous, cursor)
                assertFalse(cursor.readWrite)
                assertNull(cursor.buffer)
                assertNull(cursor.data)
                previous = cursor
            }
            assertContentEquals(body, source.readByteArray())
            assertTrue(capture.freeze())
            assertTrue(capture.truncated)
            assertEquals(cap, capture.held)
            assertContentEquals(body.copyOf(cap), capture.bytes())
        }
    }

    @Test
    fun aShortGrantWithinAnAppendedChunkStillCountsTheWholeChunk() {
        val prefix = CaptureBudget.BASE
        val body = ByteArray(prefix + 20_000) { (it % 251).toByte() }
        val busy = CaptureBudget(this)
        val capture = BoundedCapture(body.size)
        try {
            val occupied = CaptureBudget.capacity - 37
            assertEquals(occupied, busy.allow(prefix, occupied))
            val source = Buffer().write(body, 0, prefix)
            capture.take(source, 0, prefix.toLong())
            source.write(body, prefix, 20_000)
            capture.take(source, prefix.toLong(), 20_000)
            assertEquals(0, busy.allow(prefix, 1))
            assertEquals(prefix + 37, capture.held)
            assertEquals(body.size.toLong(), capture.total)
            assertTrue(capture.truncated)
            assertTrue(capture.freeze())
            assertEquals(37, busy.allow(prefix, 37))
            assertContentEquals(body.copyOf(prefix + 37), capture.bytes())
            assertContentEquals(body, source.readByteArray())
        } finally {
            capture.freeze()
            busy.release()
        }
    }

    @Test
    fun lateRangesKeepOkioBoundsChecksAndRespectReplayAndFreeze() {
        val offset = CaptureBudget.BASE.toLong()
        val source = Buffer().write(ByteArray(CaptureBudget.BASE)).writeUtf8("abcdef")
        for (replay in listOf(false, true)) {
            val capture = BoundedCapture(32)
            assertFailsWith<ArrayIndexOutOfBoundsException> { capture.take(source, offset, 7) }
            capture.take(source, offset, 2) // an interior range
            capture.take(source, offset + 2, 4)
            if (replay) capture.replay() else assertTrue(capture.freeze())
            capture.take(source, offset, 6)
            assertEquals(6L, capture.total)
            assertEquals(replay, capture.truncated)
            assertContentEquals("abcdef".encodeToByteArray(), capture.bytes())
        }
    }

    @Test
    fun aChunkedBodyOfExactlyTheCapIsWholeUntilOneByteMore() {
        val cap = 64 * 1024
        val body = ByteArray(cap + 1) { (it % 251).toByte() }
        val capture = BoundedCapture(cap)
        var offset = 0
        for (size in listOf(5_000, 3_192, 9_000, 40_000, 8_344)) {
            capture.take(body, offset, size)
            offset += size
        }
        assertEquals(cap, offset)
        assertEquals(cap, capture.kept)
        assertEquals(cap.toLong(), capture.total)
        assertFalse(capture.truncated, "every byte seen was kept")
        assertEquals(listOf(8, 8, 16, 32).map { it * 1024 }, blocks(capture))
        assertContentEquals(body.copyOf(cap), capture.bytes())
        // One byte past the cap is only counted: no block opens for it.
        capture.takeByte(body[cap].toInt() and 0xff)
        assertEquals(cap + 1L, capture.total)
        assertTrue(capture.truncated)
        assertEquals(listOf(8, 8, 16, 32).map { it * 1024 }, blocks(capture))
        assertEquals(cap, capture.held)
        assertContentEquals(body.copyOf(cap), capture.bytes())
    }

    @Test
    fun aBodyLongerThanItsContentLengthGoesOnInBlocksUpToTheCap() {
        val body = ByteArray(100_000) { it.toByte() }
        val capture = BoundedCapture(64 * 1024, sizeHint = 10_000)
        capture.take(body, 0, body.size)
        assertEquals(listOf(10_000, 10_000, 20_000, 64 * 1024 - 40_000), blocks(capture))
        assertEquals(64 * 1024, capture.held)
        assertContentEquals(body.copyOf(64 * 1024), capture.bytes())
        assertEquals(body.size.toLong(), capture.total)
        assertTrue(capture.truncated)
    }

    @Test
    fun anEmptyBodyAllocatesNothing() {
        // Chunked, or a Content-Length of 0: no block, and an empty array for the store.
        for (sizeHint in listOf(-1L, 0L)) {
            val capture = BoundedCapture(64 * 1024, sizeHint)
            capture.take(ByteArray(0), 0, 0)
            capture.take(Buffer(), 0, 0)
            assertTrue(capture.freeze())
            assertEquals(emptyList(), blocks(capture))
            assertEquals(0, capture.held)
            assertEquals(0, capture.bytes().size)
            assertEquals(0L, capture.total)
            assertFalse(capture.truncated)
        }
        // A body said to be empty that has bytes after all grows as one of unknown size.
        val capture = BoundedCapture(64 * 1024, sizeHint = 0)
        capture.take("abc".encodeToByteArray(), 0, 3)
        assertEquals(listOf(8 * 1024), blocks(capture))
        assertContentEquals("abc".encodeToByteArray(), capture.bytes())
    }

    @Test
    fun singleBytesAreCopiedBelowTheCapAndOnlyCountedPastIt() {
        val capture = BoundedCapture(2)
        for (b in "abc".encodeToByteArray()) capture.takeByte(b.toInt())
        assertContentEquals("ab".encodeToByteArray(), capture.bytes())
        assertEquals(3L, capture.total)
        assertTrue(capture.truncated)
    }

    @Test
    fun afterTheFreezeNothingIsTakenAndOnlyTheFirstFreezeEnds() {
        val capture = BoundedCapture(8)
        capture.take("abc".encodeToByteArray(), 0, 3)
        assertTrue(capture.freeze())
        assertFalse(capture.freeze(), "a second end does not end the record again")
        capture.take("defghijkl".encodeToByteArray(), 0, 9)
        capture.takeByte('x'.code)
        capture.skipped(100)
        capture.take(Buffer().writeUtf8("more"), 0, 4)
        assertContentEquals("abc".encodeToByteArray(), capture.bytes())
        assertEquals(3L, capture.total)
        assertFalse(capture.truncated)
    }

    @Test
    fun aReplayKeepsWhatWasTakenStopsCountingAndIsTruncated() {
        val capture = BoundedCapture(8)
        capture.take("abc".encodeToByteArray(), 0, 3)
        capture.replay()
        capture.take("abc".encodeToByteArray(), 0, 3)
        assertContentEquals("abc".encodeToByteArray(), capture.bytes())
        assertEquals(3L, capture.total)
        assertTrue(capture.truncated)
    }

    @Test
    fun aFreezeOnAnotherThreadSeesEveryTakeBeforeItAndNoneAfter() {
        // A reader keeps taking while a second thread ends the record (a disconnect mid-read).
        val chunk = ByteArray(100) { 'x'.code.toByte() }
        val source = Buffer().write(ByteArray(CaptureBudget.BASE)).write(chunk)
        repeat(50) { round ->
            val capture = BoundedCapture(64 * 1024)
            val taken = CountDownLatch(20)
            val stop = AtomicBoolean(false)
            val reader = thread {
                while (!stop.get()) {
                    if (round % 2 == 0) capture.take(chunk, 0, chunk.size)
                    else capture.take(source, CaptureBudget.BASE.toLong(), chunk.size.toLong())
                    taken.countDown()
                }
            }
            val reached = taken.await(5, TimeUnit.SECONDS)
            assertTrue(capture.freeze())
            val kept = capture.kept
            val total = capture.total
            val bytes = capture.bytes()
            stop.set(true)
            reader.join()
            assertTrue(reached, "reader stopped before the first 20 takes")
            assertEquals(kept, bytes.size)
            assertTrue(bytes.all { it == 'x'.code.toByte() }, "no zero-filled tail")
            assertEquals(minOf(total, 64L * 1024).toInt(), kept, "count and bytes agree")
            assertEquals(total, capture.total, "nothing taken after the freeze")
            assertContentEquals(bytes, capture.bytes())
        }
    }

    private fun allocated(): Long = threads.currentThreadAllocatedBytes

    /** The sizes of the capture's blocks, in order: what its copies allocated. */
    private fun blocks(capture: BoundedCapture): List<Int> {
        fun field(name: String): Any? = BoundedCapture::class.java.getDeclaredField(name).apply { isAccessible = true }.get(capture)

        @Suppress("UNCHECKED_CAST")
        val full = field("full") as List<ByteArray>?
        val block = field("block") as ByteArray
        return (full.orEmpty() + block).map { it.size }.filter { it > 0 }
    }
}
