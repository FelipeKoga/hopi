import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking

private data class Failure(val position: Int, val path: String, val status: Int, val error: String)

class Traffic(args: Array<String>) {
    private val failure: Failure?
    val directory: Path

    init {
        require(args.size == 2) { "Expected <seed> <private output directory>" }
        failure = when (args[0]) {
            "batch1", "batch2" -> null
            "1" -> Failure(14, "reservations/817", 409, "bin_conflict")
            "2" -> Failure(6, "dispatches/642", 502, "relay_timeout")
            "3" -> Failure(11, "manifests/391", 422, "weight_mismatch")
            "4" -> Failure(9, "transfers/523", 504, "dock_timeout")
            else -> error("Expected seed 1, 2, 3 or 4")
        }
        directory = Path.of(args[1]).toAbsolutePath()
        require(Files.isDirectory(directory)) { "Create a private directory for this run" }
    }

    private val batch = args[0].takeLast(1).toInt()
    val investigations get() = failure == null

    fun run(
        event: (String, Map<String, String>) -> Unit,
        configure: HttpClientConfig<*>.() -> Unit,
    ) = runBlocking {
        val failure = failure ?: return@runBlocking investigations(batch, event, configure)
        val base = "https://warehouse.test/v2"
        val headers = headersOf(HttpHeaders.ContentType, "application/json")
        val details = (1..540).joinToString(",") { """{"parcel":$it,"ready":false}""" }
        val error = """{"error":"${failure.error}","details":[$details]}"""
        val ok = """{"ok":true}"""
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Post) {
                respond(error, HttpStatusCode.fromValue(failure.status), headers)
            } else {
                respond(ok, HttpStatusCode.OK, headers)
            }
        }
        val client = HttpClient(engine, configure)
        client.use {
            for (position in 1..20) {
                val failed = position == failure.position
                val response = if (failed) client.post("$base/${failure.path}") else client.get("$base/parcels/$position")
                check(response.status.value == if (failed) failure.status else 200)
                check(response.bodyAsText() == if (failed) error else ok)
            }
        }
        client.coroutineContext.job.join()
        engine.close()
    }
}
