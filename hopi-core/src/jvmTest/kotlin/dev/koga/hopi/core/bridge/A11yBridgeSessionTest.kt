package dev.koga.hopi.core.bridge

import dev.koga.hopi.core.a11y.A11yController
import dev.koga.hopi.core.a11y.A11yHook
import dev.koga.hopi.core.a11y.A11yReply
import dev.koga.hopi.core.json.parseJsonTree
import dev.koga.hopi.core.store.HopiStore
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel

/** `a11y.audit` and `a11y.tree` over a real [BridgeSession] (docs/design/accessibility-audit.md). */
class A11yBridgeSessionTest {
    private val storeExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val storeScope = CoroutineScope(SupervisorJob() + storeExecutor.asCoroutineDispatcher())
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = HopiStore(100, 1L shl 20, storeScope)

    private class FakeController(var reply: A11yReply? = null) : A11yController {
        var audits = 0
        var trees = 0

        override fun audit(): A11yReply {
            audits++
            return reply ?: A11yReply.Line("""{"type":"a11y","status":"ok","findings":[]}""")
        }

        override fun tree(): A11yReply {
            trees++
            return reply ?: A11yReply.Line("""{"type":"a11yTree","status":"ok","tree":[]}""")
        }
    }

    @BeforeTest
    fun setUp() = A11yHook.reset()

    @AfterTest
    fun tearDown() {
        A11yHook.reset()
        sessionScope.cancel()
        storeScope.cancel()
        storeExecutor.shutdownNow()
    }

    private fun serve(): MemoryConnection {
        val connection = MemoryConnection()
        thread(name = "test-a11y-session") { BridgeSession(connection, store, BridgeInfo("dev.koga.sample", "jvm"), null, sessionScope).run() }
        return connection
    }

    private fun MemoryConnection.request(line: String): Map<String, Any?> {
        send(line)
        val reply = nextLine()
        return assertNotNull(parseJsonTree(reply, Int.MAX_VALUE, 8), reply)
    }

    private fun assertError(code: BridgeError, reply: Map<String, Any?>, containing: String) {
        assertEquals("error", reply["type"], "$reply")
        assertEquals(code.name, reply["code"], "$reply")
        assertTrue(containing in (reply["message"] as String), "$reply")
    }

    @Test
    fun nothingOnScreenIsReadBeforeHello() {
        val controller = FakeController()
        A11yHook.register(controller)
        val connection = serve()
        assertError(BridgeError.BAD_REQUEST, connection.request("""{"cmd":"a11y.audit"}"""), "hello first")
        assertError(BridgeError.BAD_REQUEST, connection.request("""{"cmd":"a11y.tree"}"""), "hello first")
        assertEquals(0, controller.audits + controller.trees)
    }

    @Test
    fun helloSaysWhetherTheAuditIsThere() {
        assertEquals(false, serve().request("""{"cmd":"hello"}""")["a11y"])
        A11yHook.register(FakeController())
        assertEquals(true, serve().request("""{"cmd":"hello"}""")["a11y"])
    }

    @Test
    fun withoutTheModuleTheCommandsAreUnsupported() {
        val connection = serve()
        connection.request("""{"cmd":"hello"}""")
        assertError(BridgeError.UNSUPPORTED, connection.request("""{"cmd":"a11y.audit"}"""), "no hopi-a11y")
        assertError(BridgeError.UNSUPPORTED, connection.request("""{"cmd":"a11y.tree"}"""), "no hopi-a11y")
    }

    @Test
    fun eachCommandAnswersWithTheControllersLine() {
        val controller = FakeController()
        A11yHook.register(controller)
        val connection = serve()
        connection.request("""{"cmd":"hello"}""")
        assertEquals("a11y", connection.request("""{"cmd":"a11y.audit"}""")["type"])
        assertEquals("a11yTree", connection.request("""{"cmd":"a11y.tree"}""")["type"])
        assertEquals(1, controller.audits)
        assertEquals(1, controller.trees)
    }

    @Test
    fun whatTheDeviceCannotDoIsAnError() {
        val controller = FakeController()
        A11yHook.register(controller)
        val connection = serve()
        connection.request("""{"cmd":"hello"}""")
        controller.reply = A11yReply.Unsupported("needs API 34")
        assertError(BridgeError.UNSUPPORTED, connection.request("""{"cmd":"a11y.audit"}"""), "needs API 34")
        controller.reply = A11yReply.NoScreen("no screen")
        assertError(BridgeError.NOT_FOUND, connection.request("""{"cmd":"a11y.tree"}"""), "no screen")
        controller.reply = A11yReply.Busy("main thread")
        assertError(BridgeError.LIMIT, connection.request("""{"cmd":"a11y.audit"}"""), "main thread")
    }
}
