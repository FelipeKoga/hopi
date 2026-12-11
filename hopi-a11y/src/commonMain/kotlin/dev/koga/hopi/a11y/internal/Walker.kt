package dev.koga.hopi.a11y.internal

import kotlin.time.TimeSource

/**
 * The platform tree, as the walk reads it. [child], [hasLabelNode], [traversalBefore] and
 * [traversalAfter] each read at most one node. Handles of the same node are equal.
 */
internal interface NodeSource<H : Any> {
    fun data(handle: H): NodeData

    fun childCount(handle: H): Int

    /** Null when the node is gone: the screen changed while it was walked. */
    fun child(handle: H, index: Int): H?

    /** Whether another node labels this one (`getLabeledBy()`). */
    fun hasLabelNode(handle: H): Boolean

    /** The node a screen reader is told to read this one before (`getTraversalBefore()`). */
    fun traversalBefore(handle: H): H?

    /** The node a screen reader is told to read this one after (`getTraversalAfter()`). */
    fun traversalAfter(handle: H): H?
}

/** The clock the walk reads: monotonic, on every platform. */
private val monotonicOrigin = TimeSource.Monotonic.markNow()

internal fun monotonicNanos(): Long = monotonicOrigin.elapsedNow().inWholeNanoseconds

internal object Limits {
    const val SLICE_NANOS: Long = 4_000_000
    const val MAX_NODES: Int = 2_000

    /**
     * Two seconds, not ten: on a device one node read costs about 13 ms, so a long screen would hold the main
     * thread for ~40% of the walk. A short walk that says it is partial is better than a long one that janks.
     */
    const val WALL_NANOS: Long = 2_000_000_000

    /** Never pause less than a 60 Hz frame. */
    const val MIN_PAUSE_NANOS: Long = 16_000_000

    /** Pause at least as long as the slice before it, so the walk takes at most about half the main thread. */
    const val PAUSE_PER_SLICE: Int = 2
}

/**
 * A pre-order walk cut into slices: [slice] reads nodes until [sliceNanos] passed, then returns so
 * the main thread can draw. The clock is checked after every node read, so a slice overshoots by at
 * most one read. The walk stops at [maxNodes] nodes or [wallNanos] after it began, and then says why
 * in [truncated].
 */
internal class Walker<H : Any>(
    private val source: NodeSource<H>,
    root: H,
    private val sliceNanos: Long = Limits.SLICE_NANOS,
    private val maxNodes: Int = Limits.MAX_NODES,
    private val wallNanos: Long = Limits.WALL_NANOS,
    private val clock: () -> Long = ::monotonicNanos,
) {
    private class Frame<H>(val handle: H, val index: Int, val count: Int) {
        var next = 0
    }

    private enum class Ask { Label, Before, After }

    private class Query<H>(val ask: Ask, val index: Int, val handle: H)

    /** [index] is read before [target], or after it with [after]. */
    private class Hint<H>(val index: Int, val target: H, val after: Boolean)

    val nodes: ArrayList<A11yNode> = ArrayList()

    /** `nodes` or `time` when a limit ended the walk early. */
    var truncated: String? = null
        private set

    /** Children the platform no longer had when asked. */
    var unread: Int = 0
        private set

    var slices: Int = 0
        private set
    /** How long the last slice ran on the main thread, overshoot included. */
    var lastSliceNanos: Long = 0
        private set
    var busyNanos: Long = 0
        private set
    var longestSliceNanos: Long = 0
        private set

    var done: Boolean = false
        private set

    private val started = clock()
    private val stack = ArrayList<Frame<H>>()

    /** Reads a node still owes, one per step. */
    private val queries = ArrayDeque<Query<H>>()
    private val indexes = HashMap<H, Int>()
    private val hints = ArrayList<Hint<H>>()
    private val pendingRoot: H = root

    /**
     * Runs one slice; true when the walk is over. [sliceStart] is earlier than now when the caller
     * already spent main thread time for this slice, such as on reading the root.
     */
    fun slice(sliceStart: Long = clock()): Boolean {
        if (done) return true
        slices++
        if (nodes.isEmpty()) add(pendingRoot, parent = -1, childIndex = 0)
        while (!done) {
            step()
            if (clock() - sliceStart >= sliceNanos) break
        }
        if (done) resolveHints()
        val spent = clock() - sliceStart
        lastSliceNanos = spent
        busyNanos += spent
        if (spent > longestSliceNanos) longestSliceNanos = spent
        return done
    }

    /**
     * How long the caller waits before the next slice: at least one frame, and at least [Limits.PAUSE_PER_SLICE]
     * times the last slice, so a slow device gets room to draw between slices.
     */
    fun pauseNanos(): Long = maxOf(Limits.MIN_PAUSE_NANOS, Limits.PAUSE_PER_SLICE * lastSliceNanos)

    /** At most one node read. */
    private fun step() {
        val query = queries.firstOrNull()
        val frame = stack.lastOrNull()
        if (query == null && frame == null) {
            done = true
            return
        }
        if (query == null && frame != null && frame.next >= frame.count) {
            stack.removeAt(stack.lastIndex)
            return
        }
        if (clock() - started >= wallNanos) return cut("time")
        if (query != null) {
            queries.removeFirst()
            when (query.ask) {
                Ask.Label -> nodes[query.index].labeledBy = source.hasLabelNode(query.handle)
                Ask.Before -> source.traversalBefore(query.handle)?.let { hints.add(Hint(query.index, it, after = false)) }
                Ask.After -> source.traversalAfter(query.handle)?.let { hints.add(Hint(query.index, it, after = true)) }
            }
            return
        }
        frame!!
        if (nodes.size >= maxNodes) return cut("nodes")
        val childIndex = frame.next++
        val child = source.child(frame.handle, childIndex)
        if (child == null) {
            unread++
            for (open in stack) nodes[open.index].complete = false
            return
        }
        add(child, frame.index, childIndex)
    }

    /** A hint may point at a node read later, so indexes are looked up at the end. */
    private fun resolveHints() {
        for (hint in hints) {
            val target = indexes[hint.target] ?: continue
            if (hint.after) nodes[hint.index].readAfter = target else nodes[hint.index].readBefore = target
        }
        hints.clear()
    }

    private fun add(handle: H, parent: Int, childIndex: Int) {
        val data = source.data(handle)
        val index = nodes.size
        nodes.add(A11yNode(parent, childIndex, data))
        indexes[handle] = index
        stack.add(Frame(handle, index, source.childCount(handle)))
        // Only an input with neither hint nor description needs the extra read.
        if (data.editable && data.hint.isNullOrBlank() && data.description.isNullOrBlank()) queries.add(Query(Ask.Label, index, handle))
        if (data.visible && data.important) {
            queries.add(Query(Ask.Before, index, handle))
            queries.add(Query(Ask.After, index, handle))
        }
    }

    private fun cut(reason: String) {
        truncated = reason
        for (open in stack) nodes[open.index].complete = false
        stack.clear()
        queries.clear()
        done = true
    }
}
