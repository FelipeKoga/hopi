package dev.koga.hopi.cli

import dev.koga.hopi.connect.CliException
import dev.koga.hopi.connect.ExitCode
import dev.koga.hopi.core.a11y.A11yController
import dev.koga.hopi.core.a11y.A11yHook
import dev.koga.hopi.core.a11y.A11yReply
import dev.koga.hopi.core.bridge.JvmAgentBridge
import dev.koga.hopi.core.store.HopiStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `hopi a11y` and `hopi a11y tree`: parsing, and end to end against the real JVM bridge. */
class A11yCliTest {
    private val root: Path = Files.createTempDirectory("hopi-cli-a11y")
    private val bridge = JvmAgentBridge.start(HopiStore.default, root.resolve("bridge"), app = APP)

    @BeforeTest
    fun setUp() = A11yHook.reset()

    @AfterTest
    fun tearDown() {
        A11yHook.reset()
        bridge.close()
        root.toFile().deleteRecursively()
    }

    private fun parse(vararg argv: String): CliArgs = assertIs<Invocation.Run>(parseInvocation(argv.toList())).args

    private fun cli(vararg argv: String): CliRun {
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val environment = CliEnvironment(stdout, stderr, FakeProcessRunner(), emptyMap(), "/home/test", isMac = false, isExecutable = { false }, RecordingShutdownHooks(), 10_000, ByteArrayInputStream(ByteArray(0)))
        val code = runCli(argv.toList() + listOf("--bridge-file", bridge.bridgeFile.toString()), environment)
        return CliRun(code, stdout.toString(Charsets.UTF_8), stderr.toString(Charsets.UTF_8))
    }

    private fun register(audit: A11yReply, tree: A11yReply = audit) = A11yHook.register(object : A11yController {
        override fun audit() = audit
        override fun tree() = tree
    })

    @Test
    fun parsesBothCommands() {
        assertEquals(Command.A11yAudit, parse("a11y", "--app", "a.b").command)
        assertEquals(Command.A11yTree, parse("a11y", "tree", "--app", "a.b", "--json").command)
        assertTrue(!parse("a11y", "--app", "a.b").command.isPerfCommand)
        for (argv in listOf(listOf("a11y", "trees"), listOf("a11y", "--limit", "3"), listOf("a11y", "tree", "x"))) {
            assertEquals(ExitCode.USAGE, assertFailsWith<CliException> { parseInvocation(argv) }.exitCode)
        }
    }

    @Test
    fun auditPrintsFindingsAndTheRawLineWithJson() {
        register(A11yReply.Line(AUDIT))
        assertEquals(listOf(AUDIT), cli("a11y", "--json").lines)
        val run = cli("a11y")
        assertEquals(ExitCode.OK, run.exitCode, run.toString())
        assertEquals(
            listOf(
                "MainActivity: 1 finding in 12 nodes (30 ms, 7.5 ms on the main thread)",
                "truncated: the walk stopped at the node limit, so this is not the whole screen",
                "unread: at least 3 more not read because the screen changed, so this is not the whole screen",
                "error    missing label    ImageButton  [0,0,126,126]",
                "    This image can be tapped and has no label description=\"\\u001b[31m\" id=dev.koga.hopi.sample:id/fab",
                "    at FrameLayout/ImageButton[0] (node 0)",
            ),
            run.lines,
        )
    }

    @Test
    fun focusOrderWithoutAScreenReaderCarriesANote() {
        val reply = """{"type":"a11y","status":"ok","screen":"S","nodes":2,"truncated":false,"screenReader":false,"findings":[{"check":"focusOrder","severity":"warning","message":"m","class":"android.view.View","bounds":[0,0,1,1],"path":"p"}]}"""
        register(A11yReply.Line(reply))
        assertTrue(cli("a11y").lines.any { "TalkBack" in it })
        A11yHook.reset()
        register(A11yReply.Line(reply.replace("\"screenReader\":false", "\"screenReader\":true")))
        assertTrue(cli("a11y").lines.none { "TalkBack" in it })
    }

    @Test
    fun anIosWalkCarriesTheVoiceOverNoteAndNoTalkBackNote() {
        val reply = """{"type":"a11y","status":"ok","screen":"S","nodes":2,"truncated":false,"scope":"all-windows","screenReader":false,"findings":[{"check":"focusOrder","severity":"warning","message":"m","class":"UIButton","bounds":[0,0,1,1],"path":"p"}]}"""
        register(A11yReply.Line(reply))
        val lines = cli("a11y").lines
        assertTrue(lines.any { "VoiceOver is off" in it }, lines.toString())
        assertTrue(lines.none { "TalkBack" in it }, lines.toString())
    }

    @Test
    fun unreadNodesAreShownWhenNoLimitWasReached() {
        val note = "unread: at least 2 more not read because the screen changed, so this is not the whole screen"
        val audit = """{"type":"a11y","status":"ok","screen":"S","nodes":2,"truncated":false,"unread":2,"findings":[]}"""
        val tree = """{"type":"a11yTree","status":"ok","screen":"S","nodes":0,"truncated":false,"unread":2,"tree":[]}"""
        register(A11yReply.Line(audit), A11yReply.Line(tree))
        for (run in listOf(cli("a11y"), cli("a11y", "tree"))) {
            assertTrue(note in run.lines, run.toString())
            assertTrue(run.lines.none { it.startsWith("truncated") }, run.toString())
        }
    }

    @Test
    fun treeIndentsByDepth() {
        register(A11yReply.Unsupported("unused"), A11yReply.Line(TREE))
        val run = cli("a11y", "tree")
        assertEquals(ExitCode.OK, run.exitCode, run.toString())
        assertEquals(
            listOf(
                "MainActivity: 2 nodes (3 ms, 1.0 ms on the main thread)",
                "FrameLayout [0,0,1080,2400] node 0",
                "  Button \"Save\" id=dev.koga.hopi.sample:id/save clickable focusable [0,0,200,126] node 1",
            ),
            run.lines,
        )
        assertEquals(listOf(TREE), cli("a11y", "tree", "--json").lines)
    }

    @Test
    fun failuresMapToExitCodes() {
        val absent = cli("a11y")
        assertEquals(ExitCode.UNSUPPORTED, absent.exitCode, absent.toString())
        assertTrue("hopi-a11y" in absent.stderr, absent.stderr)
        for ((reply, code) in listOf(
            A11yReply.Unsupported("needs Android 14") to ExitCode.UNSUPPORTED,
            A11yReply.NoScreen("no screen is in front") to ExitCode.NOT_FOUND,
            A11yReply.Busy("the main thread did not answer") to ExitCode.REJECTED,
        )) {
            A11yHook.reset() // the first registration wins
            register(reply)
            assertEquals(code, cli("a11y").exitCode)
            assertEquals(code, cli("a11y", "tree").exitCode)
        }
    }

    private companion object {
        const val APP = "dev.koga.hopi.test"
        const val AUDIT = """{"type":"a11y","status":"ok","screen":"MainActivity","nodes":12,"truncated":true,"truncatedBy":"nodes","unread":3,"ms":30,"mainMs":7.5,"slices":2,"findings":[{"node":0,"check":"missingLabel","severity":"error","message":"This image can be tapped and has no label","class":"android.widget.ImageButton","bounds":[0,0,126,126],"resourceId":"dev.koga.hopi.sample:id/fab","description":"\u001b[31m","path":"FrameLayout/ImageButton[0]"}]}"""
        const val TREE = """{"type":"a11yTree","status":"ok","screen":"MainActivity","nodes":2,"truncated":false,"ms":3,"mainMs":1.0,"tree":[{"id":0,"parent":-1,"depth":0,"class":"android.widget.FrameLayout","bounds":[0,0,1080,2400],"flags":[]},{"id":1,"parent":0,"depth":1,"class":"android.widget.Button","bounds":[0,0,200,126],"resourceId":"dev.koga.hopi.sample:id/save","text":"Save","flags":["clickable","focusable"]}]}"""
    }
}
