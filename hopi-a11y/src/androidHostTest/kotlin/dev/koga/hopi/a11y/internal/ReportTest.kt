package dev.koga.hopi.a11y.internal

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReportTest {
    private fun walked(root: Fake, truncated: String? = null): Walk =
        Walk(walk(root), truncated, 0, 2, 5_000_000, 4_100_000, 21_000_000, 1f, false, "com.example.Main")

    private val screen = node(
        className = "android.widget.FrameLayout",
        children = listOf(
            node(top = 0, className = "android.widget.EditText", editable = true, password = true, text = "hunter2", description = "Password"),
            node(top = 200, className = "android.widget.ImageButton", clickable = true),
        ),
    )

    @Test
    fun theAuditIsOneLineWithEachFindingsClassBoundsAndPath() {
        val walk = walked(screen)
        val line = Report.audit(walk, Checks.run(walk.nodes, 1f, false))
        assertFalse('\n' in line)
        assertTrue(line.startsWith("""{"type":"a11y","status":"ok","screen":"com.example.Main","nodes":3,"truncated":false,"ms":21,"mainMs":5,"slices":2,"maxSliceMs":4.1,"""), line)
        assertContains(line, """"check":"missingLabel","severity":"error"""")
        assertContains(line, """"class":"android.widget.ImageButton","bounds":[0,200,100,300],"path":"FrameLayout/ImageButton[1]"""")
    }

    @Test
    fun theReplyCarriesTheScopeTheHostsKeyOn() {
        // The CLI and the viewer pick the VoiceOver or the TalkBack note, and the focused-window warning, by this value.
        val android = Walk(walk(screen), null, 0, 1, 0, 0, 0, 1f, false, "com.example.Main")
        assertContains(Report.audit(android, emptyList()), "\"scope\":\"activity-window\"")
        val ios = Walk(walk(screen), null, 0, 1, 0, 0, 0, 1f, false, "Main", scope = "all-windows")
        assertContains(Report.audit(ios, emptyList()), "\"scope\":\"all-windows\"")
        assertContains(Report.tree(ios), "\"scope\":\"all-windows\"")
    }

    @Test
    fun theReplySaysWhetherAScreenReaderWasOn() {
        for (on in listOf(true, false)) {
            val walk = Walk(walk(screen), null, 0, 1, 0, 0, 0, 1f, false, "com.example.Main", screenReader = on)
            assertContains(Report.audit(walk, emptyList()), "\"screenReader\":$on")
            assertContains(Report.tree(walk), "\"screenReader\":$on")
        }
    }

    @Test
    fun aPasswordsTextIsNeverWritten() {
        val walk = walked(screen)
        val findings = Checks.run(walk.nodes, 1f, false)
        for (line in listOf(Report.audit(walk, findings), Report.tree(walk), Report.logLine(walk, findings))) {
            assertFalse("hunter2" in line, line)
        }
        assertContains(Report.tree(walk), """"description":"Password","flags":["editable","password"]""")
    }

    @Test
    fun theLogLineHasNoScreenTextAndFitsALogcatLine() {
        val children = List(200) { node(top = it * 100, className = "android.widget.Button", clickable = true, width = 10, description = "secret$it") }
        val walk = walked(node(children = children), truncated = "time")
        val findings = Checks.run(walk.nodes, 1f, false)
        val line = Report.logLine(walk, findings)
        assertEquals(200, findings.size)
        assertTrue(line.length < 4_000, "${line.length}")
        assertFalse("secret" in line)
        assertContains(line, """"truncated":true,"truncatedBy":"time"""")
        assertContains(line, """"findingCount":200""")
        assertContains(line, """"omitted":""")
    }

    @Test
    fun theTreeListsNodesWithTheirParentsAndFlags() {
        val line = Report.tree(walked(screen))
        assertContains(line, """{"type":"a11yTree","status":"ok"""")
        assertContains(line, """"tree":[{"id":0,"parent":-1,"depth":0,"class":"android.widget.FrameLayout"""")
        assertContains(line, """{"id":2,"parent":0,"depth":1,"class":"android.widget.ImageButton","bounds":[0,200,100,300],"flags":["clickable","focusable"]}""")
    }

    @Test
    fun aFindingNamesItsNodeInTheTreeAndTheViewIdWhenThereIsOne() {
        val root = node(
            className = "android.widget.FrameLayout",
            children = listOf(
                node(top = 0, className = "android.widget.Button", resourceId = "dev.koga.hopi.sample:id/save", children = listOf(node(width = 10, top = 0))),
                node(top = 200, className = "android.widget.ImageButton", clickable = true),
            ),
        )
        val walk = walked(root)
        val findings = Checks.run(walk.nodes, 1f, false)
        val audit = Report.audit(walk, findings)
        val tree = Report.tree(walk)
        // The image button is node 3 in the tree: the finding carries that index, and the tree the same index.
        assertContains(audit, """{"node":3,"check":"missingLabel"""")
        assertContains(tree, """{"id":3,"parent":0,"depth":1,"class":"android.widget.ImageButton"""")
        assertContains(tree, """"resourceId":"dev.koga.hopi.sample:id/save"""")
        assertFalse("resourceId" in Report.tree(walked(screen)), "a node with no id writes no resourceId")
    }

    @Test
    fun longTextIsCut() {
        val line = Report.tree(walked(node(text = "x".repeat(500))))
        assertContains(line, "x".repeat(200) + "…\"")
        assertFalse("x".repeat(201) in line)
    }
}
