package dev.koga.hopi.connect

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.json.JsonWriter

/**
 * The analytics commands over one [BridgeClient] (`events.*`, docs/design/analytics-debugger.md,
 * "Bridge"). Like [PerfClient], it checks `hello.analytics` first: no `events.*` line is sent to an
 * app that did not say it has analytics, nor before its `hello` was verified.
 */
@HopiInternalApi
public class EventsClient(private val client: BridgeClient) {
    init {
        if (client.hello.json.bool("analytics") != true) throw CliException(ExitCode.UNSUPPORTED, ANALYTICS_UNSUPPORTED)
    }

    /**
     * `events.list`: the status line first (see [RemoteAnalyticsStatus]), then the events above
     * [since] in order, at most [limit] of them, read up to the `end`. The bridge keeps the oldest
     * matches; a caller that wants the newest asks with a [limit] that covers the ring.
     */
    public fun list(since: Long = 0, limit: Int, provider: String? = null, name: String? = null): List<Reply> {
        client.send(filters(BridgeClient.request("events.list").field("since", since).field("limit", limit.toLong()), provider, name).endObject().toString())
        val lines = ArrayList<Reply>()
        while (true) {
            val reply = client.reply()
            if (reply.type == "end") return lines
            lines += reply
        }
    }

    /**
     * `events.tail`: the events above [since] that match, then live ones until disconnect, read with
     * [next]. Nothing else may be sent on this client afterwards.
     */
    public fun tail(since: Long = 0, provider: String? = null, name: String? = null) {
        client.send(filters(BridgeClient.request("events.tail").field("since", since), provider, name).endObject().toString())
        client.waitForever()
    }

    /** The next line of a [tail]; its end fails with [closedMessage]. */
    public fun next(closedMessage: String): Reply = client.reply(closedMessage)

    /** One event with every param and extra; a missing one is a [CliException] with [ExitCode.NOT_FOUND]. */
    public fun get(seq: Long): Reply = request(BridgeClient.request("events.get").field("seq", seq).endObject().toString(), "event")

    /** `events.clear`: drops every held event; returns the `ok` reply, which carries `cleared`. */
    public fun clear(): Reply = request(BridgeClient.request("events.clear").endObject().toString(), "ok")

    private fun request(line: String, type: String): Reply {
        client.send(line)
        val reply = client.reply()
        if (reply.type != type) throw notReachable("unexpected reply from the bridge: ${reply.type?.let(::visible)}")
        return reply
    }

    public companion object {
        public const val ANALYTICS_UNSUPPORTED: String =
            "analytics is absent from this app (no hopi-analytics in this build, analytics left out of Hopi's start, or an older Hopi)"

        /** Adds the optional `provider` and `name` filters: an event must match every one given. */
        private fun filters(writer: JsonWriter, provider: String?, name: String?): JsonWriter {
            provider?.let { writer.field("provider", it) }
            name?.let { writer.field("name", it) }
            return writer
        }
    }
}
