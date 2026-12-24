package floor.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

internal fun newClient(): HttpClient = HttpClient(OkHttp)
