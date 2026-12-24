package dev.koga.hopi.sample

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.api.HopiRuntimes
import dev.koga.hopi.rules.HopiSource

/** Called from the Swift Debug host after Hopi starts. */
@OptIn(HopiInternalApi::class)
public fun installInspector() {
    SampleBuild.inspector = Inspector
    SampleBuild.captureStarted = HopiRuntimes.networkStarted
    // URLSession captures and rules Darwin requests without the Ktor plugin.
    val targets = listOf(ktorRulesTarget("ktor-darwin", HopiSource.UrlSession))
    rulesVerify = PlatformAction("Rules self-test") { runRulesVerify(targets) }
    rulesTargets = PlatformAction("Rules targets (for host rules)") { runRulesTargets(targets) }
}
