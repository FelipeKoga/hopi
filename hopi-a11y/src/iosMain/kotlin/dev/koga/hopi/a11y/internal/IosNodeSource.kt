package dev.koga.hopi.a11y.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.darwin.NSObject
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
internal class IosNodeSource(private val scale: Float) : NodeSource<NSObject> {
    /** Children read once per node, so the walk's per-child reads do not copy the list again. */
    private val children = HashMap<NSObject, List<NSObject>>()

    override fun data(handle: NSObject): NodeData {
        val view = handle as? UIView
        val frame = handle.accessibilityFrame.useContents {
            Bounds(
                (origin.x * scale).roundToInt(),
                (origin.y * scale).roundToInt(),
                ((origin.x + size.width) * scale).roundToInt(),
                ((origin.y + size.height) * scale).roundToInt(),
            )
        }
        val traits = handle.accessibilityTraits
        val editable = handle is UITextField || handle is UITextView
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
            clickable = traits and UIAccessibilityTraitButton != 0uL || traits and UIAccessibilityTraitLink != 0uL ||
                (handle is UIControl && handle.isEnabled()),
            focusable = handle.isAccessibilityElement(),
            editable = editable,
            password = (handle as? UITextField)?.secureTextEntry == true,
            // A window's own `window` is nil; it is on screen when it is not hidden.
            visible = view?.let { !it.hidden && it.alpha > 0.0 && (it is UIWindow || it.window != null) } ?: true,
            important = !handle.accessibilityElementsHidden(),
            scrollable = handle is UIScrollView,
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
        val elements = handle.accessibilityElements ?: (handle as? UIView)?.subviews
        elements.orEmpty().filterIsInstance<NSObject>()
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
