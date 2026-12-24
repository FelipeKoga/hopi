package floor.app

import android.app.Application
import io.ktor.client.HttpClient

class App : Application() {
    lateinit var client: HttpClient
        private set

    override fun onCreate() {
        super.onCreate()
        client = newClient()
    }
}
