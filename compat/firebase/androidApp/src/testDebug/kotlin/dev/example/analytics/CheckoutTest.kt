@file:OptIn(dev.koga.hopi.api.HopiInternalApi::class)

package dev.example.analytics

import dev.koga.hopi.android.internal.HopiInitProvider
import dev.koga.hopi.core.analytics.AnalyticsHook
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercise the instrumented activity, Firebase SDK and Android Bundle on the host. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CheckoutTest {
    @Test
    fun observeBothSdkCalls() {
        Robolectric.setupContentProvider(HopiInitProvider::class.java)
        if (!checkNotNull(System.getProperty("probe.observe")).toBooleanStrict()) {
            Robolectric.buildActivity(MainActivity::class.java).use { it.create() }
            check(AnalyticsHook.pipeline == null)
            check(MainActivity::class.java.declaredMethods.none { it.name == "hopi\$firebase\$logEvent" })
            return
        }
        val store = checkNotNull(AnalyticsHook.pipeline).store
        val recorded = CountDownLatch(2)
        val subscription = store.subscribe { recorded.countDown() }
        try {
            Robolectric.buildActivity(MainActivity::class.java).use { it.create() }
            check(recorded.await(5, TimeUnit.SECONDS)) { "Missing Firebase events" }
            val events = store.since(0, 10, null, null)
            assertEquals(listOf("checkout_started", "checkout_finished"), events.map { it.name })
            check(events.all { it.provider == "firebase" })
            val params = events.first().params
            assertEquals("BRL", params["currency"])
            assertEquals(42L, params["value"])
            assertEquals(listOf(mapOf("item_id" to "item_1")), params["items"])
            assertEquals("<redacted>", params["token"])
            check(events.last().params.isEmpty())
        } finally {
            subscription.cancel()
        }
    }
}
