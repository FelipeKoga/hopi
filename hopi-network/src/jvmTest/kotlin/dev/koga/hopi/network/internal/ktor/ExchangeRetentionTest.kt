package dev.koga.hopi.network.internal.ktor

import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class ExchangeRetentionTest {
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
