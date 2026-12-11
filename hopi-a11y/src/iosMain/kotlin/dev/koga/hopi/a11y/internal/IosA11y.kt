package dev.koga.hopi.a11y.internal

import dev.koga.hopi.core.a11y.A11yController
import dev.koga.hopi.core.a11y.A11yReply
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.Foundation.NSStringFromClass
import platform.Foundation.NSLock
import platform.UIKit.UIAccessibilityIsVoiceOverRunning
import platform.UIKit.UIApplication
import platform.UIKit.UIUserInterfaceLayoutDirection
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import kotlin.concurrent.Volatile

private const val SLICE_PAUSE_NANOS = 16_000_000L

/** The same ceiling as Android: a main thread that never runs the walk answers Busy. */
private const val AWAIT_NANOS = 15_000_000_000L

/** UIKit's minimum touch target, in points (Apple's Human Interface Guidelines). */
private const val MIN_TARGET_PT = 44

/**
 * Walks every window of the app's scenes on the main queue, in slices, as Android's walk does. Positions and
 * sizes are device pixels, the unit is points ([MIN_TARGET_PT]). Compose Multiplatform publishes its nodes into
 * this tree only while an accessibility service is on (see the design doc); the report says whether one is.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosA11y(private val summaryLog: Boolean) : A11yController {
    override fun audit(): A11yReply = walk { walk ->
        val findings = Checks.run(walk.nodes, walk.density, walk.rtl, MIN_TARGET_PT, "pt")
        if (summaryLog) logLine(walk, findings)
        Report.audit(walk, findings)
    }

    override fun tree(): A11yReply = walk { walk -> Report.tree(walk) }

    /** One walk at a time; [render] runs on the caller, off the main queue. */
    private val lock = NSLock()

    // One walk at a time; [render] runs on the caller, off the main queue.
    private fun walk(render: (Walk) -> String): A11yReply = lock.locked { walkLocked(render) }

    private fun walkLocked(render: (Walk) -> String): A11yReply {
        val done = dispatch_semaphore_create(0)
        val job = Job(done)
        dispatch_async(dispatch_get_main_queue()) { job.run() }
        if (dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, AWAIT_NANOS)) != 0L) {
            job.cancelled = true
            return A11yReply.Busy("the app's main thread did not finish the walk in ${AWAIT_NANOS / 1_000_000_000} s")
        }
        job.failure?.let { return A11yReply.Unsupported("the accessibility tree could not be read: $it") }
        val walk = job.result ?: return A11yReply.NoScreen("no screen to read: the app has no window (is it in the foreground?)")
        return A11yReply.Line(render(walk))
    }

    /** The walk as main-queue blocks, one slice each. */
    private inner class Job(private val done: platform.darwin.dispatch_semaphore_t) {
        @Volatile var cancelled = false
        @Volatile var result: Walk? = null
        @Volatile var failure: String? = null

        private var walker: Walker<NSObject>? = null
        private var started = 0L
        private var density = 1f
        private var rtl = false
        private var screen = ""
        private var screenReader = false

        fun run() {
            if (cancelled) return
            try {
                val sliceStart = monotonicNanos()
                val walker = walker ?: begin()
                if (walker == null) {
                    dispatch_semaphore_signal(done)
                    return
                }
                if (!walker.slice(sliceStart)) {
                    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, SLICE_PAUSE_NANOS), dispatch_get_main_queue()) { run() }
                    return
                }
                result = Walk(
                    walker.nodes, walker.truncated, walker.unread, walker.slices, walker.busyNanos,
                    walker.longestSliceNanos, monotonicNanos() - started, density, rtl, screen, screenReader,
                    scope = "all-windows",
                )
            } catch (e: Exception) {
                failure = e::class.simpleName ?: "error"
            }
            dispatch_semaphore_signal(done)
        }

        private fun begin(): Walker<NSObject>? {
            val window = keyWindow() ?: return null
            val scale = window.screen.scale
            density = scale.toFloat()
            rtl = window.effectiveUserInterfaceLayoutDirection == UIUserInterfaceLayoutDirection.UIUserInterfaceLayoutDirectionRightToLeft
            screen = (window.rootViewController ?: window).`class`()?.let { NSStringFromClass(it) }.orEmpty()
            screenReader = UIAccessibilityIsVoiceOverRunning()
            started = monotonicNanos()
            return Walker(IosNodeSource(density), UIApplication.sharedApplication).also { walker = it }
        }

        private fun keyWindow(): UIWindow? {
            val windows = UIApplication.sharedApplication.connectedScenes
                .filterIsInstance<UIWindowScene>()
                .flatMap { it.windows.filterIsInstance<UIWindow>() }
            return windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull()
        }
    }

    private fun logLine(walk: Walk, findings: List<Finding>) {
        // A Kotlin string in a C vararg arrives as a C string: `%s`, since `%@` crashes on it (as it
        // did here, SIGSEGV in the format). The line is ASCII: class names, bounds, check names.
        platform.Foundation.NSLog("HopiA11y: %s", Report.logLine(walk, findings))
    }
}

private inline fun <T> NSLock.locked(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
