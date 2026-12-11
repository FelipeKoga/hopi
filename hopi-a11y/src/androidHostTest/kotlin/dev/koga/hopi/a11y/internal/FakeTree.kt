package dev.koga.hopi.a11y.internal

/** A node of a made-up platform tree; sizes are px at density 1, so px read as dp. */
internal class Fake(
    var data: NodeData,
    val children: List<Fake?> = emptyList(),
    val labelled: Boolean = false,
) {
    var before: Fake? = null
    var after: Fake? = null
}

internal fun node(
    left: Int = 0,
    top: Int = 0,
    width: Int = 100,
    height: Int = 100,
    className: String = "android.view.View",
    text: String? = null,
    description: String? = null,
    hint: String? = null,
    clickable: Boolean = false,
    focusable: Boolean = clickable,
    editable: Boolean = false,
    password: Boolean = false,
    visible: Boolean = true,
    important: Boolean = true,
    scrollable: Boolean = false,
    touchRegions: List<Bounds> = emptyList(),
    resourceId: String? = null,
    labelled: Boolean = false,
    children: List<Fake?> = emptyList(),
): Fake = Fake(
    NodeData(className, Bounds(left, top, left + width, top + height), text, description, hint, clickable, focusable, editable, password, visible, important, scrollable, touchRegions, resourceId),
    children,
    labelled,
)

/** Reads a [Fake] tree and counts the reads; every read takes [readNanos] of the fake clock. */
internal class FakeSource(private val readNanos: Long = 0) : NodeSource<Fake> {
    var now = 0L
    var reads = 0
    var labelReads = 0
    var hintReads = 0

    /** Every call that costs a node read. */
    val allReads: Int get() = reads + labelReads + hintReads

    override fun data(handle: Fake): NodeData = handle.data

    override fun childCount(handle: Fake): Int = handle.children.size

    override fun child(handle: Fake, index: Int): Fake? {
        reads++
        now += readNanos
        return handle.children[index]
    }

    override fun hasLabelNode(handle: Fake): Boolean {
        labelReads++
        now += readNanos
        return handle.labelled
    }

    override fun traversalBefore(handle: Fake): Fake? = hint(handle.before)

    override fun traversalAfter(handle: Fake): Fake? = hint(handle.after)

    /** As on the platform, an unset hint reads nothing. */
    private fun hint(target: Fake?): Fake? = target?.also {
        hintReads++
        now += readNanos
    }
}

internal fun walk(root: Fake): List<A11yNode> {
    val source = FakeSource()
    val walker = Walker(source, root, clock = { source.now })
    while (!walker.slice()) Unit
    return walker.nodes
}
