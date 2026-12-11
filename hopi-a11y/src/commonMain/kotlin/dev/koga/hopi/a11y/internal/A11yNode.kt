package dev.koga.hopi.a11y.internal

/** A rectangle in screen pixels. */
internal data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun contains(other: Bounds): Boolean = left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom
}

/** What one node of the platform tree says, copied off the main thread's objects. */
internal data class NodeData(
    val className: String,
    val bounds: Bounds,
    val text: String? = null,
    val description: String? = null,
    val hint: String? = null,
    val clickable: Boolean = false,
    val focusable: Boolean = false,
    val editable: Boolean = false,
    val password: Boolean = false,
    val visible: Boolean = true,
    val important: Boolean = true,
    val scrollable: Boolean = false,
    /** Screen rectangles this node's `TouchDelegate` forwards touches from. */
    val touchRegions: List<Bounds> = emptyList(),
    /** The developer's id for the view, as a test looks it up (`package:id/name` on Android). Null when none is set. */
    val resourceId: String? = null,
)

/** A collected node. Nodes are listed in pre-order, so [parent] is always an earlier index. */
internal class A11yNode(
    val parent: Int,
    /** The position among the parent's children, as the platform orders them. */
    val childIndex: Int,
    val data: NodeData,
) {
    /** False when some of this node's subtree was not read (a limit, or a node that went away). */
    var complete: Boolean = true

    /** Whether `getLabeledBy()` found a node; null until asked, which only an input is. */
    var labeledBy: Boolean? = null

    /** Indexes of the nodes this one is to be read before or after, when the app says so; -1 when not. */
    var readBefore: Int = -1
    var readAfter: Int = -1
}
