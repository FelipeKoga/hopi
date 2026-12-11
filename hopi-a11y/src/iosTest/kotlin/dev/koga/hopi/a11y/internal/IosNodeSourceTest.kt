package dev.koga.hopi.a11y.internal

import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIButton
import platform.UIKit.UIButtonTypeCustom
import platform.UIKit.UITextField
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.UIKit.setAccessibilityElements
import platform.UIKit.setAccessibilityElementsHidden
import platform.UIKit.setAccessibilityLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The UIAccessibility tree as the audit reads it, from real UIKit views in a window that is not shown. */
@OptIn(ExperimentalForeignApi::class)
class IosNodeSourceTest {
    private val source = IosNodeSource(scale = 1f)

    private fun window(): UIWindow = UIWindow(frame = CGRectMake(0.0, 0.0, 390.0, 844.0)).apply { setHidden(false) }

    /** An image button with no label: a fault wherever VoiceOver can reach it. */
    private fun unlabeledButton(): UIButton = UIButton.buttonWithType(UIButtonTypeCustom).apply {
        setFrame(CGRectMake(0.0, 0.0, 20.0, 20.0))
    }

    private fun holding(child: UIView, top: Double): UIView = UIView(frame = CGRectMake(0.0, top, 100.0, 100.0)).apply {
        addSubview(child)
    }

    @Test
    fun nothingInsideAHiddenTransparentOrMutedViewIsRead() {
        val window = window()
        val hidden = holding(unlabeledButton(), 0.0).apply { setHidden(true) }
        val clear = holding(unlabeledButton(), 100.0).apply { setAlpha(0.0) }
        val muted = holding(unlabeledButton(), 200.0).apply { setAccessibilityElementsHidden(true) }
        val shown = holding(unlabeledButton(), 300.0)
        listOf(hidden, clear, muted, shown).forEach(window::addSubview)
        assertEquals(0, source.childCount(hidden))
        assertEquals(0, source.childCount(clear))
        assertEquals(0, source.childCount(muted))
        assertEquals(1, source.childCount(shown))
    }

    @Test
    fun onlyTheReachableButtonIsReported() {
        val window = window()
        window.addSubview(holding(unlabeledButton(), 0.0).apply { setHidden(true) })
        window.addSubview(holding(unlabeledButton(), 100.0).apply { setAccessibilityElementsHidden(true) })
        val shown = unlabeledButton()
        window.addSubview(holding(shown, 300.0))
        val walker = Walker(source, window)
        while (!walker.slice()) Unit
        val findings = Checks.run(walker.nodes, density = 1f, rtl = false, minTargetDp = 44, unit = "pt")
        // Which of the window's children holds the reported button. A window not on screen has no
        // accessibility frames, so no target is measured here.
        val reported = findings.map { walker.nodes[walker.nodes[it.node].parent].childIndex to it.check }
        assertEquals(listOf(2 to Check.MissingLabel), reported)
    }

    @Test
    fun aWindowIsVisibleUnlessItIsHidden() {
        val window = window()
        assertTrue(source.data(window).visible)
        window.setHidden(true)
        assertFalse(IosNodeSource(scale = 1f).data(window).visible)
    }

    @Test
    fun aSecureFieldIsAPasswordSoItsTextIsNeverWritten() {
        val field = UITextField().apply {
            setSecureTextEntry(true)
            setText("hunter2")
        }
        window().addSubview(field)
        val data = source.data(field)
        assertTrue(data.password)
        assertTrue(data.editable)
        val walker = Walker(source, field)
        while (!walker.slice()) Unit
        val walk = Walk(walker.nodes, null, 0, 1, 0, 0, 0, 1f, false, "S", scope = "all-windows")
        assertFalse("hunter2" in Report.tree(walk))
    }

    @Test
    fun accessibilityElementsSetTheReadingOrder() {
        val left = UIButton.buttonWithType(UIButtonTypeCustom).apply { setAccessibilityLabel("Left") }
        val right = UIButton.buttonWithType(UIButtonTypeCustom).apply { setAccessibilityLabel("Right") }
        val row = UIView().apply {
            addSubview(left)
            addSubview(right)
            setAccessibilityElements(listOf(right, left))
        }
        window().addSubview(row)
        assertEquals(2, source.childCount(row))
        assertSame(right, source.child(row, 0))
        assertSame(left, source.child(row, 1))
    }
}
