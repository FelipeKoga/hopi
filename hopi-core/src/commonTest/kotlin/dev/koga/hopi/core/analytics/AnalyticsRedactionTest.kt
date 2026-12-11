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
        val input = mapOf("token" to "t")
        assertEquals(input, AnalyticsRedaction(enabled = false).redact(input))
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
