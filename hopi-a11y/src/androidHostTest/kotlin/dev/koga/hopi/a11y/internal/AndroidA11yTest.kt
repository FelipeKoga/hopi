package dev.koga.hopi.a11y.internal

import dev.koga.hopi.core.a11y.A11yReply
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertIs

class AndroidA11yTest {
    /** A host test's `SDK_INT` is the stub's 0, below the floor. */
    @Test
    fun belowApi34BothCommandsAreUnsupported() {
        val a11y = AndroidA11y(summaryLog = false)
        for (reply in listOf(a11y.audit(), a11y.tree())) {
            val unsupported = assertIs<A11yReply.Unsupported>(reply)
            assertContains(unsupported.message, "Android 14 (API 34) or newer; this device is API 0")
        }
    }
}
