package dev.koga.hopi.cli

import dev.koga.hopi.connect.BridgeClient
import dev.koga.hopi.connect.bool
import dev.koga.hopi.connect.notReachable
import dev.koga.hopi.connect.str
import dev.koga.hopi.core.json.JsonWriter
import dev.koga.hopi.core.logs.logLevelFromWire
import dev.koga.hopi.logs.HopiLogLevel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

private const val WINDOW_MS = 300_000L
private const val REFERENCES = 5

/** One verified socket. Consume one page per ring without retaining raw replies or following a moving tail. */
internal fun diagnose(client: BridgeClient): String {
    val hello = client.hello.json
    val network = DiagnosticSource(false, hello)
    network.read(client)
    val logs = if (hello.bool("logs") == true) DiagnosticSource(true).also { it.read(client) } else null
    return diagnosticReport(network, logs)
}

private fun JsonObject.number(key: String): Long? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }

private enum class Finding(val key: String) {
    CLIENT("http4xx"), SERVER("http5xx"), TRANSPORT("transport"), PENDING("pending"), LOG("errorLog")
}

private data class Observation(
    val time: Long,
    val id: Long,
    val outcome: Finding?,
    val http: Finding? = null,
    val rule: Long? = null,
    val applied: String? = null,
)

internal class DiagnosticSource(private val log: Boolean, private var status: JsonObject? = null) {
    private val rows = mutableListOf<Observation>()
    private var scanned = 0
    val latest: Long? get() = rows.maxOfOrNull { it.time }

    fun read(client: BridgeClient) {
        val command = if (log) "logs.list" else "list"
        client.send(BridgeClient.request(command).field("since", 0).field("limit", MAX_LIMIT).endObject().toString())
        if (log) status = client.reply().also {
            if (it.type != "logs") throw notReachable("Missing log status")
        }.json
        while (true) {
            val reply = client.reply()
            if (reply.type == "end") return
            if (scanned == MAX_LIMIT) throw notReachable("Oversized page")
            add(reply.json)
        }
    }

    fun add(row: JsonObject) {
        scanned++
        val time = row.number(if (log) "time" else "startedAt") ?: return
        val id = row.number(if (log) "seq" else "id")?.takeIf { it > 0 } ?: return
        if (log) {
            if (row.str("type") != "log") return
            val level = logLevelFromWire(row.str("level") ?: return) ?: return
            val error = level == HopiLogLevel.ERROR || level == HopiLogLevel.FATAL
            rows += Observation(time, id, if (error) Finding.LOG else null)
        } else {
            if (row.str("type") != "transaction") return
            val state = row.str("state")
            val outcome = when (state) {
                "failed" -> Finding.TRANSPORT
                "pending" -> Finding.PENDING
                "complete" -> null
                else -> return
            }
            val code = row.number("code")
            if (state == "complete" && code == null) return
            val http = when (code) {
                in 400L..499L -> Finding.CLIENT
                in 500L..599L -> Finding.SERVER
                else -> null
            }
            val rule = row.number("rule")?.takeIf { it > 0 }
            rows += Observation(time, id, outcome, http, rule, rule?.let { row.knownRuleActions() })
        }
    }

    fun write(w: JsonWriter, start: Long) {
        val held = status?.number(if (log) "held" else "count")
        val dropped = status?.number("dropped")
        val evicted = if (log) status?.number("evicted") else null
        val skipped = scanned - rows.size
        val truncated = scanned == MAX_LIMIT || held != null && held > scanned
        val partial = truncated || skipped > 0 || held != scanned.toLong() || dropped != 0L || log && evicted != 0L
        val window = rows.filter { it.time >= start }.sortedWith(compareByDescending<Observation> { it.time }.thenByDescending { it.id })
        w.beginObject().field("coverage", if (partial) "partial" else "available")
            .field("scanned", scanned).field("skipped", skipped).field("inWindow", window.size)
            .field("truncated", truncated).field("dropped", dropped).field("evicted", evicted)
        fun finding(kind: Finding) {
            val matches = window.filter { it.outcome == kind || it.http == kind }
            w.name(kind.key).beginObject().field("count", matches.size)
            if (!log) w.field("ruleCount", matches.count { it.rule != null })
            w.field("referencesTruncated", matches.size > REFERENCES).name("references").beginArray()
            for (row in matches.take(REFERENCES)) {
                w.beginObject().field(if (log) "seq" else "id", row.id).field("time", row.time)
                row.rule?.let { w.field("rule", it) }
                row.applied?.let { w.field("applied", it) }
                w.endObject()
            }
            w.endArray().endObject()
        }
        if (log) {
            finding(Finding.LOG)
        } else {
            finding(Finding.CLIENT)
            finding(Finding.SERVER)
            finding(Finding.TRANSPORT)
            finding(Finding.PENDING)
        }
        w.endObject()
    }
}

internal fun diagnosticReport(network: DiagnosticSource, logs: DiagnosticSource?): String {
    val end = listOfNotNull(network.latest, logs?.latest).maxOrNull()
    val start = end?.let { (it - WINDOW_MS + 1).coerceAtLeast(0) }
    val w = JsonWriter().beginObject().field("type", "diagnose").field("version", 1)
        .field("fromMs", start).field("toMs", end).name("network")
    network.write(w, start ?: 0)
    w.name("logs")
    if (logs == null) w.beginObject().field("coverage", "unavailable").endObject()
    else logs.write(w, start ?: 0)
    return w.endObject().toString()
}
