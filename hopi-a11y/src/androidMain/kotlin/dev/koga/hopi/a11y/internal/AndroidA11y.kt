package dev.koga.hopi.a11y.internal

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.TargetApi
import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import dev.koga.hopi.core.a11y.A11yController
import dev.koga.hopi.core.a11y.A11yReply
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val TAG = "HopiA11y"

/** The walk's own limit is on the main thread; this one covers a main thread that never runs it. */
private const val AWAIT_MS = 15_000L

private const val NEEDS_API_34 = "the accessibility audit needs Android 14 (API 34) or newer; this device is API "

/**
 * Walks the focused Activity's decor view on request. Nothing runs and nothing is read until the
 * bridge asks; the only thing kept meanwhile is which Activities are resumed.
 */
internal class AndroidA11y(private val summaryLog: Boolean) : A11yController, Application.ActivityLifecycleCallbacks {
    /** Main thread only: resumed activities, the latest last. */
    private val resumed = ArrayList<WeakReference<Activity>>(1)
    private val main by lazy { Handler(Looper.getMainLooper()) }

    override fun audit(): A11yReply = walk { walk ->
        val findings = Checks.run(walk.nodes, walk.density, walk.rtl)
        if (summaryLog) Log.i(TAG, Report.logLine(walk, findings))
        Report.audit(walk, findings)
    }

    override fun tree(): A11yReply = walk { walk -> Report.tree(walk) }

    /** One walk at a time; [render] runs on the caller, off the main thread. */
    @Synchronized
    private fun walk(render: (Walk) -> String): A11yReply {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return A11yReply.Unsupported(NEEDS_API_34 + Build.VERSION.SDK_INT)
        val job = Job()
        main.post(job)
        val finished = job.done.await(AWAIT_MS, TimeUnit.MILLISECONDS)
        if (!finished) {
            job.cancelled = true
            return A11yReply.Busy("the app's main thread did not finish the walk in ${AWAIT_MS / 1000} s")
        }
        job.failure?.let { return A11yReply.Unsupported("the accessibility tree could not be read: $it") }
        val walk = job.result ?: return A11yReply.NoScreen("no screen to read: the app has no resumed Activity (is it in the foreground?)")
        return A11yReply.Line(render(walk))
    }

    /** The walk as main thread messages, one slice each. */
    @TargetApi(34)
    private inner class Job : Runnable {
        val done = CountDownLatch(1)

        @Volatile var cancelled = false

        @Volatile var result: Walk? = null

        @Volatile var failure: String? = null

        private var walker: Walker<AccessibilityNodeInfo>? = null
        private var started = 0L
        private var density = 1f
        private var rtl = false
        private var screen = ""
        private var screenReader = false

        override fun run() {
            if (cancelled) return
            // Never crash the app being debugged over its own screen.
            try {
                // Taken first: finding the screen and reading its root count in the first slice.
                // The walk's own clock (monotonicNanos): a slice's start must share its base, or the slice never ends.
                val sliceStart = monotonicNanos()
                val walker = walker ?: begin() ?: return done.countDown()
                if (!walker.slice(sliceStart)) {
                    main.postDelayed(this, walker.pauseNanos() / 1_000_000)
                    return
                }
                result = Walk(
                    walker.nodes, walker.truncated, walker.unread, walker.slices, walker.busyNanos,
                    walker.longestSliceNanos, monotonicNanos() - started, density, rtl, screen, screenReader,
                )
            } catch (e: Exception) {
                Log.w(TAG, "the walk failed", e)
                failure = e.javaClass.simpleName
            }
            done.countDown()
        }

        private fun begin(): Walker<AccessibilityNodeInfo>? {
            val activities = resumed.mapNotNull { it.get() }
            // Several are resumed in multi-window: the one with focus, else the latest.
            val activity = activities.lastOrNull { it.window.decorView.hasWindowFocus() } ?: activities.lastOrNull() ?: return null
            val decor = activity.window.decorView
            density = decor.resources.displayMetrics.density
            rtl = decor.layoutDirection == View.LAYOUT_DIRECTION_RTL
            screen = activity.javaClass.name
            screenReader = screenReaderOn(activity)
            started = monotonicNanos()
            val source = AndroidNodeSource()
            return Walker(source, source.root(decor)).also { walker = it }
        }
    }

    private fun screenReaderOn(context: Context): Boolean = context.getSystemService(AccessibilityManager::class.java)
        ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)?.isNotEmpty() == true

    override fun onActivityResumed(activity: Activity) {
        forget(activity)
        resumed.add(WeakReference(activity))
    }

    override fun onActivityPaused(activity: Activity) = forget(activity)

    private fun forget(activity: Activity) {
        resumed.removeAll { it.get().let { held -> held == null || held === activity } }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
