package dev.koga.hopi.cli

import dev.koga.hopi.connect.RemoteLogEntry
import dev.koga.hopi.connect.RemoteLogsStatus
import dev.koga.hopi.connect.visible
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The human lines of `hopi logs` (docs/design/logs-viewer.md, "CLI"). Control characters are shown
 * escaped, so a log line cannot drive the terminal. The `--json` form is the bridge's line as
 * received, not this.
 */
internal object LogsRender {
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    private fun clock(epochMs: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime().format(CLOCK)

    private fun letter(level: String): String = level.take(1).uppercase()

    /** `12  10:31:05.120  W  OkHttp  message`; a message's further lines are indented under it. */
    fun line(entry: RemoteLogEntry, zone: ZoneId = ZoneId.systemDefault()): String {
        val head = visible("${entry.seq}  ${clock(entry.timeMs, zone)}  ${letter(entry.level)}  ${entry.tag}  ")
        val body = messageLines(entry).joinToString("\n    ")
        return head + body + if (entry.truncated) "  (truncated)" else ""
    }

    /** `hopi logs get <seq>`: every field, then the message as it is. */
    fun detail(entry: RemoteLogEntry, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        val lines = ArrayList<String>()
        lines += "log ${entry.seq}  ${clock(entry.timeMs, zone)}" + if (entry.truncated) "  (truncated)" else ""
        lines += visible("  level    ${entry.level}")
        lines += visible("  tag      ${entry.tag}")
        lines += visible("  source   ${entry.source}") + (entry.tid?.let { "  thread $it" } ?: "")
        lines += "  message"
        messageLines(entry).forEach { lines += "    $it" }
        return lines
    }

    /** The message's lines, without the trailing ones a stack trace ends with; a tab is not an escape worth showing. */
    private fun messageLines(entry: RemoteLogEntry): List<String> =
        entry.message.trimEnd().split('\n').map { visible(it.replace("\t", "    ")) }

    /** True when [text], any case, is in the entry's tag or message (`--grep`). */
    fun matches(entry: RemoteLogEntry, text: String): Boolean =
        entry.tag.contains(text, ignoreCase = true) || entry.message.contains(text, ignoreCase = true)

    /** What the ring lost, for stderr (`--json`) or the end of a human list; null when nothing was lost. */
    fun notice(status: RemoteLogsStatus): String? {
        val lines = ArrayList<String>()
        if (status.evicted > 0) {
            lines += "hopi: ${status.evicted} older ${noun(status.evicted)} left the ring (it keeps at most ${status.limit})"
        }
        if (status.dropped > 0) {
            lines += "hopi: ${status.dropped} ${noun(status.dropped)} dropped before being stored (the queue was full)"
        }
        return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    fun gap(skipped: Long): String = "hopi: $skipped ${noun(skipped)} left the ring before this client read them"

    private fun noun(count: Long): String = if (count == 1L) "line" else "lines"
}
