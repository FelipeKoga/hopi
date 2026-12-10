package dev.koga.hopi.connect

import dev.koga.hopi.api.HopiInternalApi

/**
 * The accessibility commands over one [BridgeClient] (docs/design/accessibility-audit.md,
 * "Bridge"). It needs a client whose [BridgeClient.handshake] ran with no pipelined request and
 * verified `hello`, and checks `hello.a11y` first: no `a11y.*` line is sent to an app that did not
 * say it has the audit.
 */
@HopiInternalApi
public class A11yClient(private val client: BridgeClient) {
    init {
        if (client.hello.json.bool("a11y") != true) throw CliException(ExitCode.UNSUPPORTED, A11Y_UNSUPPORTED)
    }

    /** `a11y.audit`: one `{"type":"a11y",…}` line with the findings on the screen in front. */
    public fun audit(): Reply = request("a11y.audit", "a11y")

    /** `a11y.tree`: one `{"type":"a11yTree",…}` line with every node read on the screen in front. */
    public fun tree(): Reply = request("a11y.tree", "a11yTree")

    private fun request(command: String, expected: String): Reply {
        client.readTimeout(REPLY_TIMEOUT_MS)
        client.send(BridgeClient.request(command).endObject().toString())
        val reply = client.reply()
        if (reply.type != expected) throw notReachable("the bridge sent ${reply.type?.let(::visible)} instead of $expected")
        return reply
    }

    private companion object {
        /** The app walks for at most 10 s and answers `LIMIT` after 15 s; wait past both. */
        const val REPLY_TIMEOUT_MS = 20_000
    }
}

private const val A11Y_UNSUPPORTED: String =
    "the app has no accessibility audit: add hopi-a11y to its debug build (Android only)"
