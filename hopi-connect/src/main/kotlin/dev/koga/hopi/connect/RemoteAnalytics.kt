package dev.koga.hopi.connect

import dev.koga.hopi.api.HopiInternalApi
import kotlinx.serialization.json.JsonObject

/** The `{"type":"analytics",…}` line that starts an `events.list`: what the ring holds and what it lost. */
@HopiInternalApi
public class RemoteAnalyticsStatus(
    public val held: Int,
    /** Events the ring pushed out to keep its size: older than the ones it still holds. */
    public val evicted: Long,
    /** Events the queue refused before they reached the store (its item or byte cap was full). */
    public val dropped: Long,
    /** The ring's size: how many events it keeps. */
    public val limit: Long,
) {
    public companion object {
        public fun decode(json: JsonObject): RemoteAnalyticsStatus? {
            if (json.str("type") != "analytics") return null
            return RemoteAnalyticsStatus(
                held = json.long("held")?.toInt() ?: return null,
                evicted = json.long("evicted") ?: 0,
                dropped = json.long("dropped") ?: 0,
                limit = json.long("limit") ?: 0,
            )
        }
    }
}

/**
 * A `{"type":"event",…}` line: one tracked event with its values as the app kept them (redacted
 * where a credential key was). [params] and [extras] are shown in full; nothing is validated.
 */
@HopiInternalApi
public class RemoteAnalyticsEvent(
    public val seq: Long,
    /** Epoch ms. */
    public val timeMs: Long,
    public val provider: String,
    public val name: String,
    public val params: JsonObject,
    public val extras: JsonObject,
    /** The app cut the event to its size caps: some values are missing or shortened. */
    public val partial: Boolean,
) {
    public companion object {
        public fun decode(json: JsonObject): RemoteAnalyticsEvent? {
            if (json.str("type") != "event") return null
            return RemoteAnalyticsEvent(
                seq = json.long("seq") ?: return null,
                timeMs = json.long("time") ?: return null,
                provider = json.str("provider") ?: return null,
                name = json.str("name") ?: return null,
                params = json["params"] as? JsonObject ?: JsonObject(emptyMap()),
                extras = json["extras"] as? JsonObject ?: JsonObject(emptyMap()),
                partial = json.bool("partial") == true,
            )
        }
    }
}
