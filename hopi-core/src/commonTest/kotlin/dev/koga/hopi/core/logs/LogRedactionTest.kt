package dev.koga.hopi.core.logs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class LogRedactionTest {
    private val redaction = LogRedaction()

    private fun assertRedacts(expected: String, line: String) = assertEquals(expected, redaction.redact(line), line)

    @Test
    fun theAnalyticsKeysAreRedactedWhateverTheCase() {
        for (key in listOf("api_key", "api_secret", "token", "password", "secret", "authorization")) {
            assertRedacts("$key=<redacted>", "$key=hunter2")
            assertRedacts("${key.uppercase()}: <redacted>", "${key.uppercase()}: hunter2")
        }
    }

    @Test
    fun queryStringsAndToStringOutputKeepWhatIsAroundTheValue() {
        assertRedacts("GET /v1?token=<redacted>&page=2", "GET /v1?token=abc123&page=2")
        assertRedacts("User(name=ana, password=<redacted>, age=3)", "User(name=ana, password=p@ss, age=3)")
        assertRedacts("{secret=<redacted>}", "{secret=s3cr3t}")
    }

    @Test
    fun jsonAndEscapedJsonStayWellFormed() {
        assertRedacts("""{"password":"<redacted>","user":"ana"}""", """{"password":"p \" w","user":"ana"}""")
        assertRedacts("""{"token": "<redacted>"}""", """{"token": "abc def"}""")
        assertRedacts("""body="{\"api_key\":\"<redacted>\"}"""", """body="{\"api_key\":\"k-123\"}"""")
        assertRedacts("""{"authorization":{"token":"<redacted>"}}""", """{"authorization":{"token":"abc"}}""")
        assertRedacts("""{"token":[<redacted>]}""", """{"token":["a","b"]}""")
    }

    @Test
    fun theSchemeStaysAndTheCredentialGoes() {
        assertRedacts("Authorization: Bearer <redacted>", "Authorization: Bearer abc.def-123")
        assertRedacts("authorization=Basic <redacted>", "authorization=Basic dXNlcjpwYXNz")
        assertRedacts("Authorization: Digest <redacted>", "Authorization: Digest username=\"a\", response=\"f00\"")
        assertRedacts("sending Bearer <redacted> now", "sending Bearer abcdefgh12345678 now")
        assertEquals("Bearer authentication failed", redaction.redact("Bearer authentication failed"))
    }

    @Test
    fun bareJsonWebTokensAreRedacted() {
        assertRedacts("jwt <redacted> expired", "jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl expired")
    }

    @Test
    fun linesWithoutACredentialAreTheSameString() {
        for (line in listOf("", "token", "tokens: 3", "if (token == null)", "Secret::class", "password=", "at Foo.kt:12")) {
            assertSame(line, redaction.redact(line), line)
        }
    }

    @Test
    fun theAppsOwnKeysAreRedactedAndUnsafeDisableTurnsAllOff() {
        assertEquals("pin=<redacted>", LogRedaction(listOf("pin")).redact("pin=1234"))
        assertEquals("pin=1234 password=x", LogRedaction(listOf("pin"), enabled = false).redact("pin=1234 password=x"))
    }
}
