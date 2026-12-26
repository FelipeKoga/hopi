import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private data class Exchange(val status: Int, val response: String, val request: String? = null)

/** Synthetic operations. Each URL identifies one exchange, including each retry. */
suspend fun investigations(
    seed: Int,
    event: (String, Map<String, String>) -> Unit,
    configure: HttpClientConfig<*>.() -> Unit,
) = coroutineScope {
    val origin = "https://store.test"
    val first = seed == 1
    val traffic = mutableMapOf<String, Exchange>()
    val padding = (1..96).joinToString(",") { """{"sku":$it,"units":2}""" }
    val codes = if (first) mapOf(83 to 429, 311 to 502, 456 to 429, 997 to 503)
        else mapOf(66 to 502, 212 to 429, 379 to 503, 531 to 503, 804 to 502)
    for (i in 1..1000) {
        val status = codes[i] ?: 200
        val error = when (status) {
            429 -> "quota_hit"
            502 -> "upstream_lost"
            503 -> "shard_offline"
            else -> null
        }
        val extra = if (error == null) "" else ""","error":"$error""""
        traffic["/stock/$i"] = Exchange(status, """{"id":$i,"items":[$padding]$extra}""")
    }
    val order = if (first) "P47" else "P62"
    for (id in listOf("P12", order, "P88", "P95")) {
        val sequence = when (id) {
            order -> if (first) listOf(503, 429, 201) else listOf(502, 503, 503, 201)
            "P88" -> listOf(500, 201)
            else -> listOf(201)
        }
        for ((index, status) in sequence.withIndex()) {
            val attempt = index + 1
            val request = """{"order":"$id","attempt":$attempt}"""
            val response = if (status == 201) """{"receipt":"rc-$id"}"""
                else if (status == 429) """{"error":"throttled"}""" else """{"error":"gateway_busy"}"""
            traffic["/pay/$id/$attempt"] = Exchange(status, response, request)
        }
    }
    for (version in listOf("before", "after")) {
        val old = version == "before"
        val service = if (old) "standard" else if (first) "express" else "locker"
        val parcel = if (old) 4 else if (first) 7 else 9
        val body = """{"cart":[$padding],"shipping":{"service":"$service","priority":$parcel},"locale":"pt-BR"}"""
        traffic["/estimate/$version"] = Exchange(200, """{"valid":true}""", body)
    }
    val selected = if (first) 13 else 24
    val broken = if (first) 17 else 9
    for (i in 1..32) {
        val flow = "t$seed-$i"
        val status = if (i == selected) (if (first) 422 else 409) else 200
        val problem = if (first) "invalid_zone" else "slot_full"
        val result = if (status == 200) """{"ok":true}""" else """{"error":"$problem"}"""
        traffic["/delivery/$flow"] = Exchange(status, result, """{"trace":"$flow"}""")
        val current = 100 * seed + i
        val sent = if (i != broken) current else current - seed
        traffic["/quote/$flow"] = Exchange(200, """{"revision":$current,"currency":"BRL"}""")
        val confirmation = if (current == sent) """{"accepted":true}"""
            else """{"error":"revision_mismatch","expected":$current,"received":$sent}"""
        traffic["/confirm/$flow"] = Exchange(if (current == sent) 201 else 409, confirmation, """{"revision":$sent}""")
    }

    val entered = AtomicInteger()
    val release = CompletableDeferred<Unit>()
    val engine = MockEngine { req ->
        val path = req.url.encodedPath
        val item = traffic.getValue(path)
        if (path.startsWith("/stock/")) {
            if (entered.incrementAndGet() == 1000) release.complete(Unit)
            release.await()
        }
        respond(item.response, HttpStatusCode.fromValue(item.status), headersOf(HttpHeaders.ContentType, "application/json"))
    }
    val client = HttpClient(engine, configure)
    suspend fun send(path: String) {
        val item = traffic.getValue(path)
        val result = if (item.request == null) client.get(origin + path) else client.post(origin + path) {
            contentType(ContentType.Application.Json)
            setBody(item.request)
        }
        check(result.status.value == item.status && result.bodyAsText() == item.response)
    }
    try {
        withTimeout(60_000) {
            coroutineScope { for (i in 1..1000) launch { send("/stock/$i") } }
            check(entered.get() == 1000)
            for (path in traffic.keys) {
                if (path.startsWith("/stock/")) continue
                val trace = path.substringAfterLast('/')
                if (path.startsWith("/delivery/")) {
                    val ref = if (trace == "t$seed-$selected") (if (first) "cart_718" else "cart_263") else "bag_$trace"
                    event("delivery_submit", mapOf("cart" to ref, "trace" to trace))
                }
                send(path)
                if (path.startsWith("/confirm/")) event("order_success", mapOf("trace" to trace))
            }
        }
    } finally {
        client.close()
        client.coroutineContext.job.join()
        engine.close()
    }
}
