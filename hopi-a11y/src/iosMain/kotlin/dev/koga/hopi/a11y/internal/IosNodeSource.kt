package dev.koga.hopi.a11y.internal

import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRect
import platform.darwin.NSObject
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSStringFromClass
import platform.UIKit.UIAccessibilityTraitButton
import platform.UIKit.accessibilityElements
import platform.UIKit.accessibilityElementsHidden
import platform.UIKit.accessibilityFrame
import platform.UIKit.accessibilityHint
import platform.UIKit.accessibilityLabel
import platform.UIKit.accessibilityTraits
import platform.UIKit.isAccessibilityElement
import platform.UIKit.UIAccessibilityTraitLink
import platform.UIKit.UIApplication
import platform.UIKit.UIControl
import platform.UIKit.UILabel
import platform.UIKit.UIScrollView
import platform.UIKit.UITextField
import platform.UIKit.UITextView
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import kotlin.math.roundToInt

/**
 * The UIAccessibility tree, read in the app's own process. The root is the application: its children are
 * every window of its scenes, the frontmost first, so an alert or a popup is read with the screen under it.
 * A view's children are its `accessibilityElements` when it sets them (the order VoiceOver takes), else its
 * subviews. A hidden or fully transparent view, and one with `accessibilityElementsHidden`, has none: VoiceOver
 * reaches nothing inside it, so nothing there is judged. Positions are device pixels (points times the screen
 * scale), so the checks use [scale].
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosNodeSource(
    private val scale: Float,
    /**
     * Whether UIKit's accessibility runtime answers in this process (see [runtimeLoaded]). Without it,
     * `isAccessibilityElement` is false even for a button, so an enabled control or a field counts as focusable.
     */
    private val runtime: Boolean = true,
) : NodeSource<NSObject> {
    private val identifierSelector = NSSelectorFromString("accessibilityIdentifier")

    /** Children read once per node, so the walk's per-child reads do not copy the list again. */
    private val children = HashMap<NSObject, List<NSObject>>()

    override fun data(handle: NSObject): NodeData {
        val view = handle as? UIView
        val published = pixels(handle.accessibilityFrame)
        // Without an assistive technology, UIKit's accessibility runtime may not be loaded (seen on iOS 18.2):
        // every accessibilityFrame is then zero. A view's own geometry gives the same screen rectangle.
        // Only then: with the runtime loaded, a zero frame is what the app published, and is kept.
        val frame = if (!runtime && (published.width <= 0 || published.height <= 0)) view?.let(::screenFrame) ?: published else published
        val traits = handle.accessibilityTraits
        val editable = handle is UITextField || handle is UITextView
        val clickable = traits and UIAccessibilityTraitButton != 0uL || traits and UIAccessibilityTraitLink != 0uL ||
            (handle is UIControl && handle.isEnabled())
        val text = when (handle) {
            is UITextField -> handle.text
            is UITextView -> handle.text
            is UILabel -> handle.text
            else -> null
        }
        return NodeData(
            className = handle.`class`()?.let { NSStringFromClass(it) }.orEmpty(),
            bounds = frame,
            text = text,
            description = handle.accessibilityLabel,
            hint = handle.accessibilityHint ?: (handle as? UITextField)?.placeholder,
            clickable = clickable,
            focusable = handle.isAccessibilityElement() || (!runtime && (clickable || editable)),
            editable = editable,
            password = (handle as? UITextField)?.secureTextEntry == true,
            // A window's own `window` is nil; it is on screen when it is not hidden.
            visible = view?.let { !it.hidden && it.alpha > 0.0 && (it is UIWindow || it.window != null) } ?: true,
            important = !handle.accessibilityElementsHidden(),
            scrollable = handle is UIScrollView,
            // What the app's code names the view (a Compose testTag arrives here too), as Android's resource id.
            resourceId = identifier(handle),
        )
    }

    override fun childCount(handle: NSObject): Int = childrenOf(handle).size

    override fun child(handle: NSObject, index: Int): NSObject? = childrenOf(handle).getOrNull(index)

    /** iOS has no label-node link: a field's label is its accessibility label or placeholder, read from the node itself. */
    override fun hasLabelNode(handle: NSObject): Boolean = false

    /** The reading order is the children's order (the `accessibilityElements` array); no before or after hints. */
    override fun traversalBefore(handle: NSObject): NSObject? = null

    override fun traversalAfter(handle: NSObject): NSObject? = null

    private fun childrenOf(handle: NSObject): List<NSObject> = children.getOrPut(handle) {
        if (handle is UIApplication) return@getOrPut windowsInFront()
        if (!reachable(handle)) return@getOrPut emptyList()
        val elements = handle.accessibilityElements?.filterIsInstance<NSObject>()
        // An empty list is what a SwiftUI hosting view answers while the accessibility runtime is not loaded
        // (iOS 18.2 without VoiceOver); its subviews, such as a hosted UIKit screen, are still there to read.
        // With the runtime loaded, an empty list hides the children, as it does from VoiceOver.
        if (elements != null && (elements.isNotEmpty() || runtime)) return@getOrPut elements
        (handle as? UIView)?.subviews.orEmpty().filterIsInstance<NSObject>()
    }

    /**
     * `accessibilityIdentifier`, asked by selector: UIKit's views and SwiftUI's nodes answer it, but a Kotlin
     * cast to `UIAccessibilityIdentification`, the protocol that declares it, fails on them.
     */
    private fun identifier(handle: NSObject): String? {
        if (!handle.respondsToSelector(identifierSelector)) return null
        return (handle.performSelector(identifierSelector) as? String)?.takeIf { it.isNotEmpty() }
    }

    private fun pixels(rect: CValue<CGRect>): Bounds = rect.useContents {
        Bounds(
            (origin.x * scale).roundToInt(),
            (origin.y * scale).roundToInt(),
            ((origin.x + size.width) * scale).roundToInt(),
            ((origin.y + size.height) * scale).roundToInt(),
        )
    }

    /** [view]'s bounds in screen coordinates, as accessibilityFrame gives them; null when it is in no window. */
    private fun screenFrame(view: UIView): Bounds? {
        val window = view as? UIWindow ?: view.window ?: return null
        return pixels(view.convertRect(view.bounds, toCoordinateSpace = window.screen.coordinateSpace))
    }

    /** Whether VoiceOver can reach anything inside [handle]: UIKit hides a hidden view's subviews with it. */
    private fun reachable(handle: NSObject): Boolean {
        if (handle.accessibilityElementsHidden()) return false
        val view = handle as? UIView ?: return true
        return !view.hidden && view.alpha > 0.0
    }

    private fun windowsInFront(): List<NSObject> {
        val windows = UIApplication.sharedApplication.connectedScenes
            .filterIsInstance<UIWindowScene>()
            .flatMap { it.windows.filterIsInstance<UIWindow>() }
        return windows.sortedByDescending { it.windowLevel }
    }
}

/**
 * Whether UIKit's accessibility runtime answers: a window on screen has an accessibility frame. Without an
 * assistive technology some iOS versions (18.2 on the simulator) do not load it, and then every frame is
 * zero and no view is an accessibility element.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun runtimeLoaded(window: UIWindow): Boolean =
    window.accessibilityFrame.useContents { size.width > 0.0 && size.height > 0.0 } ||
        window.bounds.useContents { size.width <= 0.0 || size.height <= 0.0 }
