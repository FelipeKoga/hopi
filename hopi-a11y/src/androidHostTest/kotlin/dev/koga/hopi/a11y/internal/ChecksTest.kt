package dev.koga.hopi.a11y.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChecksTest {
    private fun findings(vararg children: Fake, density: Float = 1f, rtl: Boolean = false): List<Pair<Check, Int>> =
        Checks.run(walk(node(width = 1000, height = 2000, children = children.toList())), density, rtl).map { it.check to it.node }

    @Test
    fun aClickableWithNoTextOrDescriptionIsMissingALabel() {
        assertEquals(listOf(Check.MissingLabel to 1), findings(node(clickable = true, className = "android.widget.ImageButton")))
        assertEquals(emptyList(), findings(node(clickable = true, description = "Close")))
        assertEquals(emptyList(), findings(node(clickable = true, text = "Close")))
        assertEquals(emptyList(), findings(node(clickable = false)))
        assertEquals(emptyList(), findings(node(clickable = true, visible = false)))
        assertEquals(emptyList(), findings(node(clickable = true, important = false)))
    }

    @Test
    fun theLabelMayBeInADescendantThatIsNotItsOwnControl() {
        // A Compose button: the text is in a child node.
        assertEquals(emptyList(), findings(node(clickable = true, children = listOf(node(children = listOf(node(text = "Save")))))))
        // A child that is a control of its own does not label its parent.
        val nested = node(clickable = true, children = listOf(node(top = 10, text = "Delete", clickable = true)))
        assertEquals(listOf(Check.MissingLabel to 1), findings(nested))
    }

    @Test
    fun anImageIsNamedSoInTheMessage() {
        val walked = walk(node(children = listOf(node(clickable = true, className = "android.widget.ImageView"))))
        assertEquals("clickable image has no text or content description", Checks.run(walked, 1f, false).single().message)
    }

    @Test
    fun aTargetUnder48dpOnEitherSideIsAWarning() {
        assertEquals(listOf(Check.TouchTarget to 1), findings(node(width = 47, height = 48, text = "a", clickable = true)))
        assertEquals(listOf(Check.TouchTarget to 1), findings(node(width = 48, height = 47, text = "a", clickable = true)))
        assertEquals(emptyList(), findings(node(width = 48, height = 48, text = "a", clickable = true)))
        assertEquals(emptyList(), findings(node(width = 10, height = 10, text = "a")))
        assertEquals("warning", Check.TouchTarget.severity)
        // 48 dp at density 2.625 is 126 px.
        assertEquals(emptyList(), findings(node(width = 126, height = 126, text = "a", clickable = true), density = 2.625f))
        assertEquals(listOf(Check.TouchTarget to 1), findings(node(width = 125, height = 126, text = "a", clickable = true), density = 2.625f))
    }

    /** iOS: UIKit points, Apple's 44 pt minimum, the message in pt. Same check, other threshold. */
    @Test
    fun onIosTheTargetIsFortyFourPointsAndTheMessageSaysPt() {
        fun ios(width: Int, height: Int) = Checks.run(
            walk(node(width = 1000, height = 2000, children = listOf(node(width = width, height = height, text = "a", clickable = true)))),
            density = 1f, rtl = false, minTargetDp = 44, unit = "pt",
        )
        assertEquals(emptyList(), ios(44, 44).map { it.check })
        assertEquals(listOf(Check.TouchTarget), ios(43, 44).map { it.check })
        assertEquals(listOf(Check.TouchTarget), ios(44, 43).map { it.check })
        assertTrue(ios(43, 44).single().message.endsWith("below 44 x 44 pt"), ios(43, 44).single().message)
        // Android's default stays 48 dp: 44 is still under it.
        assertEquals(listOf(Check.TouchTarget to 1), findings(node(width = 44, height = 44, text = "a", clickable = true)))
    }

    /** iOS publishes some SwiftUI nodes with a zero frame until VoiceOver runs: not measured, so not a small target. */
    @Test
    fun aNodeWithNoFrameIsNotMeasuredSoItIsNoTarget() {
        assertEquals(emptyList(), findings(node(width = 0, height = 0, text = "a", clickable = true)))
        assertEquals(emptyList(), findings(node(width = 0, height = 60, text = "a", clickable = true)))
        assertEquals(emptyList(), findings(node(width = 60, height = 0, text = "a", clickable = true)))
    }

    @Test
    fun aTouchDelegateThatIsLargeEnoughCoversASmallTarget() {
        fun tree(region: Bounds) = node(touchRegions = listOf(region), children = listOf(node(left = 20, top = 20, width = 24, height = 24, text = "a", clickable = true)))
        assertEquals(emptyList(), findings(tree(Bounds(8, 8, 56, 56))))
        // Too small, or somewhere else.
        assertEquals(listOf(Check.TouchTarget to 2), findings(tree(Bounds(16, 16, 48, 48))))
        assertEquals(listOf(Check.TouchTarget to 2), findings(tree(Bounds(40, 40, 100, 100))))
    }

    @Test
    fun aSizeCutByAScrollingParentIsNotASmallTarget() {
        fun list(top: Int) = node(
            width = 400,
            height = 400,
            scrollable = true,
            children = listOf(node(left = 10, top = top, width = 200, height = 20, text = "row", clickable = true)),
        )
        assertEquals(emptyList(), findings(list(top = 380)))
        assertEquals(emptyList(), findings(list(top = 0)))
        assertEquals(listOf(Check.TouchTarget to 2), findings(list(top = 100)))
    }

    @Test
    fun anInputNeedsAHintADescriptionOrALabel() {
        assertEquals(listOf(Check.UnlabeledInput to 1), findings(node(editable = true, clickable = true)))
        // What was typed is not a label.
        assertEquals(listOf(Check.UnlabeledInput to 1), findings(node(editable = true, text = "typed")))
        assertEquals(emptyList(), findings(node(editable = true, hint = "Name")))
        assertEquals(emptyList(), findings(node(editable = true, description = "Name")))
        assertEquals(emptyList(), findings(node(editable = true, labelled = true)))
        // Compose's label is a child text node.
        assertEquals(emptyList(), findings(node(editable = true, children = listOf(node(text = "Name")))))
    }

    @Test
    fun theLabelNodeIsOnlyAskedForWhenNothingElseNamesTheInput() {
        val source = FakeSource()
        val walker = Walker(source, node(children = listOf(node(editable = true, hint = "a"), node(editable = true), node())), clock = { 0 })
        while (!walker.slice()) Unit
        assertEquals(1, source.labelReads)
    }

    private fun pair(first: Pair<Int, Int>, second: Pair<Int, Int>) = arrayOf(
        node(left = first.first, top = first.second, width = 150, height = 150, text = "a", clickable = true),
        node(left = second.first, top = second.second, width = 150, height = 150, text = "b", clickable = true),
    )

    @Test
    fun aLaterControlHigherUpThanTheToleranceIsOutOfOrder() {
        assertEquals(listOf(Check.FocusOrder to 2), findings(*pair(0 to 300, 0 to 100)))
        assertEquals(emptyList(), findings(*pair(0 to 100, 0 to 300)))
        // 8 dp is the same row, 9 is above.
        assertEquals(emptyList(), findings(*pair(0 to 108, 200 to 100)))
        assertEquals(listOf(Check.FocusOrder to 2), findings(*pair(0 to 109, 200 to 100)))
        assertEquals(emptyList(), findings(*pair(0 to 121, 200 to 100), density = 2.625f))
    }

    @Test
    fun aTitleCentredBesideATallerButtonSharesItsRow() {
        // The sample's top bar on iOS: a 26 px title centred beside a 48 px button whose top is 11 px higher.
        val title = node(left = 20, top = 77, width = 284, height = 26, text = "Items", focusable = true)
        val button = node(left = 308, top = 66, width = 86, height = 48, text = "Reload", clickable = true)
        assertEquals(emptyList(), findings(title, button))
        // Centres 9 dp apart are two rows: the later one, higher up, is out of order.
        val lower = node(left = 20, top = 86, width = 284, height = 26, text = "Items", focusable = true)
        assertEquals(listOf(Check.FocusOrder to 2), findings(lower, button))
    }

    @Test
    fun aTallPanelAndAControlCentredBesideItAreOneRow() {
        // A 400 px panel on the left, a 48 px control centred beside it: one row, read left to right.
        val panel = node(left = 0, top = 0, width = 200, height = 400, text = "Panel", focusable = true)
        val control = node(left = 220, top = 176, width = 80, height = 48, text = "Go", clickable = true)
        assertEquals(emptyList(), findings(panel, control))
        assertEquals(listOf(Check.FocusOrder to 2), findings(control, panel))
        // In a right-to-left layout the same row reads from the right.
        assertEquals(listOf(Check.FocusOrder to 2), findings(panel, control, rtl = true))
        assertEquals(emptyList(), findings(control, panel, rtl = true))
    }

    @Test
    fun withinARowTheOrderFollowsTheLayoutDirection() {
        assertEquals(listOf(Check.FocusOrder to 2), findings(*pair(200 to 100, 0 to 104)))
        assertEquals(emptyList(), findings(*pair(0 to 100, 200 to 104)))
        assertEquals(emptyList(), findings(*pair(200 to 100, 0 to 104), rtl = true))
        assertEquals(listOf(Check.FocusOrder to 2), findings(*pair(0 to 100, 200 to 104), rtl = true))
    }

    @Test
    fun onlyFocusableVisibleSiblingsAreOrdered() {
        val first = node(top = 300, text = "a", clickable = true)
        val label = node(top = 0, text = "title")
        val hidden = node(top = 0, text = "b", clickable = true, visible = false)
        assertEquals(emptyList(), findings(first, label, hidden))
        // A node in between that takes no focus does not hide the inversion.
        assertEquals(listOf(Check.FocusOrder to 3), findings(first, label, node(top = 100, text = "c", clickable = true)))
    }

    @Test
    fun aTraversalHintReordersWhatTheChildOrderSays() {
        // In screen order, but the lower button is to be read before the upper one.
        val top = node(top = 0, text = "a", clickable = true)
        val bottom = node(top = 200, text = "b", clickable = true)
        bottom.before = top
        assertEquals(listOf(Check.FocusOrder to 1), findings(top, bottom))
        bottom.before = null
        top.after = bottom
        assertEquals(listOf(Check.FocusOrder to 1), findings(top, bottom))
    }

    @Test
    fun hintsThatRestoreTheScreenOrderClearTheFinding() {
        // Declared bottom up, as Compose can be, and put right by a chain through a node that takes no focus.
        val bottom = node(top = 400, text = "c", clickable = true)
        val middle = node(top = 200, text = "b", clickable = true)
        val top = node(top = 0, text = "a", clickable = true)
        val between = node(top = 300, text = "label")
        top.before = middle
        middle.before = between
        between.before = bottom
        assertEquals(emptyList(), findings(bottom, middle, top, between))
    }

    @Test
    fun hintsThatGoInACircleKeepTheChildOrder() {
        val first = node(top = 200, text = "a", clickable = true)
        val second = node(top = 0, text = "b", clickable = true)
        first.before = second
        second.before = first
        assertEquals(listOf(Check.FocusOrder to 2), findings(first, second))
    }
}
