import dev.koga.hopi.analytics.HopiAnalytics
import dev.koga.hopi.ktor.Hopi
import dev.koga.hopi.ktor.HopiLogSink
import dev.koga.hopi.start.Hopi as HopiStart
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

fun main(args: Array<String>) {
    val traffic = Traffic(args)
    val bridge = traffic.directory.resolve("bridge.json")
    require(Files.notExists(bridge)) { "Use a fresh bridge directory" }
    System.setProperty("hopi.bridgeDir", traffic.directory.toString())
    HopiStart.start {
        agentBridge = true
        persistRules = false
        summaryLog = false
        if (traffic.investigations) {
            maxEntries = 1500
            maxTotalBytes = 32L * 1024 * 1024
            analytics = true
        }
    }
    traffic.run(event = { name, params -> HopiAnalytics.track(name, params) }) {
        install(Hopi) { logSink = HopiLogSink.Off }
    }
    runBlocking {
        withTimeout(10_000) {
            while (!Files.isRegularFile(bridge)) delay(20)
        }
    }
    println("READY")
    CountDownLatch(1).await()
}
