package dev.koga.hopi.perf.internal

/**
 * How long a reading of the slow memory figures (RSS from `/proc/self/statm` and the two
 * `Debug.getRuntimeStat` values) is reused. A debug app runs the sampler in ART's interpreter, where
 * these reads are the costliest part of a memory tick, and RSS and the GC counters move slowly: a
 * reading up to 5 s old draws the same chart. It is a time, not a tick count, so a longer sampling
 * interval never makes the figures staler: at 5 s or more, every tick reads. Every tick still
 * records a sample with its own timestamp.
 */
internal const val SLOW_MEMORY_READ_PERIOD_MS = 5_000L

/**
 * Keeps the last value of a costly [read] and calls it again only when at least [periodMs] have
 * passed since the last read, so the ticks in between repeat the previous value. The first call
 * after creation or [reset] always reads. Sampler thread only.
 */
internal class RefreshEvery<T>(private val periodMs: Long, private val read: () -> T) {
    private var readAtMs = 0L
    private var value: T? = null
    private var hasValue = false

    init {
        require(periodMs >= 0)
    }

    /** [nowMs] is a monotonic clock in milliseconds, the sampler's `elapsedRealtime`. */
    fun next(nowMs: Long): T {
        if (!hasValue || nowMs - readAtMs >= periodMs) {
            value = read()
            hasValue = true
            readAtMs = nowMs
        }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    /** Forget the cached value: the next [next] reads. */
    fun reset() {
        hasValue = false
    }
}
