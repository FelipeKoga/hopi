package dev.koga.hopi.a11y.internal

import android.annotation.TargetApi
import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

/**
 * The platform tree of one window, read in the app's own process. That is public from API 34 only,
 * so it is only created behind that check.
 */
@TargetApi(34)
internal class AndroidNodeSource : NodeSource<AccessibilityNodeInfo> {
    private val rect = Rect()

    /** The root of [decor]'s tree, allowed to read its children. */
    fun root(decor: View): AccessibilityNodeInfo {
        val root = decor.createAccessibilityNodeInfo()
        AccessibilityNodeInfo::class.java
            .getMethod("setQueryFromAppProcessEnabled", View::class.java, Boolean::class.javaPrimitiveType)
            .invoke(root, decor, true)
        return root
    }

    override fun data(handle: AccessibilityNodeInfo): NodeData {
        handle.getBoundsInScreen(rect)
        val bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom)
        return NodeData(
            className = handle.className?.toString().orEmpty(),
            bounds = bounds,
            // An empty field reports its hint as its text.
            text = if (handle.isShowingHintText) null else handle.text?.toString(),
            description = handle.contentDescription?.toString(),
            hint = handle.hintText?.toString(),
            clickable = handle.isClickable || handle.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK },
            focusable = handle.isFocusable || handle.isScreenReaderFocusable,
            editable = handle.isEditable,
            password = handle.isPassword,
            visible = handle.isVisibleToUser,
            important = handle.isImportantForAccessibility,
            scrollable = handle.isScrollable,
            touchRegions = touchRegions(handle, bounds),
            resourceId = handle.viewIdResourceName?.takeIf { it.isNotEmpty() },
        )
    }

    /** `TouchDelegate` rectangles are in the delegating view's coordinates. */
    private fun touchRegions(handle: AccessibilityNodeInfo, bounds: Bounds): List<Bounds> {
        val info = handle.touchDelegateInfo ?: return emptyList()
        return List(info.regionCount) { i ->
            val region = info.getRegionAt(i).bounds
            Bounds(bounds.left + region.left, bounds.top + region.top, bounds.left + region.right, bounds.top + region.bottom)
        }
    }

    override fun childCount(handle: AccessibilityNodeInfo): Int = handle.childCount

    // No prefetching: it would read many nodes inside one call, past the slice.
    override fun child(handle: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? = handle.getChild(index, 0)

    override fun hasLabelNode(handle: AccessibilityNodeInfo): Boolean = handle.labeledBy != null

    override fun traversalBefore(handle: AccessibilityNodeInfo): AccessibilityNodeInfo? = handle.traversalBefore

    override fun traversalAfter(handle: AccessibilityNodeInfo): AccessibilityNodeInfo? = handle.traversalAfter
}
