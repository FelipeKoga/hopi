package dev.koga.hopi.cli

import dev.koga.hopi.connect.bool
import dev.koga.hopi.connect.long
import dev.koga.hopi.connect.notReachable
import dev.koga.hopi.connect.str
import dev.koga.hopi.core.body.prettyPrintJsonTo
import dev.koga.hopi.core.json.JsonWriter
import dev.koga.hopi.core.redact.Redactor
import java.io.Writer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

// A get moves both bodies. Skip oversized captures before requesting the detail.
private const val MAX_DETAIL_BYTES = 256 * 1024L
private val ERROR_CODE = Regex("[A-Za-z][A-Za-z0-9_-]{0,63}")
private val CREDENTIAL_PREFIX = Regex("^(?:[sr]k[-_]|gh[pousr]_|github_pat_|xox[baprs]-|Bearer[-_])", RegexOption.IGNORE_CASE)

private fun route(url: String): String {
    val path = url.substringBefore('?').substringBefore('#')
    // Redactor recognizes an authority after ://. A network-path reference omits the scheme.
    return if (path.startsWith("//")) Redactor.Default.url("http:$path").removePrefix("http:")
    else Redactor.Default.url(path)
}

/** Only requested fields plus markers that change the interpretation of a failure. */
internal fun errorRow(row: JsonObject, fields: List<String>, fetch: (Long) -> JsonObject?): String {
    val id = row.long("id") ?: throw notReachable("missing transaction ID")
    val rule = row.long("rule")?.takeIf { it > 0 }
    val state = row.str("state")
    val writer = JsonWriter().beginObject()
    for (name in fields) {
        when (name) {
            "id" -> writer.field(name, id)
            "method" -> writer.field(name, row.str("method"))
            "status" -> writer.field(name, row.long("code"))
            "state" -> writer.field(name, state)
            "url" -> {
                writer.field(name, row.str("url")?.let(::route))
                if (row.bool("urlTruncated") == true) writer.field("urlTruncated", true)
            }
            "response.error" -> writer.responseError(row, id, fetch)
            "rule" -> writer.field(name, rule)
        }
    }
    // A failed transport can have an HTTP status. A mock can look like a server error.
    if (state == "failed" && "state" !in fields) writer.field("state", state)
    if (rule != null) {
        if ("rule" !in fields) writer.field("rule", rule)
        row.knownRuleActions()?.let { writer.field("applied", it) }
    }
    return writer.endObject().toString()
}

private fun JsonWriter.responseError(row: JsonObject, id: Long, fetch: (Long) -> JsonObject?) {
    fun unavailable(reason: String) {
        name("error").nullValue()
        field("errorUnavailable", reason)
    }

    if (row.str("state") == "failed") return unavailable("transport")
    val request = row.long("reqHeld") ?: row.long("reqBytes") ?: 0
    val response = row.long("resHeld") ?: row.long("resBytes") ?: 0
    if (request !in 0..MAX_DETAIL_BYTES || response !in 0..(MAX_DETAIL_BYTES - request)) {
        return unavailable("tooLarge")
    }
    if (response < (row.long("resBytes") ?: 0)) return unavailable("incomplete")
    if (row.long("resBytes") == 0L) return unavailable("missing")

    val detail = fetch(id) ?: return unavailable("gone")
    if (detail.str("type") != "transaction" || detail.long("id") != id) {
        throw notReachable("unexpected detail in errors")
    }
    val body = (detail["response"] as? JsonObject)?.get("body") as? JsonObject ?: return unavailable("missing")
    if (body.bool("truncated") != false || body.str("skippedReason") != null) return unavailable("incomplete")
    if (body.str("encoding") != "utf8") return unavailable("unsupported")
    val text = body.str("text") ?: return unavailable("missing")
    if (text.length > MAX_DETAIL_BYTES) return unavailable("tooLarge")
    // Validate the entire input, including ignored members, with core's bounded JSON parser.
    // Tree parsing alone accepts bare literals and can exhaust the stack on deeply nested arrays.
    if (!prettyPrintJsonTo(text, Writer.nullWriter(), indent = "")) return unavailable("invalidJson")
    val code = try {
        (Json.parseToJsonElement(text) as? JsonObject)?.str("error")
    } catch (_: IllegalArgumentException) {
        // JSON exceptions can contain parts of the input. Never echo them.
        return unavailable("invalidJson")
    }
    if (code == null) return unavailable("missing")
    if (!ERROR_CODE.matches(code) || CREDENTIAL_PREFIX.containsMatchIn(code)) return unavailable("notCode")
    field("error", code)
}
