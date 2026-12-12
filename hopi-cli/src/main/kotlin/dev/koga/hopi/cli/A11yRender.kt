package dev.koga.hopi.cli

import dev.koga.hopi.connect.bool
import dev.koga.hopi.connect.long
import dev.koga.hopi.connect.str
import dev.koga.hopi.connect.visible
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `hopi a11y` and `hopi a11y tree` as text; `--json` prints the bridge's line instead. */
internal object A11yRender {
    fun audit(reply: JsonObject): List<String> {
        val findings = objects(reply["findings"])
        val lines = ArrayList<String>()
        lines += "${screen(reply)}: ${count(findings.size, "finding")} in ${walk(reply)}"
        lines += partial(reply)
        lines += voiceOverNote(reply)
        // Android only: the iOS walk has its own note (voiceOverNote).
        if (reply.str("scope") != "all-windows" && reply.bool("screenReader") == false &&
            findings.any { it.str("check") == "focusOrder" }
        ) {
            lines += "note: no screen reader is on, and Compose sets its reading order only while one is:" +
                " check Compose focus order warnings with TalkBack on"
        }
        for (finding in findings) {
            lines += listOf(
                finding.str("severity").orEmpty().padEnd(7),
                checkName(finding.str("check")).padEnd(15),
                simple(finding.str("class")),
                bounds(finding["bounds"]),
            ).joinToString("  ") { visible(it) }
            lines += "    ${visible(finding.str("message").orEmpty())}${label(finding)}"
            // The node number is its id in `hopi a11y tree`, so a finding can be found there.
            lines += "    at ${visible(finding.str("path").orEmpty())} (node ${finding.long("node") ?: "?"})"
        }
        return lines
    }

    fun tree(reply: JsonObject): List<String> {
        val lines = ArrayList<String>()
        lines += "${screen(reply)}: ${walk(reply)}"
        lines += partial(reply)
        lines += voiceOverNote(reply)
        for (node in objects(reply["tree"])) {
            val depth = (node.long("depth") ?: 0).coerceIn(0, MAX_INDENT)
            val flags = (node["flags"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
            lines += "  ".repeat(depth.toInt()) + visible(
                buildString {
                    append(simple(node.str("class")))
                    append(label(node))
                    if (flags.isNotEmpty()) append(' ').append(flags.joinToString(" "))
                    append(' ').append(bounds(node["bounds"]))
                    append(" node ").append(node.long("id") ?: "?")
                },
            )
        }
        return lines
    }

    private fun screen(reply: JsonObject): String = visible(reply.str("screen").orEmpty())

    private fun walk(reply: JsonObject): String {
        val main = (reply["mainMs"] as? JsonPrimitive)?.content
        return "${count((reply.long("nodes") ?: 0).toInt(), "node")} (${reply.long("ms") ?: 0} ms" +
            (main?.let { ", ${visible(it)} ms on the main thread" } ?: "") + ")"
    }

    /**
     * iOS only: SwiftUI publishes its nodes, some with no frame, only while VoiceOver runs. Without it the walk
     * is a partial tree, so the reply says so instead of looking like the whole screen.
     */
    private fun voiceOverNote(reply: JsonObject): List<String> =
        if (reply.str("scope") == "all-windows" && reply.bool("screenReader") == false) {
            listOf("note: VoiceOver is off: SwiftUI may publish only some nodes, so this may not be the whole screen." +
                " Turn VoiceOver on and read again.")
        } else {
            emptyList()
        }

    /** A walk that stopped early or lost nodes is never shown as a whole screen: one line for each. */
    private fun partial(reply: JsonObject): List<String> = listOfNotNull(truncation(reply), unread(reply))

    /** Nodes can go away mid-walk with no limit reached, so this does not depend on `truncated`. */
    private fun unread(reply: JsonObject): String? {
        val count = reply.long("unread")?.takeIf { it > 0 } ?: return null
        return "unread: at least $count more not read because the screen changed, so this is not the whole screen"
    }

    private fun truncation(reply: JsonObject): String? {
        if (reply.bool("truncated") != true) return null
        val limit = when (reply.str("truncatedBy")) {
            "nodes" -> "the node limit"
            "time" -> "the time limit"
            else -> "a limit"
        }
        return "truncated: the walk stopped at $limit, so this is not the whole screen"
    }

    private fun checkName(wire: String?): String = when (wire) {
        "missingLabel" -> "missing label"
        "touchTarget" -> "touch target"
        "unlabeledInput" -> "unlabeled input"
        "focusOrder" -> "focus order"
        else -> wire.orEmpty()
    }

    /** The node's text, content description, hint and view id, each when it has one. */
    private fun label(node: JsonObject): String = buildString {
        node.str("text")?.let { append(" \"").append(visible(it)).append('"') }
        node.str("description")?.let { append(" description=\"").append(visible(it)).append('"') }
        node.str("hint")?.let { append(" hint=\"").append(visible(it)).append('"') }
        node.str("resourceId")?.let { append(" id=").append(visible(it)) }
    }

    private fun simple(className: String?): String = className.orEmpty().substringAfterLast('.')

    private fun bounds(element: Any?): String {
        val values = (element as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: return "[]"
        return values.joinToString(",", "[", "]")
    }

    private fun objects(element: Any?): List<JsonObject> = (element as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

    private fun count(n: Int, what: String): String = "$n $what${if (n == 1) "" else "s"}"

    private const val MAX_INDENT = 60L
}
