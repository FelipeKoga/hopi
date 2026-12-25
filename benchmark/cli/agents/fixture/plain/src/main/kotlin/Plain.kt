import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW

fun main(args: Array<String>) {
    val traffic = Traffic(args)
    Files.newBufferedWriter(traffic.directory.resolve("app.log"), CREATE_NEW).use { log ->
        traffic.run {
            install(Logging) {
                level = LogLevel.BODY
                logger = object : Logger {
                    override fun log(message: String) {
                        log.write(message + "\n")
                    }
                }
            }
        }
    }
    println("READY")
}
