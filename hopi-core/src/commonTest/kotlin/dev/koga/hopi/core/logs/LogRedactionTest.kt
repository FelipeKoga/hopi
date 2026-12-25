package dev.koga.hopi.core.logs

import dev.koga.hopi.core.redact.Redactor
import dev.koga.hopi.logs.HopiLogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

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
    fun assignmentsKeepTheNextFieldWhenTheBoundaryIsClear() {
        val configured = LogRedaction(listOf("email"))
        assertEquals(
            "User(id=42, email=<redacted>, plan=PRO) in 120ms",
            configured.redact("User(id=42, email=a@b.com, plan=PRO) in 120ms"),
        )
        assertRedacts("apiKey=<redacted> status=500", "apiKey=abc status=500")
        assertRedacts("apiKey=<redacted> token=<redacted>", "apiKey=abc token=opaque")
    }

    @Test
    fun ambiguousAssignmentsKeepTheHeaderAndMultiWordProtections() {
        assertRedacts("apiKey=<redacted>", "apiKey=one two status=500")
        assertRedacts("apiKey=Digest <redacted>", "apiKey=Digest response=opaque")
        assertRedacts("Api-Key=<redacted>", "Api-Key=abc next=opaque")
        assertRedacts("Cookie=<redacted>", "Cookie=sid=one other=two")
        assertRedacts("Authorization=Digest <redacted>", "Authorization=Digest response=opaque")
        val configured = LogRedaction(listOf("email", "X-Partner-Ref"))
        assertEquals("X-Partner-Ref=<redacted>", configured.redact("X-Partner-Ref=one next=two"))
        assertEquals("User(email=<redacted>", configured.redact("User(email=first last, plan=PRO)"))
        assertEquals("email: <redacted>", configured.redact("email: part one, next=two"))
    }

    @Test
    fun jsonAndEscapedJsonStayWellFormed() {
        assertRedacts("""{"password":"<redacted>","user":"ana"}""", """{"password":"p \" w","user":"ana"}""")
        assertRedacts("""{"token": "<redacted>"}""", """{"token": "abc def"}""")
        assertRedacts("""body="{\"api_key\":\"<redacted>\"}"""", """body="{\"api_key\":\"k-123\"}"""")
        assertRedacts("""{"authorization":"<redacted>"}""", """{"authorization":{"token":"abc"}}""")
        assertRedacts("""{"token":"<redacted>"}""", """{"token":["a","b"]}""")
    }

    @Test
    fun theSchemeStaysAndTheCredentialGoes() {
        assertRedacts("Authorization: Bearer <redacted>", "Authorization: Bearer abc.def-123")
        assertRedacts("authorization=Basic <redacted>", "authorization=Basic dXNlcjpwYXNz")
        assertRedacts("Authorization: Digest <redacted>", "Authorization: Digest username=\"a\", response=\"f00\"")
        assertRedacts("sending Bearer <redacted> now", "sending Bearer abcdefgh12345678 now")
        assertRedacts("sending Bearer <redacted> now", "sending Bearer abc now")
        assertRedacts("sending bearer\t <redacted> now", "sending bearer\t opaque now")
        assertEquals("Bearer authentication failed", redaction.redact("Bearer authentication failed"))
    }

    @Test
    fun headersCanContainSeveralCredentialsOrAnUnknownScheme() {
        for (header in Redactor.DEFAULT_HEADERS) {
            assertRedacts("HTTP > $header: <redacted>\nnext", "HTTP > $header: first part; second, third\nnext")
        }
        assertRedacts("set-cookie: <redacted>\r\nAccept: text/plain", "set-cookie: sid=one; Secure; HttpOnly\r\nAccept: text/plain")
        assertRedacts("Cookie: <redacted>", "Cookie: sid=one; other=two")
        assertRedacts("Cookie=<redacted>", "Cookie=sid=one; other=two")
        assertRedacts("Proxy-Authorization:\t<redacted>", "Proxy-Authorization:\tCustom client:credential")
        assertRedacts("Authorization: <redacted>", "Authorization: AWS4-HMAC-SHA256 Credential=id, SignedHeaders=host, Signature=sig")
        assertRedacts("Authorization: Basic   <redacted>", "Authorization: Basic   dGVzdA==")
        assertRedacts("X_Api_Key: <redacted>", "X_Api_Key: one two")
        val configured = LogRedaction(listOf("X-Partner-Ref", "X.Tenant.Ref"))
        assertEquals("x-partner-ref: <redacted>", configured.redact("x-partner-ref: one two"))
        assertEquals("header X.tenant.ref: <redacted>", configured.redact("header X.tenant.ref: one two"))
    }

    @Test
    fun urlsKeepTheirHostsAndPublicParameters() {
        assertRedacts(
            "go https://<redacted>@example.test/p?to%6Ben=<redacted>&page=2#/route?code=<redacted> now",
            "go https://user:private@example.test/p?to%6Ben=one&page=2#/route?code=two now",
        )
        assertRedacts("GET /cb?code=<redacted>&state=ok", "GET /cb?code=one&state=ok")
        assertRedacts("https://example.test?token=<redacted>#route", "https://example.test?token=one#route")
        assertRedacts("page=2 code=200 key=title", "page=2 code=200 key=title")
    }

    @Test
    fun bothLogOutputsUseTheSanitizedTagAndMessageEvenAtTheCaptureLimit() {
        val pipeline = LogPipeline(LogStore(), summaryLog = false)
        val prefix = "x".repeat(LogLimits.MAX_MESSAGE_CHARS - " https://user:private".length)
        val line = prefix + " https://user:private@example.test"
        pipeline.ingest(LogEntry.bounded(1, HopiLogLevel.INFO, "Bearer hidden", line, LogSource.APP))
        val stored = assertNotNull(pipeline.store.get(1))
        assertTrue(stored.truncated)
        assertEquals("Bearer <redacted>", stored.tag)
        assertEquals("$prefix https://<redacted>", stored.message)
        for (json in listOf(LogJson.entryLine(stored), LogJson.logLine(stored, 4096))) {
            assertFalse("private" in json)
            assertFalse("hidden" in json)
        }
        val short = "token=x ".repeat(LogLimits.MAX_MESSAGE_CHARS / 8)
        pipeline.ingest(LogEntry.bounded(2, HopiLogLevel.INFO, "tag", short, LogSource.APP))
        val expanded = assertNotNull(pipeline.store.get(2))
        assertTrue(expanded.truncated)
        assertEquals(LogLimits.MAX_MESSAGE_CHARS, expanded.message.length)
        assertFalse("token=x" in expanded.message)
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
        val raw = "Cookie: sid=one; other=two\nhttps://user:private@example.test?token=three Bearer four"
        assertSame(raw, LogRedaction(enabled = false).redact(raw))
    }
}
