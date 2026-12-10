package dev.koga.hopi.a11y.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WalkerTest {
    private fun flat(children: Int) = node(clickable = true, children = List(children) { node() })

    private fun run(walker: Walker<Fake>): Walker<Fake> {
        while (!walker.slice()) Unit
        return walker
    }

    @Test
    fun nodesComeInPreOrderWithTheirParents() {
        val nodes = walk(node(children = listOf(node(text = "a", children = listOf(node(text = "b"))), node(text = "c"))))
        assertEquals(listOf(null, "a", "b", "c"), nodes.map { it.data.text })
        assertEquals(listOf(-1, 0, 1, 0), nodes.map { it.parent })
        assertEquals(listOf(0, 0, 0, 1), nodes.map { it.childIndex })
        assertTrue(nodes.all { it.complete })
    }

    @Test
    fun aSliceStopsAfterFourMillisecondsAndOvershootsByAtMostOneRead() {
        val source = FakeSource(readNanos = 1_500_000)
        val walker = Walker(source, flat(10), clock = { source.now })
        assertFalse(walker.slice())
        // 1.5, 3, 4.5 ms: the third read passes the slice's end and is the last.
        assertEquals(3, source.reads)
        assertEquals(4_500_000, walker.longestSliceNanos)
        run(walker)
        assertEquals(11, walker.nodes.size)
        assertEquals(4, walker.slices)
        assertNull(walker.truncated)
        assertEquals(15_000_000, walker.busyNanos)
    }

    @Test
    fun aReadSlowerThanASliceIsTheSlicesOnlyRead() {
        val source = FakeSource(readNanos = 9_000_000)
        val walker = Walker(source, flat(2), clock = { source.now })
        walker.slice()
        assertEquals(1, source.reads)
    }

    @Test
    fun theNodeCapEndsTheWalkAsTruncated() {
        val source = FakeSource()
        val walker = run(Walker(source, flat(2_500), clock = { 0 }))
        assertEquals("nodes", walker.truncated)
        assertEquals(2_000, walker.nodes.size)
        assertEquals(1_999, source.reads)
        // The root's subtree is cut, so whether it has a label is not known.
        assertFalse(walker.nodes[0].complete)
        assertEquals(emptyList(), Checks.run(walker.nodes, 1f, false).filter { it.check == Check.MissingLabel })
    }

    @Test
    fun exactlyTheCapIsAWholeTree() {
        val walker = run(Walker(FakeSource(), flat(1_999), clock = { 0 }))
        assertNull(walker.truncated)
        assertEquals(2_000, walker.nodes.size)
    }

    @Test
    fun theWallLimitEndsTheWalkAsTruncated() {
        val source = FakeSource()
        val walker = Walker(source, flat(100), clock = { source.now })
        source.now = 10_000_000_000
        run(walker)
        assertEquals("time", walker.truncated)
        assertEquals(0, source.reads)
        assertEquals(1, walker.nodes.size)
    }

    @Test
    fun theWallLimitCountsTheTimeBetweenSlices() {
        val source = FakeSource(readNanos = 5_000_000)
        val walker = Walker(source, flat(100), clock = { source.now })
        walker.slice()
        source.now += 10_000_000_000
        assertTrue(walker.slice())
        assertEquals("time", walker.truncated)
        assertEquals(1, source.reads)
    }

    @Test
    fun aNodeThatWentAwayIsCountedAndItsAncestorsAreIncomplete() {
        val walker = run(Walker(FakeSource(), node(children = listOf(node(clickable = true, children = listOf<Fake?>(null)), node())), clock = { 0 }))
        assertEquals(1, walker.unread)
        assertEquals(listOf(false, false, true), walker.nodes.map { it.complete })
        assertEquals(emptyList(), Checks.run(walker.nodes, 1f, false).filter { it.check == Check.MissingLabel })
    }
}
