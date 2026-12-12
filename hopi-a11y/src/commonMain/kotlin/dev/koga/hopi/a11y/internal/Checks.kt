package dev.koga.hopi.a11y.internal

import kotlin.math.abs
import kotlin.math.floor

internal enum class Check(val wireName: String, val severity: String) {
    MissingLabel("missingLabel", "error"),
    TouchTarget("touchTarget", "warning"),
    UnlabeledInput("unlabeledInput", "error"),
    FocusOrder("focusOrder", "warning"),
}

internal class Finding(val check: Check, val node: Int, val message: String)

/** The four checks over a walked tree (docs/design/accessibility-audit.md). Plain data, any thread. */
internal object Checks {
    const val MIN_TARGET_DP: Int = 48
    const val ROW_TOLERANCE_DP: Int = 8

    fun run(
        nodes: List<A11yNode>,
        density: Float,
        rtl: Boolean,
        minTargetDp: Int = MIN_TARGET_DP,
        unit: String = "dp",
    ): List<Finding> {
        val children = List(nodes.size) { ArrayList<Int>() }
        for (i in 1 until nodes.size) children[nodes[i].parent].add(i)
        // A px below the exact size is rounding (48 dp at density 2.625 is 126 px), not a small target.
        val minTarget = floor(minTargetDp * density).toInt()
        val tolerance = (ROW_TOLERANCE_DP * density).toInt()
        val findings = ArrayList<Finding>()
        for ((i, node) in nodes.withIndex()) {
            val data = node.data
            if (data.visible && data.important) {
                if (data.editable) {
                    if (unlabeled(nodes, children, i)) {
                        findings.add(Finding(Check.UnlabeledInput, i, "input has no hint, content description or label"))
                    }
                } else if (data.clickable && node.complete && !named(data) && !labeledInside(nodes, children, i)) {
                    val kind = if (data.className.endsWith("ImageView") || data.className.endsWith("ImageButton")) "image" else "control"
                    findings.add(Finding(Check.MissingLabel, i, "clickable $kind has no text or content description"))
                }
                if (data.clickable) touchTarget(nodes, i, density, minTarget, minTargetDp, unit)?.let(findings::add)
            }
            // A node not read to its end may lack the siblings and hints that set the reading order.
            if (node.complete) focusOrder(nodes, children[i], rtl, tolerance, findings)
        }
        return findings
    }

    private fun named(data: NodeData): Boolean = !data.text.isNullOrBlank() || !data.description.isNullOrBlank()

    /** Text a screen reader would read as this node's own: its descendants that are not separate controls. */
    private fun labeledInside(nodes: List<A11yNode>, children: List<List<Int>>, index: Int): Boolean = children[index].any { child ->
        val data = nodes[child].data
        !data.focusable && !data.clickable && !data.editable && (named(data) || labeledInside(nodes, children, child))
    }

    private fun unlabeled(nodes: List<A11yNode>, children: List<List<Int>>, index: Int): Boolean {
        val node = nodes[index]
        val data = node.data
        if (!data.hint.isNullOrBlank() || !data.description.isNullOrBlank()) return false
        // Not known (the walk stopped first) is not a finding.
        if (node.labeledBy != false || !node.complete) return false
        // Compose puts a field's label in a child text node. The field's own text is what was typed.
        return !labeledInside(nodes, children, index)
    }

    private fun touchTarget(
        nodes: List<A11yNode>,
        index: Int,
        density: Float,
        minTarget: Int,
        minTargetDp: Int,
        unit: String,
    ): Finding? {
        val bounds = nodes[index].data.bounds
        // Zero size is not a measured control: on iOS SwiftUI publishes some nodes with no frame until VoiceOver runs.
        if (bounds.width <= 0 || bounds.height <= 0) return null
        var narrow = bounds.width < minTarget
        var short = bounds.height < minTarget
        if (!narrow && !short) return null
        var parent = nodes[index].parent
        while (parent >= 0) {
            val data = nodes[parent].data
            if (data.touchRegions.any { it.width >= minTarget && it.height >= minTarget && it.contains(bounds) }) return null
            // The platform clips bounds to a scrolling parent: a size cut at its edge says nothing.
            if (data.scrollable) {
                if (bounds.left <= data.bounds.left || bounds.right >= data.bounds.right) narrow = false
                if (bounds.top <= data.bounds.top || bounds.bottom >= data.bounds.bottom) short = false
            }
            parent = nodes[parent].parent
        }
        if (!narrow && !short) return null
        val size = "${dp(bounds.width, density)} x ${dp(bounds.height, density)} $unit"
        return Finding(Check.TouchTarget, index, "touch target is $size, below $minTargetDp x $minTargetDp $unit")
    }

    /** One decimal, without it when whole. */
    fun dp(px: Int, density: Float): String {
        val tenths = kotlin.math.round(px / density * 10).toInt()
        return if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${abs(tenths % 10)}"
    }

    /**
     * The siblings in the order a screen reader takes them: child order, moved where `traversalBefore`
     * and `traversalAfter` chains lead from one sibling to another. A cycle keeps the child order.
     */
    private fun readingOrder(nodes: List<A11yNode>, siblings: List<Int>): List<Int> {
        if (siblings.size < 2) return siblings
        val group = siblings.toHashSet()
        fun follow(start: Int, next: (A11yNode) -> Int): Int? {
            var i = next(nodes[start])
            var steps = 0
            while (i >= 0 && steps++ < nodes.size) {
                if (i in group) return i.takeIf { it != start }
                i = next(nodes[i])
            }
            return null
        }
        val later = HashMap<Int, MutableList<Int>>()
        val waiting = HashMap<Int, Int>()
        fun edge(first: Int, then: Int) {
            later.getOrPut(first) { ArrayList() }.add(then)
            waiting[then] = (waiting[then] ?: 0) + 1
        }
        for (i in siblings) {
            follow(i) { it.readBefore }?.let { edge(i, it) }
            follow(i) { it.readAfter }?.let { edge(it, i) }
        }
        if (later.isEmpty()) return siblings
        // Sibling indexes ascend with child order, so the smallest ready index is the next child.
        val ready = ArrayList<Int>()
        siblings.filterTo(ready) { it !in waiting }
        val order = ArrayList<Int>(siblings.size)
        while (ready.isNotEmpty()) {
            // The smallest ready index; the list is short (siblings of one node), so a scan is enough.
            var least = 0
            for (k in 1 until ready.size) if (ready[k] < ready[least]) least = k
            val i = ready.removeAt(least)
            order.add(i)
            for (then in later[i].orEmpty()) {
                val left = waiting.getValue(then) - 1
                waiting[then] = left
                if (left == 0) ready.add(then)
            }
        }
        return if (order.size == siblings.size) order else siblings
    }

    /** Neighbouring focusable siblings whose reading order runs against their order on screen. */
    private fun focusOrder(nodes: List<A11yNode>, siblings: List<Int>, rtl: Boolean, tolerance: Int, findings: MutableList<Finding>) {
        var previous = -1
        for (index in readingOrder(nodes, siblings)) {
            val data = nodes[index].data
            if (!data.focusable || !data.visible || !data.important) continue
            if (previous >= 0) {
                val before = nodes[previous].data.bounds
                val after = data.bounds
                // A title beside a taller button shares its row: their tops differ, their centres do not.
                val sameRow = abs(after.top - before.top) <= tolerance ||
                    abs(after.top + after.bottom - before.top - before.bottom) <= 2 * tolerance
                val backwards = when {
                    !sameRow -> after.top < before.top
                    rtl -> after.right > before.right
                    else -> after.left < before.left
                }
                if (backwards) {
                    val where = if (!sameRow) "above" else if (rtl) "to the right of" else "to the left of"
                    findings.add(Finding(Check.FocusOrder, index, "focused after the control it sits $where"))
                }
            }
            previous = index
        }
    }
}
