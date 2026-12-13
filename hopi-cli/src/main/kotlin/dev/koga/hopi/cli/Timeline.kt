package dev.koga.hopi.cli

import dev.koga.hopi.connect.long
import dev.koga.hopi.connect.str
import dev.koga.hopi.connect.usageError
import dev.koga.hopi.connect.visible
import dev.koga.hopi.core.json.JsonWriter
import kotlinx.serialization.json.JsonObject

internal fun timelineSources(raw: String?): Set<TimelineSource> =
    raw?.split(',')?.mapTo(linkedSetOf()) { name ->
        TimelineSource.entries.firstOrNull { it.label == name }
            ?: throw usageError("--source expects a comma-separated list of log,network,analytics")
    } ?: TimelineSource.entries.toSet()

internal enum class TimelineSource(val label: String, val rank: Int, val capability: String?, val type: String) {
    LOG("log", 0, "logs", "log"),
    NETWORK("network", 1, null, "transaction"),
    ANALYTICS("analytics", 2, "analytics", "event"),
    ;

    fun item(row: JsonObject, query: String): TimelineItem? {
        if (row.str("type") != type) return null
        val time = row.long(if (this == NETWORK) "startedAt" else "time") ?: return null
        val id = row.long(if (this == NETWORK) "id" else "seq") ?: return null
        // Never forward the wire object: even a summary can include a URL or arbitrary app data.
        val summary = when (this) {
            LOG -> row.str("level")
            NETWORK -> listOfNotNull(row.str("method"), row.long("code")).joinToString(" ")
            ANALYTICS -> listOfNotNull(row.str("provider"), row.str("name")).joinToString(" ")
        }
        // Search the output projection only. A match on hidden content would disclose its presence.
        val item = TimelineItem(time, this, id, summary.orEmpty())
        return item.takeIf { query.isEmpty() || it.summary.contains(query, ignoreCase = true) }
    }
}

internal data class TimelineItem(val time: Long, val source: TimelineSource, val id: Long, val summary: String) {
    fun render(json: Boolean): String = if (json) {
        JsonWriter().beginObject().field("time", time).field("source", source.label)
            .field("id", id).field("summary", summary).endObject().toString()
    } else {
        "$time  ${source.label} #$id  ${visible(summary)}"
    }

    companion object {
        val order = compareBy<TimelineItem>({ it.time }, { it.source.rank }, { it.id })
    }
}
