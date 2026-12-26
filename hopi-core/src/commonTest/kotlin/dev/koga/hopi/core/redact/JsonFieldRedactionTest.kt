package dev.koga.hopi.core.redact

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class JsonFieldRedactionTest {
    @Test
    fun masksWholeSubtreesAndContinuesWithTheNextKey() {
        val input = """{"ok":[{"secret" : {"part":[1,{"v":"}\"],["}],"a":true},"id":3}],"token":["abc",{}],"otp":0}"""
        assertEquals(
            """{"ok":[{"secret" : "<redacted>","id":3}],"token":"<redacted>","otp":"<redacted>"}""",
            Redactor.Default.body(input, null),
        )
        assertSame(input, Redactor.Disabled.body(input, "application/json"))
    }

    @Test
    fun noPrefixOfATruncatedSecretValueIsExposed() {
        val start = """{"ok":1,"password": """
        for (value in listOf("""[{"v":"x\"y\\z"},"last"]""", """{"v":[{"nested":"x"}]}""", "\"abc\\\"xyz\"", "-123.45")) {
            for (length in 1..value.length) {
                assertEquals(
                    start + "\"<redacted>\"",
                    Redactor.Default.body(start + value.take(length), "application/json"),
                    "cut $length in $value",
                )
            }
        }
    }

    @Test
    fun comparesDecodedKeysAndPreservesTheirOriginalSpelling() {
        val input = """{"\u0061\u0063\u0063\u0065\u0073\u0073\u005fToken":[],"a\/b\"c":{"x":"y"},"ok":"\"secret\":1"}"""
        val redactor = Redactor.create(queryParameters = listOf("a/b\"c"))
        assertEquals(
            """{"\u0061\u0063\u0063\u0065\u0073\u0073\u005fToken":"<redacted>","a\/b\"c":"<redacted>","ok":"\"secret\":1"}""",
            redactor.body(input, "application/json"),
        )
        val incomplete = """{"x":"\"secret\":1","to\u00"""
        assertSame(incomplete, redactor.body(incomplete, "application/json"))
    }

    @Test
    fun deeplyNestedValuesAndLongKeysDoNotNeedAJsonTree() {
        val key = "tenant" + "X".repeat(70)
        val redactor = Redactor.create(queryParameters = listOf(key))
        val deep = "[".repeat(20_000) + "\"abc\"" + "]".repeat(20_000)
        assertEquals(
            """{"$key":"<redacted>","id":2}""",
            redactor.body("""{"$key":$deep,"id":2}""", null),
        )
        val untouched = "{\"" + "X".repeat(100_000) + "\":1}"
        assertSame(untouched, redactor.body(untouched, null))
    }
}
