package dev.koga.hopi.a11y.internal

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.a11y.A11yHook
import dev.koga.hopi.core.start.HopiTool
import dev.koga.hopi.core.start.HopiToolContext

/**
 * `hopi-a11y`'s tool in the iOS start sequence: `hopi-start`'s `Hopi.start` lists it when its `a11y` is true (the
 * Gradle plugin sets it from a declared `hopi-a11y`). It registers the audit for the bridge; nothing is read until asked.
 */
@HopiInternalApi
public class A11yEntry : HopiTool {
    override val name: String get() = "a11y"

    override fun start(context: HopiToolContext): String? {
        A11yHook.register(IosA11y(context.config.summaryLog))
        return null
    }
}
