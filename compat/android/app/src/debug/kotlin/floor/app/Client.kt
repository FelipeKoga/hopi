package floor.app

import android.util.Log
import dev.koga.hopi.ktor.Hopi
import dev.koga.hopi.perf.HopiPerf
import dev.koga.hopi.rules.HopiRules
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

internal fun newClient(): HttpClient {
    Log.i("compat", "Hopi rules: ${HopiRules.list().size}")
    HopiPerf.screen("floor")
    return HttpClient(OkHttp) { install(Hopi) }
}
