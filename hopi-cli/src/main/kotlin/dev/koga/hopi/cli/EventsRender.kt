package dev.koga.hopi.cli

import dev.koga.hopi.connect.RemoteAnalyticsEvent
import dev.koga.hopi.connect.RemoteAnalyticsStatus
import dev.koga.hopi.connect.visible
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The human lines of `hopi events` (docs/design/analytics-debugger.md, "CLI"). Values are shown in full, as the app kept them:
 * a credential value is already `"<redacted>"`. The `--json` form is the bridge's line as received, not this.
 */
internal object EventsRender {
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    private fun clock(epochMs: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime().format(CLOCK)

    /** `12  10:31:05.120  amplitude  purchase  params: plan="pro" count=3  extras: campaign="spring"`. */
    fun line(event: RemoteAnalyticsEvent, zone: ZoneId = ZoneId.systemDefault()): String = visible(
        buildString {
            append(event.seq).append("  ").append(clock(event.timeMs, zone))
            append("  ").append(event.provider).append("  ").append(event.name)
            append("  params: ").append(pairs(event.params))
            append("  extras: ").append(pairs(event.extras))
            if (event.partial) append("  (partial)")
        },
    )

    /** `hopi events get <seq>`: one event, with every param and extra on its own line. */
    fun detail(event: RemoteAnalyticsEvent, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        val lines = ArrayList<String>()
        lines += "event ${event.seq}  ${clock(event.timeMs, zone)}" + if (event.partial) "  (partial)" else ""
        lines += "  provider  ${event.provider}"
        lines += "  name      ${event.name}"
        section(lines, "params", event.params)
        section(lines, "extras", event.extras)
        return lines.map { visible(it) }
    }

    /** What the ring lost, for stderr (`--json`) or the end of a human list; null when nothing was lost. */
    fun notice(status: RemoteAnalyticsStatus): String? {
        val lines = ArrayList<String>()
        if (status.evicted > 0) {
            lines += "hopi: ${status.evicted} older ${noun(status.evicted)} left the ring (it keeps the newest ${status.limit})"
        }
        if (status.dropped > 0) {
            val stored = if (status.dropped == 1L) "it was" else "they were"
            lines += "hopi: ${status.dropped} ${noun(status.dropped)} dropped before $stored stored (the queue was full)"
        }
        return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun noun(count: Long): String = if (count == 1L) "event" else "events"

    /** `plan="pro" count=3`; `-` for none. Keys are written as the app sent them. */
    private fun pairs(map: JsonObject): String =
        if (map.isEmpty()) "-" else map.entries.joinToString(" ") { (key, value) -> "$key=$value" }

    private fun section(lines: MutableList<String>, title: String, map: JsonObject) {
        if (map.isEmpty()) {
            lines += "  $title  none"
            return
        }
        lines += "  $title"
        map.forEach { (key, value) -> lines += "    $key = $value" }
    }
}
