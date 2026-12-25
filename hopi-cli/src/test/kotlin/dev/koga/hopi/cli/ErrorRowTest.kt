package dev.koga.hopi.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class ErrorRowTest {
    private val fields = listOf("response.error")

    private fun summary(extra: String = "") = Json.parseToJsonElement(
        """{"id":1,"state":"complete","code":404,"url":"https://x/path?test=private"$extra}""",
    ).jsonObject

    private fun detail(text: String, truncated: Boolean = false, encoding: String = "utf8"): JsonObject =
        buildJsonObject {
            put("type", "transaction")
            put("id", 1)
            putJsonObject("response") {
                putJsonObject("body") {
                    put("text", text)
                    put("encoding", encoding)
                    put("truncated", truncated)
                }
            }
        }

    @Test
    fun selectsOnlyTheRequestedTopLevelCode() {
        val row = summary(""","rule":42,"applied":"mock","urlTruncated":true""")
        val actual = errorRow(row, listOf("url", "response.error")) {
            detail("""{"inner":{"error":"private"},"price":1.5,"error":"E_404-Missing","token":"private"}""")
        }
        assertEquals(
            """{"url":"https://x/path","urlTruncated":true,"error":"E_404-Missing","rule":42,"applied":"mock"}""",
            actual,
        )
    }

    @Test
    fun doesNotEchoRawTextFreeFormMessagesOrPartialFields() {
        val code = """{"error":"private"}"""
        for ((data, reason) in listOf(
            detail(code, truncated = true) to "incomplete",
            detail(code, encoding = "base64") to "unsupported",
            detail("""{"error":"private"""") to "invalidJson",
            detail("""{"error":{"token":"private"}}""") to "missing",
            detail("""{"error":"private@example.com"}""") to "notCode",
            detail("""{"error":"sk_test_SYNTHETIC_ONLY_123456789"}""") to "notCode",
            detail("""{"other":junk,"error":"private"}""") to "invalidJson",
            detail("""{"error":"${"x".repeat(65)}"}""") to "notCode",
        )) {
            val actual = errorRow(summary(), fields) { data }
            assertEquals("""{"error":null,"errorUnavailable":"$reason"}""", actual)
            assertFalse("private" in actual)
        }
    }

    @Test
    fun masksCredentialsWithoutASchemeAndBoundsResponseNesting() {
        val row = Json.parseToJsonElement("""{"id":1,"url":"//user:private@host/pay?token=private"}""").jsonObject
        val deep = "[".repeat(12_000) + "0" + "]".repeat(12_000)
        val actual = errorRow(row, listOf("url", "response.error")) { detail("""{"error":"private","data":$deep}""") }
        assertEquals("""{"url":"//<redacted>@host/pay","error":null,"errorUnavailable":"invalidJson"}""", actual)
        val brackets = "[".repeat(100)
        val ok = errorRow(row, fields) { detail("""{"message":"quoted \"$brackets","error":"OK"}""") }
        assertEquals("""{"error":"OK"}""", ok)
    }

    @Test
    fun skipsGetForLargeIncompleteOrEmptyCapturesAndTransportFailures() {
        for ((row, reason) in listOf(
            summary(""","reqBytes":9223372036854775807,"resBytes":11""") to "tooLarge",
            summary(""","reqBytes":2,"resBytes":262144""") to "tooLarge",
            summary(""","resBytes":200,"resHeld":90""") to "incomplete",
            summary(""","resBytes":0""") to "missing",
        )) {
            assertEquals(
                """{"error":null,"errorUnavailable":"$reason"}""",
                errorRow(row, fields) { error("unexpected get") },
            )
        }
        val failed = Json.parseToJsonElement("""{"id":8,"state":"failed","error":"private"}""").jsonObject
        assertEquals(
            """{"error":null,"errorUnavailable":"transport","state":"failed"}""",
            errorRow(failed, fields) { error("unexpected get") },
        )
    }
}
