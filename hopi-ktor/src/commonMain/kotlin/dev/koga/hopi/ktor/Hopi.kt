package dev.koga.hopi.ktor

import dev.koga.hopi.api.HopiRuntimes
import io.ktor.client.plugins.api.ClientPlugin
import io.ktor.client.plugins.api.createClientPlugin

/**
 * Records client exchanges in the process-wide Hopi store for the platform log and agent
 * bridge. Keep both the dependency and `install(Hopi)` in debug sources or tests.
 *
 * Build the client after the Android provider or JVM `Hopi.start` registers the recorder.
 * The plugin checks once per client and installs no hooks without a recorder. On iOS,
 * URLSession captures the Darwin engine directly, so the Ktor plugin is unnecessary.
 */
public val Hopi: ClientPlugin<HopiConfig> = createClientPlugin("Hopi", ::HopiConfig) {
    if (!pluginConfig.enabled) return@createClientPlugin
    (HopiRuntimes.ktorHooks as? HopiKtorHooks)?.let { installHooks(it, this) }
}
