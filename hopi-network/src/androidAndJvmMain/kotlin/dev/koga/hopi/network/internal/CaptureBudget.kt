package dev.koga.hopi.network.internal

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * One reservation per capture whose cap exceeds [BASE]. Android and Ktor share the same pool
 * for bytes above that prefix. A reader never waits for another capture to finish.
 *
 * The reader alone grows a reservation. Cancellation can release it from a different thread.
 * An abandoned stream may never close, so keep the reservation alive without keeping its owner
 * and return its bytes on a later large capture, with no background thread.
 */
internal class CaptureBudget(owner: Any) : WeakReference<Any>(owner, abandoned) {
    private val reserved = AtomicInteger(0)

    init {
        reap()
        active[this] = Unit
    }

    /** How much of the next block fits. A short grant permanently caps this capture's prefix. */
    fun allow(kept: Int, wanted: Int): Int {
        val prefix = (BASE - kept).coerceAtLeast(0)
        if (wanted <= prefix) return wanted
        val held = reserved.get()
        if (held < 0) return prefix
        val extra = wanted - prefix
        if (available.get() < extra) reap()
        while (true) {
            val free = available.get()
            if (free == 0) return prefix
            val grant = minOf(free, extra)
            if (!available.compareAndSet(free, free - grant)) continue
            if (reserved.compareAndSet(held, held + grant)) return prefix + grant
            // A concurrent close returned the previous reservation before this grant landed.
            available.addAndGet(grant)
            return prefix
        }
    }

    fun release() {
        val held = reserved.getAndSet(-1)
        if (held < 0) return
        if (held > 0) available.addAndGet(held)
        active.remove(this)
    }

    companion object {
        const val BASE = 256 * 1024
        val capacity = minOf(Runtime.getRuntime().maxMemory() / 8, 64L * 1024 * 1024).toInt()
        private val available = AtomicInteger(capacity)
        private val abandoned = ReferenceQueue<Any>()
        private val active = ConcurrentHashMap<CaptureBudget, Unit>()

        private fun reap() {
            while (true) {
                val reservation = abandoned.poll() as? CaptureBudget ?: return
                reservation.release()
            }
        }
    }
}
