package dev.koga.hopi.core.perf

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The watchdog on a real thread and clock. HangDetectorTest covers the threshold boundary
 * with a controlled clock. Here the real waiter must park, wake and capture the main stack.
 */
class HangWatchdogTest {
    private val busy = BusyState()
    private val data = PerfData()
    private lateinit var main: Thread
    private val platform = object : HangPlatform {
        override fun nowMs(): Long = System.nanoTime() / 1_000_000

        override fun monotonicNs(): Long = System.nanoTime()

        override fun captureMainStack(): List<String> = main.stackTrace.map { it.toString() }

        override fun debuggerAttached(): Boolean = false

        override fun postHeartbeat() = Unit
    }
    private val detector = HangDetector(busy, platform, data, thresholdMs = 150)
    private val watchdog = HangWatchdog(busy, detector, platform::nowMs)
    private val watchdogThread = thread(name = "hopi-perf-hang") { watchdog.run() }

    @AfterTest
    fun tearDown() {
        watchdog.stop()
        watchdogThread.join(2_000)
    }

    private fun stall() {
        // Keep this named frame on the main stack through all three real samples. A late
        // wake can legitimately reset the detector's clock when it detects a process freeze.
        waitFor("three watchdog samples") { data.hangs.since(0).singleOrNull()?.stacks?.size == 3 }
    }

    @Test
    fun aStallOverTheThresholdIsOneHangWithTheMainStack() {
        main = Thread.currentThread()
        waitFor("the initial untimed sleep") { busy.signal.sleeping }
        val wakes = busy.signal.wakeups
        Thread.sleep(300)
        assertEquals(wakes, busy.signal.wakeups, "an idle main thread wakes nothing")
        assertEquals(0, data.hangs.count)

        val begun = platform.nowMs()
        busy.begin(begun)
        stall()
        busy.end(platform.nowMs())
        waitFor("the hang to end") { data.hangs.since(0).singleOrNull()?.ended == true }
        val hang = data.hangs.since(0).single()
        assertTrue(hang.durationMs in 600..(platform.nowMs() - begun), "$hang")
        assertEquals(3, hang.stacks.size, "stacks at 150, 300 and 600 ms")
        assertTrue(hang.stacks.all { stack -> stack.any { "stall" in it } }, hang.stacks.toString())
    }
}

private fun waitFor(description: String, ready: () -> Boolean) {
    val start = System.nanoTime()
    while (!ready()) {
        assertTrue(System.nanoTime() - start < 10_000_000_000L, "timed out waiting for $description")
        Thread.sleep(5)
    }
}

/**
 * A lease in force (a CLI `perf start hangs` gives one of 600 s) bounds the idle sleep but must not
 * blind it: the watchdog still parks, so the idle-to-busy transition of a hang wakes it.
 */
class LeasedHangWatchdogTest {
    private val busy = BusyState()
    private val data = PerfData()
    private val platform = object : HangPlatform {
        override fun nowMs(): Long = System.nanoTime() / 1_000_000

        override fun monotonicNs(): Long = System.nanoTime()

        override fun captureMainStack(): List<String> = listOf("lease.test")

        override fun debuggerAttached(): Boolean = false

        override fun postHeartbeat() = Unit
    }
    private val lease = object : PerfTimer {
        override fun msUntilDue(): Long = 600_000

        override fun fire() = Unit
    }
    private val detector = HangDetector(busy, platform, data, thresholdMs = 150)
    private val parked = CountDownLatch(1)
    private val leasedBusy = object : MainBusy by busy {
        override fun doze(nanos: Long) {
            if (nanos == lease.msUntilDue() * 1_000_000) parked.countDown()
            busy.doze(nanos)
        }
    }
    private val watchdog = HangWatchdog(leasedBusy, detector, platform::nowMs, lease)
    private val watchdogThread = thread(name = "hopi-perf-hang") { watchdog.run() }

    @AfterTest
    fun tearDown() {
        watchdog.stop()
        watchdogThread.join(2_000)
    }

    @Test
    fun aHangUnderALeaseIsDetectedAfterAnIdleStretch() {
        // Distinguish the 600 s lease wait from the initial 150 ms idle doze.
        assertTrue(parked.await(10, TimeUnit.SECONDS), "no lease-bounded sleep")
        waitFor("the watchdog to park") { busy.signal.dozing }
        val begun = platform.nowMs()
        busy.begin(begun)
        waitFor("detection during the running unit") { data.hangs.count == 1 }
        busy.end(platform.nowMs())
        waitFor("the leased hang to end") { data.hangs.since(0).singleOrNull()?.ended == true }
        val hang = data.hangs.since(0).single()
        assertTrue(hang.durationMs in 150..(platform.nowMs() - begun), "$hang")
    }
}
