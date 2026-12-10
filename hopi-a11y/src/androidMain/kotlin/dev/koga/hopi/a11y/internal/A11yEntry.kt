package dev.koga.hopi.a11y.internal

import android.app.Application
import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.a11y.A11yHook
import dev.koga.hopi.core.start.HopiTool
import dev.koga.hopi.core.start.HopiToolContext

/**
 * `hopi-a11y`'s tool in the start sequence: the Gradle plugin's generated configuration lists it
 * when the variant declares `hopi-a11y`. It registers the audit for the bridge and follows which
 * Activity is resumed; no screen is read until asked.
 */
@HopiInternalApi
public class A11yEntry : HopiTool {
    override val name: String get() = "a11y"

    override fun start(context: HopiToolContext): String? {
        val application = context.platform as? Application ?: return null
        val a11y = AndroidA11y(context.config.summaryLog)
        application.registerActivityLifecycleCallbacks(a11y)
        A11yHook.register(a11y)
        return null
    }
}
