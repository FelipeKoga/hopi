package dev.koga.hopi.connect

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.json.JsonWriter

/**
 * The log commands over one [BridgeClient] (`logs.*`, docs/design/logs-viewer.md, "Bridge"). Like
 * [EventsClient], it checks `hello.logs` first: no `logs.*` line is sent to an app that did not say
 * it has the log viewer, nor before its `hello` was verified.
 */
@HopiInternalApi
public class LogsClient(private val client: BridgeClient) {
    init {
        if (client.hello.json.bool("logs") != true) throw CliException(ExitCode.UNSUPPORTED, LOGS_UNSUPPORTED)
    }

    /**
     * `logs.list`: the status line first (see [RemoteLogsStatus]), then the entries above [since] in
     * order, at most [limit] of them, read up to the `end`. The bridge keeps the oldest matches; a
     * caller that wants the newest asks with a [limit] that covers the ring.
     */
    public fun list(since: Long = 0, limit: Int, level: String? = null, tag: String? = null): List<Reply> {
        client.send(filters(BridgeClient.request("logs.list").field("since", since).field("limit", limit.toLong()), level, tag).endObject().toString())
        val lines = ArrayList<Reply>()
        while (true) {
            val reply = client.reply()
            if (reply.type == "end") return lines
            lines += reply
        }
    }

    /**
     * `logs.tail`: the entries above [since] that match, then live ones until disconnect, read with
     * [next]. A `gap` line says how many entries left the ring before this client read them.
     * Nothing else may be sent on this client afterwards.
     */
    public fun tail(since: Long = 0, level: String? = null, tag: String? = null) {
        client.send(filters(BridgeClient.request("logs.tail").field("since", since), level, tag).endObject().toString())
        client.waitForever()
    }

    /** The next line of a [tail]; its end fails with [closedMessage]. */
    public fun next(closedMessage: String): Reply = client.reply(closedMessage)

    /** One entry; a missing one is a [CliException] with [ExitCode.NOT_FOUND]. */
    public fun get(seq: Long): Reply = request(BridgeClient.request("logs.get").field("seq", seq).endObject().toString(), "log")

    /** `logs.clear`: drops every held entry; returns the `ok` reply, which carries `cleared`. */
    public fun clear(): Reply = request(BridgeClient.request("logs.clear").endObject().toString(), "ok")

    private fun request(line: String, type: String): Reply {
        client.send(line)
        val reply = client.reply()
        if (reply.type != type) throw notReachable("unexpected reply from the bridge: ${reply.type?.let(::visible)}")
        return reply
    }

    public companion object {
        public const val LOGS_UNSUPPORTED: String =
            "logs are absent from this app (no hopi-logs in this build, logs left out of Hopi's start, or an older Hopi)"

        /** Adds the optional lowest `level` and exact `tag`: an entry must match every one given. */
        private fun filters(writer: JsonWriter, level: String?, tag: String?): JsonWriter {
            level?.let { writer.field("level", it) }
            tag?.let { writer.field("tag", it) }
            return writer
        }
    }
}
