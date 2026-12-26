package dev.koga.hopi.core.analytics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AnalyticsRedactionTest {
    @Test
    fun credentialKeysMatchWithoutRegardToCaseOrSeparators() {
        for (key in listOf("api_key", "API_KEY", "apiKey", "Api-Key", "api_secret", "token", "Token", "password", "PASSWORD", "secret", "authorization", "Authorization")) {
            assertTrue(AnalyticsRedaction().isCredential(key), key)
        }
    }

    @Test
    fun otherKeysAreNotRedacted() {
        // A session ID is shown, and matching is on the whole key.
        for (key in listOf("session_id", "sessionId", "ga_session_id", "user_id", "device_id", "tokens", "token_count", "key")) {
            assertFalse(AnalyticsRedaction().isCredential(key), key)
        }
    }

    @Test
    fun theHttpBodyCredentialsAreRedactedToo() {
        for (key in listOf("access_token", "refreshToken", "id_token", "client_secret", "private_key", "Cookie", "otp")) {
            assertTrue(AnalyticsRedaction().isCredential(key), key)
        }
    }

    @Test
    fun configuredKeysCount() {
        assertTrue(AnalyticsRedaction(listOf("My_Key")).isCredential("myKey"))
    }

    @Test
    fun aConfiguredSessionIdIsRedacted() {
        val redaction = AnalyticsRedaction(listOf("Session_ID"))
        val out = redaction.redact(mapOf("session_id" to "s1", "nested" to listOf(mapOf("sessionId" to "s2"))))
        assertEquals("<redacted>", out["session_id"])
        assertEquals("<redacted>", ((out["nested"] as List<*>)[0] as Map<*, *>)["sessionId"])
    }

    @Test
    fun disabledRedactionShowsEverything() {
        val input = mapOf("token" to "t", "url" to "https://user:private@example.test?code=c", "note" to "Bearer opaque")
        assertEquals(input, AnalyticsRedaction(enabled = false).redact(input))
    }

    @Test
    fun stringsInMapsAndListsUseTheSameCredentialRulesAsHeadersAndUrls() {
        val input = mapOf(
            "url" to "https://user:private@example.test?client_ref=one&page=2#access_token=two",
            "items" to listOf(
                """{"password":{"nested":"private"},"session_id":"shown","plan":"pro"}""",
                mapOf("token_count" to 1, "note" to "Bearer opaque", "X_Api_Key" to "three"),
            ),
            "meta" to mapOf("x_auth_token" to "four", "clientRef" to "five", "session_id" to "shown"),
        )
        val out = AnalyticsRedaction(listOf("Client-Ref")).redact(input)
        assertEquals("https://<redacted>@example.test?client_ref=<redacted>&page=2#access_token=<redacted>", out["url"])
        val items = out["items"] as List<*>
        assertEquals("""{"password":"<redacted>","session_id":"shown","plan":"pro"}""", items.first())
        assertEquals(mapOf("token_count" to 1, "note" to "Bearer <redacted>", "X_Api_Key" to "<redacted>"), items.last())
        assertEquals(mapOf("x_auth_token" to "<redacted>", "clientRef" to "<redacted>", "session_id" to "shown"), out["meta"])
    }

    @Test
    fun theBridgeAndSummaryLogReceiveOnlySanitizedEventText() {
        val raw = AnalyticsEvent(
            1, 2, "Bearer hiddenProvider", "GET https://user:hiddenName@example.test",
            mapOf("page" to "https://example.test?code=hiddenCode", "token=hiddenKey" to "shown"),
            mapOf("payload" to """{"to\u006ben":"hiddenJson","ok":true}"""),
            false, 500,
        )
        val event = AnalyticsRedaction().redact(raw, appEvent = false)
        assertEquals("Bearer <redacted>", event.provider)
        assertEquals("GET https://<redacted>@example.test", event.name)
        assertEquals("shown", event.params["token=<redacted>"])
        for (line in listOf(AnalyticsJson.eventLine(event), AnalyticsJson.logLine(event, 4096))) {
            assertFalse("hidden" in line, line)
            assertTrue("shown" in line, line)
        }
        val disabled = AnalyticsRedaction(enabled = false)
        assertEquals(raw, disabled.redact(raw, appEvent = false))
        assertFalse("hidden" in AnalyticsJson.eventLine(disabled.redact(raw, appEvent = true)))
    }

    @Test
    fun partialCredentialsAreMaskedAndExpansionStaysWithinBothTextCaps() {
        val cut = "https://user:part"
        val raw = AnalyticsEvent(
            1, 2, "p", "n", mapOf("url" to cut, "json" to """{"token":"part""", "header" to "Cookie: sid=part; key=p"),
            emptyMap(), true, 500,
        )
        val event = AnalyticsRedaction().redact(raw, appEvent = false)
        assertEquals("https://<redacted>", event.params["url"])
        assertEquals("{\"token\":\"<redacted>\"", event.params["json"])
        assertEquals("Cookie: <redacted>", event.params["header"])
        assertTrue(event.partial)

        val params = (1..20).associate { "k$it" to "token=x ".repeat(300) }
        val before = AnalyticsEvent(1, 2, "p", "n", params, emptyMap(), false, 100_000)
        val after = AnalyticsRedaction().redact(before, appEvent = false)
        val chars = after.provider.length + after.name.length + after.params.entries.sumOf { it.key.length + (it.value as String).length }
        assertEquals(AnalyticsLimits.MAX_EVENT_CHARS, chars)
        assertTrue(after.params.values.all { (it as String).length <= AnalyticsLimits.MAX_STRING_CHARS })
        assertTrue(after.partial)
        assertTrue(after.approxBytes > before.approxBytes)
    }

    @Test
    fun redactsCredentialValuesAtTheTopLevel() {
        val out = AnalyticsRedaction().redact(mapOf("api_key" to "abc", "Password" to 1234, "plan" to "pro"))
        assertEquals("<redacted>", out["api_key"])
        assertEquals("<redacted>", out["Password"])
        assertEquals("pro", out["plan"])
    }

    @Test
    fun redactsNestedKeysInsideMapsAndLists() {
        val out = AnalyticsRedaction().redact(
            mapOf(
                "user" to mapOf("Authorization" to "Bearer x", "id" to "u1"),
                "items" to listOf(mapOf("nested" to mapOf("SECRET" to "s")), mapOf("ok" to true)),
            ),
        )
        val user = out["user"] as Map<*, *>
        assertEquals("<redacted>", user["Authorization"])
        assertEquals("u1", user["id"])
        val items = out["items"] as List<*>
        val nested = (items[0] as Map<*, *>)["nested"] as Map<*, *>
        assertEquals("<redacted>", nested["SECRET"])
        assertEquals(true, (items[1] as Map<*, *>)["ok"])
    }

    @Test
    fun keepsSessionIdShown() {
        val out = AnalyticsRedaction().redact(mapOf("session_id" to "sess-42"))
        assertEquals("sess-42", out["session_id"])
    }

    @Test
    fun doesNotMutateTheInputMap() {
        val input = mapOf("token" to "t", "x" to 1)
        AnalyticsRedaction().redact(input)
        assertEquals("t", input["token"])
    }
}
