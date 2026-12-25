package dev.koga.hopi.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder

class DispatcherDslTest {
    private val project = ProjectBuilder.builder().build()

    private fun settings() = project.objects.newInstance(HopiAnalyticsExtension::class.java).apply { applyDefaults() }

    @Test
    fun observationIsExplicitAndDisablingItAlwaysWins() {
        val block = settings()
        assertFalse(block.enabled.get())
        assertNull(block.dispatcherOrNull())
        block.observe("demo.Dispatcher.send", "value", "item.id")
        assertTrue(block.enabled.get())
        assertEquals(HopiDispatcher("demo.Dispatcher", "send", "value,item.id"), block.dispatcherOrNull())
        block.enabled.set(false)
        assertNull(block.dispatcherOrNull())
        block.warnIfMissing(project, false, "debug")
        val disabled = settings().apply { enabled.set(false); observe("Tracker.send") }
        assertNull(disabled.dispatcherOrNull())
        assertEquals("", settings().apply { observe("Tracker.send") }.active()?.fields)
    }

    @Test
    fun badNamesAndUnboundedOrAmbiguousProjectionsFailEarly() {
        for (target in listOf("", "dispatch", "demo..dispatch", "*.send", "demo.send()", "demo.send\n", "A.1")) {
            assertFailsWith<IllegalArgumentException>(target) { settings().observe(target) }
        }
        for (field in listOf("", "a,b", "a\nb", "u\"id", "*", "a".repeat(65))) {
            assertFailsWith<IllegalArgumentException>(field) { settings().observe("A.send", field) }
        }
        assertFailsWith<IllegalArgumentException> { settings().observe("A.send", "x", "x") }
        assertFailsWith<IllegalArgumentException> { settings().observe("A.send", *Array(33) { "a$it" }) }
    }

    @Test
    fun neverCombinesObserversOrSilentlyOmitsAMissingDependency() {
        val block = settings().apply { observe("A.send") }
        assertFailsWith<GradleException> { block.warnIfMissing(project, false, "debug") }
        assertFailsWith<IllegalArgumentException> { block.observeSwift("A.swift", "Shared", "A.send") }
        assertFailsWith<IllegalArgumentException> { block.observe("B.send") }
        block.firebase.set(true)
        assertFailsWith<GradleException> { block.active() }
        val swift = settings().apply { observeSwift("A.swift", "Shared", "A.send", "currency") }
        assertNull(swift.dispatcherOrNull())
        assertEquals("currency", swift.active()?.fields)
        assertFailsWith<IllegalArgumentException> { settings().observeSwift("A.swift", "A.B", "A.send") }
        assertFailsWith<IllegalArgumentException> { settings().observeSwift("A.swift", "Shared", "A.B.send") }
    }
}
