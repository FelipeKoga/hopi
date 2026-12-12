package dev.koga.hopi.a11y.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.setValue
import platform.UIKit.UIButton
import platform.UIKit.UIButtonTypeCustom
import platform.UIKit.UITextField
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.UIKit.accessibilityFrame
import platform.UIKit.setIsAccessibilityElement
import platform.UIKit.setAccessibilityElements
import platform.UIKit.setAccessibilityElementsHidden
import platform.UIKit.setAccessibilityLabel
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        // The test binary loads no accessibility runtime, as iOS 18.2 without VoiceOver: every accessibilityFrame
        // is zero, so the 20 pt target is measured from the view itself.
        val walker = Walker(IosNodeSource(scale = 1f, runtime = false), window)
        while (!walker.slice()) Unit
        val findings = Checks.run(walker.nodes, density = 1f, rtl = false, minTargetDp = 44, unit = "pt")
        // Which of the window's children holds the reported button.
        val reported = findings.map { walker.nodes[walker.nodes[it.node].parent].childIndex to it.check }
        assertEquals(listOf(2 to Check.MissingLabel, 2 to Check.TouchTarget), reported)
    }

    @Test
    fun aViewWithNoPublishedFrameIsMeasuredFromItsGeometry() {
        val window = window()
        val button = unlabeledButton().apply { setFrame(CGRectMake(10.0, 300.0, 20.0, 30.0)) }
        window.addSubview(button)
        assertEquals(Bounds(30, 900, 90, 990), IosNodeSource(scale = 3f, runtime = false).data(button).bounds)
        // With the runtime loaded the published frame is kept as it is, zero or not.
        val published = button.accessibilityFrame.useContents {
            Bounds((origin.x * 3).roundToInt(), (origin.y * 3).roundToInt(), ((origin.x + size.width) * 3).roundToInt(), ((origin.y + size.height) * 3).roundToInt())
        }
        assertEquals(published, IosNodeSource(scale = 3f, runtime = true).data(button).bounds)
    }

    @Test
    fun anEmptyElementListMeansTheSubviewsOnlyWithoutTheRuntime() {
        val child = unlabeledButton()
        val host = UIView().apply {
            addSubview(child)
            setAccessibilityElements(emptyList<Any>())
        }
        window().addSubview(host)
        val fallback = IosNodeSource(scale = 1f, runtime = false)
        assertEquals(1, fallback.childCount(host))
        assertEquals(child, fallback.child(host, 0))
        // With the runtime loaded an empty list hides the children, as it does from VoiceOver.
        assertEquals(0, IosNodeSource(scale = 1f, runtime = true).childCount(host))
    }

    @Test
    fun withoutTheAccessibilityRuntimeAControlIsStillFocusable() {
        // The test binary loads no accessibility runtime: a button is no accessibility element there.
        val window = window()
        val button = UIButton.buttonWithType(UIButtonTypeCustom)
        window.addSubview(button)
        assertTrue(IosNodeSource(scale = 1f, runtime = false).data(button).focusable)
        // With the runtime loaded, what the app published wins: a button it took out of the tree is not focusable.
        val hiddenFromVoiceOver = UIButton.buttonWithType(UIButtonTypeCustom).apply { setIsAccessibilityElement(false) }
        window.addSubview(hiddenFromVoiceOver)
        assertFalse(IosNodeSource(scale = 1f, runtime = true).data(hiddenFromVoiceOver).focusable)
        assertFalse(IosNodeSource(scale = 1f, runtime = false).data(UIView().also(window::addSubview)).focusable)
    }

    @Test
    fun theRuntimeCountsAsMissingWhenAWindowOnScreenHasNoAccessibilityFrame() {
        // The test binary loads no accessibility runtime: a sized window has a zero accessibility frame.
        assertFalse(runtimeLoaded(window()))
        // A window with no size says nothing either way, so the published values are trusted.
        assertTrue(runtimeLoaded(UIWindow(frame = CGRectMake(0.0, 0.0, 0.0, 0.0))))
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
    fun theAccessibilityIdentifierIsTheNodesId() {
        val button = unlabeledButton()
        window().addSubview(button)
        assertEquals(null, source.data(button).resourceId)
        button.setValue("send-button", forKey = "accessibilityIdentifier")
        assertEquals("send-button", source.data(button).resourceId)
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
        assertEquals(right, source.child(row, 0))
        assertEquals(left, source.child(row, 1))
    }
}
