package dev.koga.hopi.network.internal.ktor

import dev.koga.hopi.core.model.HttpTransaction
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ExchangeRetentionTest {
    @Test
    fun retainedCallAttributesDoNotPinCapturedUploads() = runBlocking {
        val payload = ByteArray(256 * 1024 + 1) { 65 }
        TestStore().use { t ->
            mockClient(t.store) { respond("ok") }.use { client ->
                val exchanges = List(4) {
                    val response = client.post("https://example.org/$it") { setBody(payload) }
                    response.bodyAsText()
                    response.call.attributes[ExchangeKey]
                }
                val rows = t.awaitTerminal(exchanges.size)
                val prefix = payload.copyOf(256 * 1024)
                for (exchange in exchanges) {
                    exchange.fail(IllegalStateException("late failure"))
                    assertEquals("POST", exchange.method)
                }
                for (row in rows) {
                    assertEquals(200, row.responseCode)
                    val body = checkNotNull(row.requestBody)
                    assertContentEquals(prefix, body.bytes)
                    assertTrue(body.truncated)
                    assertEquals(payload.size.toLong(), body.totalBytes)
                }
                // Count the bytes reachable through the calls, independently of GC and store retention.
                val field = Exchange::class.java.getDeclaredField("pending").apply { isAccessible = true }
                val pending = exchanges.map { field.get(it) as HttpTransaction? }
                assertEquals(0, pending.sumOf { it?.requestBody?.bytes?.size ?: 0 })
                pending.forEach { assertNull(it) }
            }
        }
    }

    @Test
    fun savedResponsesReleaseTheStagingReferenceAndKeepSeparateBytes() = runBlocking {
        val payload = ByteArray(128 * 1024) { 65 }
        TestStore().use { t ->
            val headers = headersOf(HttpHeaders.ContentLength, payload.size.toString())
            mockClient(t.store) { respond(payload.copyOf(), headers = headers) }.use { client ->
                val exchanges = List(2) {
                    val response = client.get("https://example.org/$it")
                    response.bodyAsText()
                    response.call.attributes[ExchangeKey]
                }
                val rows = t.awaitTerminal(2)
                val first = rows.first().responseBody!!
                val second = rows.last().responseBody!!
                assertContentEquals(payload, first.bytes)
                assertContentEquals(payload, second.bytes)
                // Deliberately violate the read-only convention on this isolated fixture.
                first.bytes[0] = 0
                assertContentEquals(payload, second.bytes)

                // Avoid GC timing assertions while the Ktor calls still hold their attributes.
                val field = Exchange::class.java.getDeclaredField("responseBody").apply { isAccessible = true }
                for (exchange in exchanges) {
                    assertNull(field.get(exchange))
                    exchange.ready(second)
                    assertNull(field.get(exchange))
                }
            }
        }
    }
}
