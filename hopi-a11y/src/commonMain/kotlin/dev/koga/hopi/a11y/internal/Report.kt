package dev.koga.hopi.a11y.internal

import dev.koga.hopi.core.json.JsonWriter

/** What a finished walk is described by. */
internal class Walk(
    val nodes: List<A11yNode>,
    val truncated: String?,
    val unread: Int,
    val slices: Int,
    val busyNanos: Long,
    val longestSliceNanos: Long,
    val wallNanos: Long,
    val density: Float,
    val rtl: Boolean,
    val screen: String,
    /** An accessibility service was on. Compose publishes its reading order only then. */
    val screenReader: Boolean = false,
    /// Which windows were read: `activity-window` (Android: the focused Activity's window, dialogs and popups are not) or `all-windows` (iOS: every window of the scenes).
    val scope: String = "activity-window",
)

/** The JSON of `a11y.audit`, `a11y.tree` and the log line. A password field's text is never written. */
internal object Report {
    private const val AUDIT_TEXT = 100
    private const val TREE_TEXT = 200

    /** logcat cuts a line at about 4000 bytes. */
    private const val MAX_LOG_CHARS = 3_500

    fun audit(walk: Walk, findings: List<Finding>): String {
        val w = header(walk, "a11y")
        w.name("findings").beginArray()
        for (finding in findings) {
            val node = walk.nodes[finding.node]
            // `node` is the index in the same reply's tree: the viewer and an agent join the two on it.
            w.beginObject()
                .field("node", finding.node)
                .field("check", finding.check.wireName)
                .field("severity", finding.check.severity)
                .field("message", finding.message)
                .field("class", node.data.className)
            bounds(w, node.data.bounds)
            resourceId(w, node.data)
            texts(w, node.data, AUDIT_TEXT)
            w.field("path", path(walk.nodes, finding.node)).endObject()
        }
        return w.endArray().endObject().toString()
    }

    fun tree(walk: Walk): String {
        val w = header(walk, "a11yTree")
        val depth = IntArray(walk.nodes.size)
        w.name("tree").beginArray()
        for ((i, node) in walk.nodes.withIndex()) {
            if (node.parent >= 0) depth[i] = depth[node.parent] + 1
            val data = node.data
            w.beginObject().field("id", i).field("parent", node.parent).field("depth", depth[i]).field("class", data.className)
            bounds(w, data.bounds)
            resourceId(w, data)
            texts(w, data, TREE_TEXT)
            w.name("flags").beginArray()
            if (data.clickable) w.value("clickable")
            if (data.focusable) w.value("focusable")
            if (data.editable) w.value("editable")
            if (data.scrollable) w.value("scrollable")
            if (data.password) w.value("password")
            if (!data.visible) w.value("invisible")
            if (!data.important) w.value("notImportant")
            if (!node.complete) w.value("incomplete")
            w.endArray().endObject()
        }
        return w.endArray().endObject().toString()
    }

    /** One line per run, without screen text: counts, then as many findings as fit. */
    fun logLine(walk: Walk, findings: List<Finding>): String {
        val w = header(walk, "a11y")
        w.field("findingCount", findings.size)
        w.name("byCheck").beginObject()
        for (check in Check.entries) w.field(check.wireName, findings.count { it.check == check })
        w.endObject()
        w.name("findings").beginArray()
        var omitted = 0
        for (finding in findings) {
            if (w.out.length > MAX_LOG_CHARS) {
                omitted++
                continue
            }
            val node = walk.nodes[finding.node]
            w.beginObject().field("check", finding.check.wireName).field("class", node.data.className.substringAfterLast('.'))
            bounds(w, node.data.bounds)
            w.endObject()
        }
        w.endArray()
        if (omitted > 0) w.field("omitted", omitted)
        return w.endObject().toString()
    }

    private fun header(walk: Walk, type: String): JsonWriter {
        val w = JsonWriter().beginObject()
            .field("type", type)
            .field("status", "ok")
            .field("screen", walk.screen)
            .field("nodes", walk.nodes.size)
            .field("truncated", walk.truncated != null)
        walk.truncated?.let { w.field("truncatedBy", it) }
        if (walk.unread > 0) w.field("unread", walk.unread)
        w.field("ms", millis(walk.wallNanos))
        w.name("mainMs").value(walk.busyNanos / 100_000 / 10.0)
        w.field("slices", walk.slices)
        w.name("maxSliceMs").value(walk.longestSliceNanos / 100_000 / 10.0)
        w.name("density").value(walk.density.toDouble())
        w.field("rtl", walk.rtl)
        w.field("scope", walk.scope)
        w.field("screenReader", walk.screenReader)
        return w
    }

    private fun millis(nanos: Long): Long = nanos / 1_000_000

    private fun bounds(w: JsonWriter, bounds: Bounds) {
        w.name("bounds").beginArray().value(bounds.left).value(bounds.top).value(bounds.right).value(bounds.bottom).endArray()
    }

    /** Only written when the app set one, so a node without an id reads as before. */
    private fun resourceId(w: JsonWriter, data: NodeData) {
        data.resourceId?.let { w.field("resourceId", it) }
    }

    private fun texts(w: JsonWriter, data: NodeData, max: Int) {
        if (!data.password) data.text?.takeIf { it.isNotEmpty() }?.let { w.field("text", cut(it, max)) }
        data.description?.takeIf { it.isNotEmpty() }?.let { w.field("description", cut(it, max)) }
        data.hint?.takeIf { it.isNotEmpty() }?.let { w.field("hint", cut(it, max)) }
    }

    private fun cut(text: String, max: Int): String {
        if (text.length <= max) return text
        val end = if (text[max - 1].isHighSurrogate()) max - 1 else max
        return text.substring(0, end) + "…"
    }

    /** `FrameLayout/LinearLayout[0]/Button[2]`: simple class names and child positions from the root. */
    fun path(nodes: List<A11yNode>, index: Int): String {
        val parts = ArrayList<String>()
        var i = index
        while (i >= 0) {
            val node = nodes[i]
            val name = node.data.className.substringAfterLast('.')
            parts.add(if (node.parent < 0) name else "$name[${node.childIndex}]")
            i = node.parent
        }
        return parts.asReversed().joinToString("/")
    }
}
