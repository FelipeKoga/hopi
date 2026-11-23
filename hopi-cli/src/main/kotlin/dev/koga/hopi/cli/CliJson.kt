package dev.koga.hopi.cli

import dev.koga.hopi.core.json.JsonWriter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The `--json` lines the CLI rewrites before printing: fields that are null dropped, bodies cut to
 * `--max-body`, hang stacks cut to `--frames`. Written with core's [JsonWriter], so every string is
 * escaped as the bridge escapes it (control characters, U+2028 and U+2029 as `\u` escapes).
 */
internal object CliJson {
    fun write(element: JsonElement): String = JsonWriter().also { write(it, element) }.toString()

    private fun write(w: JsonWriter, element: JsonElement) {
        when (element) {
            is JsonObject -> {
                w.beginObject()
                for ((key, value) in element) {
                    w.name(key)
                    write(w, value)
                }
                w.endObject()
            }
            is JsonArray -> {
                w.beginArray()
                element.forEach { write(w, it) }
                w.endArray()
            }
            JsonNull -> w.nullValue()
            is JsonPrimitive -> if (element.isString) w.value(element.content) else w.rawValue(element.content)
        }
    }

    /** [obj] without its null fields, in nested objects too (arrays, such as headers, are kept as they are). */
    fun withoutNulls(obj: JsonObject): JsonObject = JsonObject(
        obj.filterValues { it != JsonNull }.mapValues { (_, value) -> if (value is JsonObject) withoutNulls(value) else value },
    )

    /**
     * A `get` detail with each body cut to [maxBody] bytes (0: no body at all, for --headers-only).
     * A cut text body keeps a valid UTF-8 prefix and gains `"cut":true` and `"shownBytes"`; a cut
     * binary body loses its base64 `data` (useless to read; `get --body` writes the bytes).
     */
    fun cutBodies(detail: JsonObject, maxBody: Long): JsonObject = JsonObject(
        detail.mapValues { (key, value) ->
            if ((key == "request" || key == "response") && value is JsonObject) {
                val body = value["body"] as? JsonObject
                if (body == null) value else JsonObject(value + ("body" to cutBody(body, maxBody)))
            } else {
                value
            }
        },
    )

    private fun cutBody(body: JsonObject, maxBody: Long): JsonObject {
        val text = (body["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val data = (body["data"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when {
            maxBody == 0L -> JsonObject(body - "text" - "data" + mapOf("cut" to JsonPrimitive(true), "shownBytes" to JsonPrimitive(0)))
            text != null -> {
                val shown = utf8Prefix(text, maxBody)
                if (shown.length == text.length) {
                    body
                } else {
                    JsonObject(body + mapOf("text" to JsonPrimitive(shown), "cut" to JsonPrimitive(true), "shownBytes" to JsonPrimitive(shown.encodeToByteArray().size)))
                }
            }
            data != null && data.length / 4 * 3 > maxBody ->
                JsonObject(body - "data" + mapOf("cut" to JsonPrimitive(true), "shownBytes" to JsonPrimitive(0)))
            else -> body
        }
    }

    /** The longest prefix of [text] whose UTF-8 encoding fits in [maxBytes], never splitting a code point. */
    fun utf8Prefix(text: String, maxBytes: Long): String {
        var bytes = 0L
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val chars = if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
            val size = when {
                chars == 2 -> 4
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                else -> 3
            }
            if (bytes + size > maxBytes) break
            bytes += size
            i += chars
        }
        return text.substring(0, i)
    }

    /** A hang event with each stack cut to [frames] frames, marked `"stacksCut":true` when one was. */
    fun cutStacks(event: JsonObject, frames: Int): JsonObject {
        val stacks = event["stacks"] as? JsonArray ?: return event
        var cut = false
        val shortened = JsonArray(
            stacks.map { stack ->
                if (stack is JsonArray && stack.size > frames) {
                    cut = true
                    JsonArray(stack.take(frames))
                } else {
                    stack
                }
            },
        )
        if (!cut) return event
        return JsonObject(event + mapOf("stacks" to shortened, "stacksCut" to JsonPrimitive(true)))
    }
}
