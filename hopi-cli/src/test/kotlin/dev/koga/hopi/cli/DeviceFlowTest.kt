package dev.koga.hopi.cli

import dev.koga.hopi.connect.BridgeClient
import dev.koga.hopi.connect.ExitCode
import dev.koga.hopi.connect.Platform
import dev.koga.hopi.connect.ProcessResult
import dev.koga.hopi.connect.ProcessRunner
import dev.koga.hopi.core.bridge.AgentBridgeServer
import dev.koga.hopi.core.bridge.BridgeInfo
import dev.koga.hopi.core.bridge.BridgeToken
import dev.koga.hopi.core.bridge.JvmAgentBridge
import dev.koga.hopi.core.model.CapturedBody
import dev.koga.hopi.core.model.HttpTransaction
import dev.koga.hopi.core.store.HopiStore
import dev.koga.hopi.fake.FakeUsbmuxd
import dev.koga.hopi.fake.FakeXcrun
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The adb and simctl flows with recorded subprocesses: a token-less bridge on loopback stands in
 * for adb's forward to the app's `LocalServerSocket`, and the iOS flow reads the `bridge.json` a
 * real bridge wrote into a fake app container. USB iPhones go through a fake usbmuxd on a Unix
 * socket of the test's own and a fake devicectl.
 */
class DeviceFlowTest {
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = HopiStore(scope = storeScope)
    private val closeables = mutableListOf<AutoCloseable>()
    private val root: Path = Files.createTempDirectory("hopi-cli-devices")

    @AfterTest
    fun tearDown() {
        closeables.asReversed().forEach { it.close() }
        storeScope.cancel()
        root.toFile().deleteRecursively()
    }

    private fun record(path: String = "/users"): HttpTransaction {
        val id = store.nextId()
        val transaction = HttpTransaction.pending(id, 1_700_000_000_000, "GET", "https://api.example.com$path", emptyList(), null)
            .completed(200, listOf("Content-Type" to "application/json"), CapturedBody("{}".encodeToByteArray(), 2, false, "application/json", null), 12, "HTTP/1.1")
        store.submit(transaction)
        runBlocking { withTimeout(10_000) { store.transactions.first { list -> list.any { it.id == id } } } }
        return transaction
    }

    /**
     * A bridge as an Android app serves it behind adb's forward: [key] its first line, [proof] in its
     * hello. A squatter has neither (null).
     */
    private fun androidBridge(app: String = APP, proof: String? = PROOF, key: BridgeToken? = BridgeToken.of(KEY)): Int {
        val listener = LoopbackListener()
        val server = AgentBridgeServer(listener, store, BridgeInfo(app, "android", proof), token = key)
        server.start()
        closeables += AutoCloseable { server.close() }
        return listener.port
    }

    private class Adb(
        private val devices: String,
        private val forwardList: () -> ProcessResult = { ProcessResult(1, "", "unexpected") },
        private val proof: () -> ProcessResult = { ok("$PROOF\n$KEY\n") },
        private val remove: () -> ProcessResult = { ok() },
        /** Host tools (lsof, ps) for APKSim detection: null answers "unexpected". */
        private val host: (List<String>) -> ProcessResult? = { null },
        private val forwardPort: () -> ProcessResult,
    ) {
        val runner = FakeProcessRunner { args ->
            host(args)?.let { return@FakeProcessRunner it }
            when {
                args == listOf("devices", "-l") -> ok(devices)
                args.size == 4 && args[2] == "forward" && args[3] == "--list" -> forwardList()
                args.size == 5 && args[2] == "forward" && args[3] == "tcp:0" -> forwardPort()
                args.size == 5 && args[2] == "forward" && args[3] == "--remove" -> remove()
                args.drop(2) == listOf("exec-out", "run-as", APP, "cat", "cache/hopi/$APP.proof") -> proof()
                else -> ProcessResult(1, "", "unexpected")
            }
        }
        val forwards get() = runner.calls.map { it.drop(1) }.filter { it.getOrNull(3) == "tcp:0" }
        val removals get() = runner.calls.map { it.drop(1) }.filter { it.getOrNull(3) == "--remove" }
        val proofReads get() = runner.calls.map { it.drop(1) }.filter { it.getOrNull(3) == "run-as" }
    }

    private fun android(vararg argv: String, adb: Adb, hooks: RecordingShutdownHooks = RecordingShutdownHooks(), apksimSockets: Path? = null) =
        runCapturing(
            *argv, processes = adb.runner, hooks = hooks, env = mapOf("ANDROID_HOME" to "/sdk"), executables = setOf(ADB),
            apksimSockets = apksimSockets ?: root, uid = UID,
        )

    @Test
    fun androidForwardsTheAppSocketAndRemovesTheForward() {
        val transaction = record()
        val port = androidBridge()
        val adb = Adb(fixture("adb-devices.txt")) { ok("$port\n") }
        val hooks = RecordingShutdownHooks()
        val run = android("list", "--app", APP, "--json", adb = adb, hooks = hooks)
        assertEquals(ExitCode.OK, run.exitCode, run.toString())
        val line = Json.parseToJsonElement(run.lines.single()).jsonObject
        assertEquals(transaction.id.toString(), line["id"]!!.jsonPrimitive.content)

        assertEquals(listOf(ADB.toString()), adb.runner.calls.map { it.first() }.distinct(), "adb is run by its absolute path")
        assertEquals(listOf(listOf("-s", "emulator-5554", "forward", "tcp:0", "localabstract:hopi.$APP")), adb.forwards)
        assertEquals(listOf(listOf("-s", "emulator-5554", "forward", "--remove", "tcp:$port")), adb.removals)
        assertEquals(listOf(listOf("-s", "emulator-5554", "exec-out", "run-as", APP, "cat", "cache/hopi/$APP.proof")), adb.proofReads)
        assertEquals(1, hooks.added.size)
        assertEquals(emptyList(), hooks.active, "the shutdown hook outlived the command")
        assertFalse(PROOF in run.stdout || PROOF in run.stderr || KEY in run.stdout || KEY in run.stderr, "a secret leaked")
    }

    @Test
    fun androidRefusesASocketWhoseHelloDoesNotProveItIsTheApp() {
        record()
        val impostor = "hopi: localabstract:hopi.$APP on emulator-5554 is not $APP's bridge"
        // Another app bound the name first and answers hello with the right app id, but no proof.
        val squatter = androidBridge(proof = null, key = null)
        val missing = android("list", "--app", APP, "--json", adb = Adb(fixture("adb-devices.txt")) { ok("$squatter\n") })
        assertEquals(ExitCode.NOT_REACHABLE, missing.exitCode, missing.toString())
        assertEquals("", missing.stdout, "a squatter's transactions reached stdout")
        // --json: the same message, as the error object's message.
        assertTrue(""""message":"${impostor.removePrefix("hopi: ")}""" in missing.stderr, missing.stderr)

        val guessed = androidBridge(proof = "0".repeat(64), key = null)
        val clearAdb = Adb(fixture("adb-devices.txt")) { ok("$guessed\n") }
        val wrong = android("clear", "--app", APP, adb = clearAdb)
        assertEquals(ExitCode.NOT_REACHABLE, wrong.exitCode, wrong.toString())
        assertTrue(wrong.stderr.startsWith(impostor), wrong.stderr)
        assertEquals(1, store.since(0).size, "clear reached an unverified bridge")
        assertFalse(PROOF in wrong.stderr)
        assertEquals(1, clearAdb.removals.size)
    }

    @Test
    fun androidSaysWhenTheProofCannotBeRead() {
        val port = androidBridge()
        val adb = Adb(
            fixture("adb-devices.txt"),
            proof = { ProcessResult(1, "run-as: package not debuggable: $APP\n", "") },
        ) { ok("$port\n") }
        val run = android("list", "--app", APP, adb = adb)
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode, run.toString())
        assertEquals(
            "hopi: cannot verify the bridge of $APP on emulator-5554: run-as $APP could not read its proof " +
                "(run-as: package not debuggable: $APP); the app must be a debuggable build whose bridge started " +
                "(another app may hold the socket name)\n",
            run.stderr,
        )
    }

    @Test
    fun androidRefusesUnsupportedRunAsWithoutEchoingEitherStream() {
        val adb = Adb(
            fixture("adb-devices.txt"),
            proof = { ProcessResult(1, "run-as: not supported by droidsim adbd $PROOF", KEY) },
        ) { ok("12345\n") }
        val run = android("list", "--app", APP, adb = adb)
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode)
        assertEquals("", run.stdout)
        assertTrue("could not detect APKSim" in run.stderr, run.stderr)
        assertFalse(PROOF in run.stderr || KEY in run.stderr)
        assertEquals(1, adb.removals.size)
    }

    @Test
    fun androidNeverEchoesPartialProofOutput() {
        val fragment = KEY.take(32)
        val adb = Adb(fixture("adb-devices.txt"), proof = { ProcessResult(0, fragment, PROOF) }) { ok("12345\n") }
        val run = android("list", "--app", APP, adb = adb)
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode)
        assertEquals("", run.stdout)
        assertTrue("the proof file is unreadable or malformed" in run.stderr, run.stderr)
        assertFalse(PROOF in run.stderr || fragment in run.stderr)
        assertEquals(1, adb.removals.size)
    }

    /**
     * A fake APKSim as the host sees it: adbd listening on [port], the engine of [instance] (pid
     * [pid]) running [app], the bridge's proof file under the run directory, and the engine's host
     * sockets: a decoy (another abstract name, which must never get a byte) and the one named after
     * `@hopi.<app>`, carrying the app's bridge.
     */
    private inner class FakeApksim(
        port: Int = 16191,
        instance: String = "probe",
        pid: Long = 4242,
        val app: String = APP,
        adbdCommand: String = "/opt/apksim/bin/apksim adbd --port $port --instance $instance",
        val sockets: Path = Files.createTempDirectory(Paths.get("/tmp"), "hs"),
        proof: String = PROOF,
        key: String = KEY,
    ) {
        private val run = root.resolve("home/.apksim/run/$instance")
        private val adbdPid = pid - 100
        val decoyBytes = java.util.concurrent.atomic.AtomicInteger(0)
        val host: (List<String>) -> ProcessResult? = { args ->
            when {
                args == listOf("-nP", "-t", "-a", "-iTCP@127.0.0.1:$port", "-sTCP:LISTEN") -> ok("$adbdPid\n")
                args == listOf("-A", "-o", "pid=,uid=,command=") -> ok(
                    "  $adbdPid $UID $adbdCommand\n" +
                        "  $pid $UID /opt/apksim/host/bin/apksim_engine --config $run/launcher.conf --set sysprop = a=b -- --run=$app --install=\n" +
                        "  ${pid + 1} $UID /opt/apksim/host/bin/apksim_engine --config ${root}/home/.apksim/run/other/launcher.conf -- --run=$app\n",
                )
                else -> null
            }
        }
        lateinit var server: AgentBridgeServer

        init {
            closeables += AutoCloseable { sockets.toFile().deleteRecursively() }
            val cache = run.resolve("data/data/$app/cache/hopi")
            Files.createDirectories(cache)
            Files.writeString(cache.resolve("$app.proof"), "$proof\n$key\n")
            Files.writeString(run.resolve("launcher.conf"), "")
            unixServer(sockets.resolve("ds-abs-$pid-0000000000000000.sock")) { client ->
                val buffer = java.nio.ByteBuffer.allocate(256)
                runCatching { decoyBytes.addAndGet(maxOf(0, client.read(buffer))) }
                client.close()
            }
            val listener = LoopbackListener()
            server = AgentBridgeServer(listener, store, BridgeInfo(app, "android", proof), token = BridgeToken.of(key))
            server.start()
            closeables += AutoCloseable { server.close() }
            unixServer(sockets.resolve("ds-abs-$pid-${fnv1a64("hopi.$app")}.sock")) { client -> pipe(client, listener.port) }
        }

        private fun pipe(client: java.nio.channels.SocketChannel, port: Int) {
            val tcp = java.net.Socket(BridgeClient.LOOPBACK, port)
            fun end() {
                runCatching { client.close() }
                runCatching { tcp.close() }
            }
            // Channel reads and writes directly: Channels' streams on one channel can block each other.
            thread(isDaemon = true) {
                val buffer = java.nio.ByteBuffer.allocate(8192)
                runCatching {
                    while (client.read(buffer.clear()) >= 0) tcp.getOutputStream().write(buffer.array(), 0, buffer.position())
                }
                end()
            }
            thread(isDaemon = true) {
                val bytes = ByteArray(8192)
                runCatching {
                    while (true) {
                        val n = tcp.getInputStream().read(bytes)
                        if (n < 0) break
                        val buffer = java.nio.ByteBuffer.wrap(bytes, 0, n)
                        while (buffer.hasRemaining()) client.write(buffer)
                    }
                }
                end()
            }
        }

        private fun unixServer(path: Path, serve: (java.nio.channels.SocketChannel) -> Unit) {
            val server = java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)
            server.bind(java.net.UnixDomainSocketAddress.of(path))
            closeables += AutoCloseable { server.close() }
            thread(isDaemon = true) {
                while (true) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { serve(client) }
                }
            }
        }
    }

    private fun droidsim(vararg ports: Int) = "List of devices attached\n" +
        ports.joinToString("") { "127.0.0.1:$it        device product:droidsim_x86_64 model:droidsim device:droidsim transport_id:$it\n" }

    @Test
    fun aDetectedApksimIsReachedThroughItsHostSocketWithoutAWarning() {
        val transaction = record()
        val apksim = FakeApksim()
        val adb = Adb(droidsim(16191), host = apksim.host) { ok("12345\n") }
        val run = android("list", "--app", APP, "--device", "127.0.0.1:16191", "--json", adb = adb, apksimSockets = apksim.sockets)
        assertEquals(ExitCode.OK, run.exitCode, run.toString())
        assertEquals(transaction.id.toString(), Json.parseToJsonElement(run.lines.single()).jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("", run.stderr)
        assertEquals(0, adb.forwards.size, "a forward was opened to APKSim")
        assertEquals(0, adb.proofReads.size, "run-as was tried on APKSim")
        assertEquals(0, apksim.decoyBytes.get(), "the key went to a socket other than the bridge's")
        // Without --app: apps finds it by the engine's package.
        val apps = android("apps", "--json", adb = Adb(droidsim(16191), host = apksim.host) { ok("12345\n") }, apksimSockets = apksim.sockets)
        assertEquals(ExitCode.OK, apps.exitCode, apps.toString())
        assertTrue("\"app\":\"$APP\"" in apps.stdout && "APKSim probe" in apps.stdout, apps.stdout)
        assertEquals("", apps.stderr)

        // A running engine with a mismatched proof must not be listed.
        Files.writeString(root.resolve("home/.apksim/run/probe/data/data/$APP/cache/hopi/$APP.proof"), "$KEY\n$KEY\n")
        val mismatch = android("apps", "--platform", "android", adb = Adb(droidsim(16191), host = apksim.host) { ok("12345\n") }, apksimSockets = apksim.sockets)
        assertEquals(ExitCode.NOT_REACHABLE, mismatch.exitCode)
        assertEquals("", mismatch.stdout)
    }

    /**
     * Two APKSim instances, each with its own app, reached by CLIs running at the same time (as two
     * worktrees or two agents do): every run reaches its own app only, none sees the other's
     * session, and stopping one instance's bridge leaves the other serving.
     */
    @Test
    fun twoApksimInstancesServeTheirOwnAppsToParallelClis() {
        record()
        val a = FakeApksim(port = 16191, instance = "a", pid = 5000)
        val b = FakeApksim(port = 16192, instance = "b", pid = 6000, app = OTHER_APP, sockets = a.sockets, proof = "d4".repeat(32), key = "e5".repeat(32))
        val host: (List<String>) -> ProcessResult? = { args ->
            if (args.firstOrNull() == "-A") {
                ok(a.host(args)!!.stdout + b.host(args)!!.stdout)
            } else {
                a.host(args) ?: b.host(args)
            }
        }
        fun run(serial: String, app: String, vararg extra: String) =
            android("list", "--app", app, "--device", serial, "--json", *extra, adb = Adb(droidsim(16191, 16192), host = host) { ok("1\n") }, apksimSockets = a.sockets)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val runs = (0 until 16).map { i ->
                val (serial, app) = if (i % 2 == 0) "127.0.0.1:16191" to APP else "127.0.0.1:16192" to OTHER_APP
                pool.submit<CliRun> { run(serial, app) }
            }.map { it.get(60, TimeUnit.SECONDS) }
            runs.forEach { assertEquals(ExitCode.OK, it.exitCode, it.toString()) }
            // Each instance only runs its own app: asking one for the other's is refused, not crossed.
            val crossed = run("127.0.0.1:16191", OTHER_APP)
            assertEquals(ExitCode.NOT_REACHABLE, crossed.exitCode, crossed.toString())
            assertTrue("$OTHER_APP is not running on APKSim instance a" in crossed.stderr, crossed.stderr)
            // apps lists both, each on its own instance.
            val apps = android("apps", "--json", adb = Adb(droidsim(16191, 16192), host = host) { ok("1\n") }, apksimSockets = a.sockets)
            assertTrue("APKSim a" in apps.stdout && "APKSim b" in apps.stdout && OTHER_APP in apps.stdout, apps.stdout)
            // Stopping a's bridge leaves b serving.
            a.server.close()
            assertEquals(ExitCode.NOT_REACHABLE, run("127.0.0.1:16191", APP).exitCode)
            assertEquals(ExitCode.OK, run("127.0.0.1:16192", OTHER_APP).exitCode)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun turningHostTrustOffRefusesADetectedApksim() {
        val apksim = FakeApksim()
        val adb = Adb(droidsim(16191), host = apksim.host) { ok("12345\n") }
        val run = android("list", "--app", APP, "--device", "127.0.0.1:16191", "--no-trust-host-simulator", adb = adb, apksimSockets = apksim.sockets)
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode, run.toString())
        assertTrue(run.stderr.startsWith("hopi: APKSim host trust is off (--no-trust-host-simulator): 127.0.0.1:16191"), run.stderr)
        assertEquals(0, adb.forwards.size)
        val none = android("apps", "--platform", "android", "--no-trust-host-simulator", adb = Adb(droidsim(16191), host = apksim.host) { ok("1\n") }, apksimSockets = apksim.sockets)
        assertEquals(ExitCode.NOT_REACHABLE, none.exitCode, none.toString())
        assertTrue(none.stderr.startsWith("hopi: APKSim host trust is off"), none.stderr)
    }

    @Test
    fun aDeviceThatOnlyLooksLikeApksimKeepsTheNormalFlow() {
        // Model droidsim on an emulator serial: no host check at all, the normal adb flow.
        val port = androidBridge()
        val emulator = Adb("List of devices attached\nemulator-5554 device product:droidsim_x86_64 model:droidsim device:droidsim\n") { ok("$port\n") }
        val normal = android("list", "--app", APP, "--device", "emulator-5554", adb = emulator)
        assertEquals(ExitCode.OK, normal.exitCode, normal.toString())
        assertFalse("warning" in normal.stderr, normal.stderr)
        assertEquals(1, emulator.forwards.size)
        assertTrue(emulator.runner.calls.none { it.first() == "/usr/sbin/lsof" || it.first() == "/bin/ps" })
        // A loopback droidsim serial whose listener is not APKSim's adbd: normal flow, no host trust.
        for (adbd in listOf("/usr/bin/nc -l 16191", "/opt/apksim/bin/apksim adbd --port 16191", "/opt/other/apksim adbd --instance missing")) {
            val apksim = FakeApksim(adbdCommand = adbd)
            val lookalike = Adb(droidsim(16191), host = apksim.host, proof = { ProcessResult(1, "", "run-as: unknown package") }) { ok("1\n") }
            val run = android("list", "--app", APP, "--device", "127.0.0.1:16191", adb = lookalike, apksimSockets = apksim.sockets)
            assertEquals(ExitCode.NOT_REACHABLE, run.exitCode, run.toString())
            assertFalse("warning" in run.stderr || "APKSim" in run.stderr, run.stderr)
            assertEquals(1, lookalike.forwards.size, adbd)
        }
    }

    @Test
    fun androidNeedsTheKeyAndSaysNotRunningWithoutTheFile() {
        record()
        // A bridge whose key the client does not have (the file holds another): closed before any byte.
        val port = androidBridge(key = BridgeToken.of("c3".repeat(32)))
        val run = android("list", "--app", APP, "--json", adb = Adb(fixture("adb-devices.txt")) { ok("$port\n") })
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode, run.toString())
        assertEquals("", run.stdout)
        // No file: the bridge is not running; the forward is removed.
        val absent = Adb(fixture("adb-devices.txt"), proof = { ProcessResult(1, "cat: cache/hopi/$APP.proof: No such file or directory\n", "") }) { ok("1\n") }
        val none = android("list", "--app", APP, adb = absent)
        assertEquals(ExitCode.NOT_REACHABLE, none.exitCode, none.toString())
        assertTrue(none.stderr.startsWith("hopi: app not running or agentBridge = false"), none.stderr)
        assertEquals(absent.forwards.size, absent.removals.size)
    }

    @Test
    fun aFailingForwardRemovalNeverFailsTheCommandOrTheShutdownHook() {
        val transaction = record()
        val port = androidBridge()
        // adb cannot start, or `forward --remove` outlives the subprocess timeout.
        val adb = Adb(fixture("adb-devices.txt"), remove = { throw IOException("adb did not finish within 30 s") }) { ok("$port\n") }
        val hooks = RecordingShutdownHooks()
        val run = android("list", "--app", APP, "--json", adb = adb, hooks = hooks)
        assertEquals(ExitCode.OK, run.exitCode, run.toString())
        assertEquals("", run.stderr)
        assertEquals(transaction.id.toString(), Json.parseToJsonElement(run.lines.single()).jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(1, adb.removals.size)
    }

    @Test
    fun aFailingForwardRemovalDoesNotEscapeTheShutdownHook() {
        record()
        val port = androidBridge()
        val adb = Adb(fixture("adb-devices.txt"), remove = { throw IOException("adb did not finish within 30 s") }) { ok("$port\n") }
        val hooks = RecordingShutdownHooks()
        val lines = LinkedBlockingQueue<String>()
        val stdout = object : java.io.OutputStream() {
            private val pending = ByteArrayOutputStream()

            override fun write(b: Int) {
                if (b == '\n'.code) lines.put(pending.toString(Charsets.UTF_8)).also { pending.reset() } else pending.write(b)
            }
        }
        val tail = thread {
            runCli(
                listOf("tail", "--since", "0", "--app", APP, "--json"),
                CliEnvironment(
                    stdout = stdout,
                    stderr = ByteArrayOutputStream(),
                    processes = adb.runner,
                    env = mapOf("ANDROID_HOME" to "/sdk"),
                    isMac = false,
                    isExecutable = { it == ADB },
                    shutdownHooks = hooks,
                ),
            )
        }
        assertNotNull(lines.poll(10, TimeUnit.SECONDS), "no tail line")
        // What the JVM does on SIGINT: the hook runs on its own thread, where an exception is uncaught.
        val failures = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val hook = hooks.added.single()
        hook.setUncaughtExceptionHandler { _, e -> failures += e }
        hook.start()
        hook.join(10_000)
        assertEquals(emptyList(), failures.toList())
        assertEquals(1, adb.removals.size)

        closeables.removeAt(closeables.lastIndex).close()
        tail.join(10_000)
        assertFalse(tail.isAlive)
    }

    @Test
    fun androidAppNotRunningExitsTwoAndStillRemovesTheForward() {
        // adb accepts the forwarded connection and closes it when nothing listens in the app.
        val adbSide = ServerSocket(0, 8, BridgeClient.LOOPBACK)
        closeables += adbSide
        thread(isDaemon = true) {
            try {
                adbSide.accept().close()
            } catch (_: java.io.IOException) {
                // Closed by tearDown.
            }
        }
        val adb = Adb(fixture("adb-devices.txt")) { ok("${adbSide.localPort}\n") }
        val hooks = RecordingShutdownHooks()
        val run = android("get", "1", "--app", APP, adb = adb, hooks = hooks)
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode, run.toString())
        assertEquals(
            "hopi: app not running or agentBridge = false: nothing serves localabstract:hopi.$APP on emulator-5554\n",
            run.stderr,
        )
        assertEquals(1, adb.removals.size)
        assertEquals(emptyList(), hooks.active)
        assertEquals(1, adb.proofReads.size, "the key is read before connecting")
    }

    /** Runs `tail` until its first line, then closes the bridge; returns the exit code and stderr. */
    private fun tailUntilBridgeCloses(adb: Adb): Pair<Int, String> {
        val lines = LinkedBlockingQueue<String>()
        val stdout = object : java.io.OutputStream() {
            private val pending = ByteArrayOutputStream()

            override fun write(b: Int) {
                if (b == '\n'.code) lines.put(pending.toString(Charsets.UTF_8)).also { pending.reset() } else pending.write(b)
            }
        }
        val stderr = ByteArrayOutputStream()
        var exit = -1
        val tail = thread {
            exit = runCli(
                listOf("tail", "--since", "0", "--app", APP, "--json"),
                CliEnvironment(
                    stdout = stdout,
                    stderr = stderr,
                    processes = adb.runner,
                    env = mapOf("ANDROID_HOME" to "/sdk"),
                    isMac = false,
                    isExecutable = { it == ADB },
                    shutdownHooks = RecordingShutdownHooks(),
                ),
            )
        }
        assertNotNull(lines.poll(10, TimeUnit.SECONDS), "no tail line")
        closeables.removeAt(closeables.lastIndex).close()
        tail.join(10_000)
        assertFalse(tail.isAlive)
        // The tail ran with --json: its error is an object; the message is what the text form prints.
        val error = Json.parseToJsonElement(stderr.toString(Charsets.UTF_8).trim()).jsonObject
        return exit to "hopi: ${error["message"]!!.jsonPrimitive.content}\n"
    }

    @Test
    fun androidTailSaysWhenAdbDroppedTheForward() {
        record()
        val port = androidBridge()
        // An emulator's adb transport reset: adb forgets every forward of the device, the app lives on.
        val adb = Adb(fixture("adb-devices.txt"), forwardList = { ok("emulator-5556 tcp:1234 localabstract:other\n") }) { ok("$port\n") }
        val (exit, stderr) = tailUntilBridgeCloses(adb)
        assertEquals(ExitCode.NOT_REACHABLE, exit)
        assertEquals(
            "hopi: adb lost its connection to emulator-5554 and dropped the forward; the app may still be running: run the command again\n",
            stderr,
        )
    }

    @Test
    fun androidTailSaysTheAppClosedWhenTheForwardIsStillThere() {
        record()
        val port = androidBridge()
        val adb = Adb(fixture("adb-devices.txt"), forwardList = { ok("emulator-5554 tcp:$port localabstract:hopi.$APP\n") }) { ok("$port\n") }
        val (exit, stderr) = tailUntilBridgeCloses(adb)
        assertEquals(ExitCode.NOT_REACHABLE, exit)
        assertEquals("hopi: the app closed the bridge connection (app stopped?)\n", stderr)
    }

    @Test
    fun androidShutdownHookRemovesTheForwardOnceDuringTail() {
        record()
        val port = androidBridge()
        val adb = Adb(fixture("adb-devices.txt")) { ok("$port\n") }
        val hooks = RecordingShutdownHooks()
        val lines = LinkedBlockingQueue<String>()
        val stdout = object : java.io.OutputStream() {
            private val pending = ByteArrayOutputStream()

            override fun write(b: Int) {
                if (b == '\n'.code) lines.put(pending.toString(Charsets.UTF_8)).also { pending.reset() } else pending.write(b)
            }
        }
        var exit = -1
        val tail = thread {
            exit = runCli(
                listOf("tail", "--since", "0", "--app", APP, "--json"),
                CliEnvironment(
                    stdout = stdout,
                    stderr = ByteArrayOutputStream(),
                    processes = adb.runner,
                    env = mapOf("ANDROID_HOME" to "/sdk"),
                    isMac = false,
                    isExecutable = { it == ADB },
                    shutdownHooks = hooks,
                ),
            )
        }
        assertNotNull(lines.poll(10, TimeUnit.SECONDS), "no tail line")
        // What the JVM does on SIGINT.
        hooks.added.single().run()
        assertEquals(1, adb.removals.size)

        closeables.removeAt(closeables.lastIndex).close()
        tail.join(10_000)
        assertFalse(tail.isAlive)
        assertEquals(ExitCode.NOT_REACHABLE, exit)
        assertEquals(1, adb.removals.size, "the forward was removed twice")
        assertEquals(emptyList(), hooks.active)
    }

    @Test
    fun androidDeviceSelection() {
        val port = androidBridge()
        val two = Adb(fixture("adb-devices-two.txt")) { ok("$port\n") }
        val several = android("list", "--app", APP, adb = two)
        assertEquals(ExitCode.USAGE, several.exitCode, several.toString())
        assertTrue("several Android devices: pass --device <id> (emulator-5554, emulator-5556)" in several.stderr, several.stderr)
        assertEquals(emptyList(), two.forwards)

        val picked = android("list", "--app", APP, "--device", "emulator-5556", "--platform", "android", adb = two)
        assertEquals(ExitCode.OK, picked.exitCode, picked.toString())
        assertEquals("emulator-5556", two.forwards.single()[1])

        val unauthorized = android("list", "--app", APP, "--device", "R58M123ABCD", adb = Adb(fixture("adb-devices.txt")) { ok("$port") })
        assertEquals(ExitCode.NOT_REACHABLE, unauthorized.exitCode)
        assertTrue("Android device R58M123ABCD is unauthorized" in unauthorized.stderr, unauthorized.stderr)

        val unknown = android("list", "--app", APP, "--platform", "android", "--device", "emulator-9999", adb = two)
        assertEquals(ExitCode.NOT_REACHABLE, unknown.exitCode)
        assertTrue("emulator-9999 not found" in unknown.stderr, unknown.stderr)

        val none = android("list", "--app", APP, adb = Adb(fixture("adb-devices-empty.txt")) { ok("$port") })
        assertEquals(ExitCode.NOT_REACHABLE, none.exitCode)
        assertTrue("no device" in none.stderr, none.stderr)
    }

    @Test
    fun androidToolFailures() {
        val noAdb = runCapturing("list", "--app", APP, "--platform", "android")
        assertEquals(ExitCode.NOT_REACHABLE, noAdb.exitCode)
        assertEquals("hopi: adb not found: set ANDROID_HOME, or put adb on PATH\n", noAdb.stderr)

        val hooks = RecordingShutdownHooks()
        val refused = Adb(fixture("adb-devices.txt")) { ProcessResult(1, "", "error: cannot bind listener: Operation not permitted\n") }
        val run = android("list", "--app", APP, adb = refused, hooks = hooks)
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode)
        assertTrue("adb forward on emulator-5554 failed: error: cannot bind listener" in run.stderr, run.stderr)
        assertEquals(emptyList(), hooks.active)
        assertEquals(emptyList(), refused.removals)

        val noPort = android("list", "--app", APP, adb = Adb(fixture("adb-devices.txt")) { ok("") })
        assertEquals(ExitCode.NOT_REACHABLE, noPort.exitCode)
        assertTrue("printed no port" in noPort.stderr, noPort.stderr)
    }

    @Test
    fun androidAppMismatchIsRefused() {
        val port = androidBridge(app = "com.other.app")
        val run = android("clear", "--app", APP, adb = Adb(fixture("adb-devices.txt")) { ok("$port") })
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode)
        assertTrue("the bridge serves com.other.app, not $APP" in run.stderr, run.stderr)
    }

    /** One phone adb lists twice (by address and by mDNS name), serving [APP]'s bridge on [port]. */
    private fun twiceListedPhone(port: Int, sameSerial: Boolean) = FakeProcessRunner { args ->
        when {
            args == listOf("devices", "-l") -> ok(
                "List of devices attached\n" +
                    "192.168.18.10:41817    device product:lisa model:2109119DG device:lisa transport_id:65\n" +
                    "adb-d9fe4154._adb-tls-connect._tcp device product:lisa model:2109119DG device:lisa transport_id:3\n",
            )
            args.drop(2) == listOf("shell", "getprop", "ro.serialno") -> ok(if (sameSerial) "d9fe4154\n" else "${args[1].length}\n")
            args.drop(2) == listOf("exec-out", "cat", "/proc/net/unix") -> ok("0000000000000000: 00000002 00000000 00010000 0001 01 123456 @hopi.$APP\n")
            args.size == 5 && args[2] == "forward" && args[3] == "tcp:0" -> ok("$port")
            args.size == 5 && args[2] == "forward" && args[3] == "--remove" -> ok()
            args.drop(2) == listOf("exec-out", "run-as", APP, "cat", "cache/hopi/$APP.proof") -> ok("$PROOF\n$KEY\n")
            else -> ProcessResult(1, "", "unexpected")
        }
    }

    @Test
    fun appsCountsAPhoneAdbListsTwiceOnce() {
        val port = androidBridge()
        record()
        val phone = twiceListedPhone(port, sameSerial = true)
        val apps = runCapturing("apps", "--json", processes = phone, env = mapOf("ANDROID_HOME" to "/sdk"), executables = setOf(ADB))
        assertEquals(ExitCode.OK, apps.exitCode, apps.toString())
        val line = Json.parseToJsonElement(apps.lines.single()).jsonObject
        assertEquals(APP, line["app"]!!.jsonPrimitive.content)
        assertEquals("192.168.18.10:41817", line["device"]!!.jsonPrimitive.content)
        val list = runCapturing("list", "--json", processes = phone, env = mapOf("ANDROID_HOME" to "/sdk"), executables = setOf(ADB))
        assertEquals(ExitCode.OK, list.exitCode, list.toString())
        assertEquals(1, list.lines.size, list.toString())

        // Two phones (two serial numbers) stay two, and a command without --app asks which.
        val two = twiceListedPhone(port, sameSerial = false)
        assertEquals(2, runCapturing("apps", "--json", processes = two, env = mapOf("ANDROID_HOME" to "/sdk"), executables = setOf(ADB)).lines.size)
        val several = runCapturing("list", processes = two, env = mapOf("ANDROID_HOME" to "/sdk"), executables = setOf(ADB))
        assertEquals(ExitCode.USAGE, several.exitCode, several.toString())
        assertTrue("--app $APP --platform android --device 192.168.18.10:41817" in several.stderr, several.stderr)
    }

    @Test
    fun appsFindsSimulatorAppsWhoseBridgeAnswers() {
        val home = root.resolve("home")
        val apps = home.resolve("Library/Developer/CoreSimulator/Devices/$UDID/data/Containers/Data/Application")
        // An app that answers, as an iOS bridge does (token first line), and one a killed app left behind.
        val listener = LoopbackListener()
        val server = AgentBridgeServer(listener, store, BridgeInfo(APP, "ios", null), token = BridgeToken.of(KEY))
        server.start()
        closeables += AutoCloseable { server.close() }
        val live = apps.resolve("B-LIVE")
        Files.createDirectories(live.resolve("Library/Caches/hopi"))
        Files.writeString(live.resolve("Library/Caches/hopi/bridge.json"), """{"port":${listener.port},"token":"$KEY"}""")
        val dead = ServerSocket(0).use { it.localPort }
        Files.createDirectories(apps.resolve("A-DEAD/Library/Caches/hopi"))
        Files.writeString(apps.resolve("A-DEAD/Library/Caches/hopi/bridge.json"), """{"port":$dead,"token":"$KEY"}""")
        record()

        fun run(vararg argv: String) = runCapturing(
            *argv,
            processes = xcrun(live),
            userHome = home.toString(),
            isMac = true,
            executables = setOf(Paths.get("/usr/bin/xcrun")),
        )
        val found = run("apps", "--json")
        assertEquals(ExitCode.OK, found.exitCode, found.toString())
        val line = Json.parseToJsonElement(found.lines.single()).jsonObject
        assertEquals(APP, line["app"]!!.jsonPrimitive.content)
        assertEquals("ios", line["platform"]!!.jsonPrimitive.content)
        assertEquals(UDID, line["device"]!!.jsonPrimitive.content)
        val list = run("list", "--json")
        assertEquals(ExitCode.OK, list.exitCode, list.toString())
        assertEquals(1, list.lines.size, list.toString())
    }

    private fun xcrun(container: Path?, simulators: String = fixture("simctl-booted.json")) = FakeProcessRunner { args ->
        when {
            args == listOf("simctl", "list", "devices", "booted", "-j") -> ok(simulators)
            args.take(2) == listOf("simctl", "get_app_container") && args.size == 5 && args[4] == "data" ->
                if (container != null && args[2] == UDID && args[3] == APP) ok("$container\n") else ProcessResult(2, "", "No such app")
            else -> ProcessResult(1, "", "unexpected")
        }
    }

    private fun ios(vararg argv: String, processes: ProcessRunner) =
        runCapturing(*argv, processes = processes, isMac = true, executables = setOf(Paths.get("/usr/bin/xcrun")))

    @Test
    fun iosReadsTheBridgeFileFromTheAppContainer() {
        val container = root.resolve("container")
        val bridge = JvmAgentBridge.start(store, container.resolve("Library/Caches/hopi"), app = APP)
        closeables += bridge
        val environment = CliEnvironment(
            stdout = ByteArrayOutputStream(),
            stderr = ByteArrayOutputStream(),
            processes = xcrun(container),
            env = emptyMap(),
            isMac = true,
            isExecutable = { it == Paths.get("/usr/bin/xcrun") },
            usbmuxdSocket = NO_USBMUXD,
        )
        val args = (parseInvocation(listOf("list", "--app", APP)) as Invocation.Run).args
        Targets(environment).open(args).use { endpoint ->
            assertEquals(Platform.Ios, endpoint.platform)
            assertEquals(bridge.port, endpoint.port)
            assertEquals(64, endpoint.token?.length)
            assertFalse(endpoint.token!! in endpoint.toString())
        }

        // The token was accepted (a hello came back); this bridge is a JVM one, so the platform check refuses it.
        val run = ios("list", "--app", APP, processes = xcrun(container))
        assertEquals(ExitCode.NOT_REACHABLE, run.exitCode)
        assertEquals("hopi: the bridge reports platform jvm, not ios\n", run.stderr)
    }

    @Test
    fun iosFailures() {
        val notInstalled = ios("list", "--app", APP, processes = xcrun(container = null))
        assertEquals(ExitCode.NOT_REACHABLE, notInstalled.exitCode)
        assertEquals("hopi: $APP is not installed on simulator iPhone 16 ($UDID)\n", notInstalled.stderr)

        val emptyContainer = root.resolve("empty").also { Files.createDirectories(it) }
        val notRunning = ios("list", "--app", APP, processes = xcrun(emptyContainer))
        assertEquals(ExitCode.NOT_REACHABLE, notRunning.exitCode)
        assertEquals("hopi: app not running or agentBridge = false: no bridge answers for $APP on iPhone 16\n", notRunning.stderr)

        val noneBooted = ios("list", "--app", APP, "--platform", "ios", processes = xcrun(emptyContainer, fixture("simctl-none.json")))
        assertEquals(ExitCode.NOT_REACHABLE, noneBooted.exitCode)
        assertTrue("no iOS simulator is booted" in noneBooted.stderr, noneBooted.stderr)

        val noXcode = runCapturing("list", "--app", APP, "--platform", "ios", isMac = false)
        assertEquals(ExitCode.NOT_REACHABLE, noXcode.exitCode)
        assertTrue("need macOS with Xcode" in noXcode.stderr, noXcode.stderr)
    }

    @Test
    fun platformInference() {
        val both = FakeProcessRunner { args ->
            when (args) {
                listOf("devices", "-l") -> ok(fixture("adb-devices.txt"))
                listOf("simctl", "list", "devices", "booted", "-j") -> ok(fixture("simctl-booted.json"))
                else -> ProcessResult(1, "", "unexpected")
            }
        }
        val executables = setOf(ADB, Paths.get("/usr/bin/xcrun"))
        val ambiguous = runCapturing("list", "--app", APP, processes = both, env = mapOf("ANDROID_HOME" to "/sdk"), isMac = true, executables = executables)
        assertEquals(ExitCode.USAGE, ambiguous.exitCode)
        assertTrue("pass --platform android or --platform ios" in ambiguous.stderr, ambiguous.stderr)

        val nothing = runCapturing("list", "--app", APP)
        assertEquals(ExitCode.NOT_REACHABLE, nothing.exitCode)
        assertTrue("no device: adb not found" in nothing.stderr, nothing.stderr)

        // A --device names its platform.
        val byDevice = runCapturing(
            "list", "--app", APP, "--device", UDID,
            processes = both, env = mapOf("ANDROID_HOME" to "/sdk"), isMac = true, executables = executables,
        )
        assertTrue("is not installed on simulator iPhone 16" in byDevice.stderr, byDevice.stderr)
    }

    @Test
    fun devicesListsBothPlatforms() {
        val both = FakeProcessRunner { args ->
            when (args) {
                listOf("devices", "-l") -> ok(fixture("adb-devices.txt"))
                listOf("simctl", "list", "devices", "booted", "-j") -> ok(fixture("simctl-booted.json"))
                else -> ProcessResult(1, "", "unexpected")
            }
        }
        val executables = setOf(ADB, Paths.get("/usr/bin/xcrun"))
        val json = runCapturing("devices", "--json", processes = both, env = mapOf("ANDROID_HOME" to "/sdk"), isMac = true, executables = executables)
        assertEquals(ExitCode.OK, json.exitCode, json.toString())
        assertEquals(
            listOf(
                """{"type":"device","platform":"android","id":"emulator-5554","state":"device","name":"sdk_gphone64_arm64","os":null}""",
                """{"type":"device","platform":"android","id":"R58M123ABCD","state":"unauthorized","name":null,"os":null}""",
                """{"type":"device","platform":"android","id":"192.168.1.20:5555","state":"offline","name":"Pixel_8_Pro","os":null}""",
                """{"type":"device","platform":"ios","id":"$UDID","state":"booted","name":"iPhone 16","os":"iOS 18.2"}""",
            ),
            json.lines,
        )

        val human = runCapturing("devices", processes = both, env = mapOf("ANDROID_HOME" to "/sdk"), isMac = true, executables = executables)
        val (header, emulator) = human.lines
        val simulator = human.lines[4]
        assertTrue(header.startsWith("PLATFORM  ID "), header)
        assertTrue(emulator.startsWith("android   emulator-5554 "), emulator)
        assertEquals(header.indexOf("STATE"), simulator.indexOf("booted"), human.stdout)
        assertEquals(header.indexOf("NAME"), simulator.indexOf("iPhone 16 (iOS 18.2)"), human.stdout)
        assertEquals(header.indexOf("NAME"), emulator.indexOf("sdk_gphone64_arm64"), human.stdout)

        val onlyIos = runCapturing("devices", "--platform", "ios", "--json", processes = both, env = mapOf("ANDROID_HOME" to "/sdk"), isMac = true, executables = executables)
        assertEquals(1, onlyIos.lines.size)

        val none = runCapturing("devices")
        assertEquals(ExitCode.OK, none.exitCode)
        assertEquals(listOf("no devices: start an emulator, connect a phone, or boot an iOS simulator"), none.lines)
    }

    private fun iphone(vararg argv: String, usbmuxd: FakeUsbmuxd, xcrun: FakeXcrun) =
        runCapturing(*argv, processes = xcrun, isMac = true, executables = setOf(Paths.get(FakeXcrun.XCRUN)), usbmuxdSocket = usbmuxd.socket)

    @Test
    fun devicesListsUsbIphonesAfterTheSimulators() {
        FakeUsbmuxd().use { usbmuxd ->
            val xcrun = FakeXcrun(simulators = fixture("simctl-booted.json"), devicectl = fixture("devicectl-devices.json"))
            val simulator = """{"type":"device","platform":"ios","id":"$UDID","state":"booted","name":"iPhone 16","os":"iOS 18.2"}"""
            // usbmuxd answers but lists nothing: the output is what it was, and devicectl never runs.
            val none = iphone("devices", "--json", usbmuxd = usbmuxd, xcrun = xcrun)
            assertEquals(listOf(simulator), none.lines, none.toString())
            assertEquals("", none.stderr)
            assertEquals(emptyList(), xcrun.devicectlCalls)

            usbmuxd.attach(5, IPHONE)
            val json = iphone("devices", "--json", usbmuxd = usbmuxd, xcrun = xcrun)
            assertEquals(ExitCode.OK, json.exitCode, json.toString())
            assertEquals(
                listOf(simulator, """{"type":"device","platform":"ios","id":"$IPHONE","state":"usb","name":"Koga’s iPhone","os":"iOS 26.0"}"""),
                json.lines,
            )

            val human = iphone("devices", usbmuxd = usbmuxd, xcrun = xcrun)
            val (header, _, phone) = human.lines
            assertTrue(phone.startsWith("ios       $IPHONE "), human.stdout)
            assertEquals(header.indexOf("STATE"), phone.indexOf("usb"), human.stdout)
            assertEquals(header.indexOf("NAME"), phone.indexOf("Koga’s iPhone (iOS 26.0)"), human.stdout)

            // devicectl knows no name: the phone is listed all the same.
            val unnamed = iphone("devices", "--platform", "ios", "--json", usbmuxd = usbmuxd, xcrun = FakeXcrun(devicectl = null))
            assertEquals(listOf("""{"type":"device","platform":"ios","id":"$IPHONE","state":"usb","name":null,"os":null}"""), unnamed.lines)
        }
    }

    @Test
    fun deviceNamesAUsbIphoneReachedThroughUsbmuxd() {
        val bridge = JvmAgentBridge.start(store, root.resolve("phone/Library/Caches/hopi"), app = APP)
        closeables += bridge
        FakeUsbmuxd().use { usbmuxd ->
            usbmuxd.attach(5, IPHONE)
            // A booted simulator does not get in the way of a --device that names the phone.
            val xcrun = FakeXcrun(
                simulators = fixture("simctl-booted.json"),
                appFile = { device, bundleId, _ -> if (device == IPHONE && bundleId == APP) Files.readString(bridge.bridgeFile) else null },
            )
            val run = iphone("list", "--app", APP, "--device", IPHONE, usbmuxd = usbmuxd, xcrun = xcrun)
            // The token was accepted through usbmuxd (a hello came back); a JVM bridge fails the platform check.
            assertEquals(ExitCode.NOT_REACHABLE, run.exitCode, run.toString())
            assertEquals("hopi: the bridge reports platform jvm, not ios\n", run.stderr)
            assertEquals(listOf(bridge.port), usbmuxd.connectedPorts)
            assertEquals("", run.stdout)

            xcrun.appFile = { _, _, _ -> null }
            val stopped = iphone("list", "--app", APP, "--device", IPHONE, usbmuxd = usbmuxd, xcrun = xcrun)
            assertEquals(ExitCode.NOT_REACHABLE, stopped.exitCode)
            assertEquals(
                "hopi: app not running or agentBridge = false: no bridge answers for $APP on $IPHONE (USB) " +
                    "(devicectl could not copy Library/Caches/hopi/bridge.json: ${xcrun.copyError})\n",
                stopped.stderr,
            )
        }
    }

    private companion object {
        val UID: Long = (Files.getAttribute(Paths.get(System.getProperty("user.home")), "unix:uid") as Number).toLong()

        fun fnv1a64(text: String): String {
            var hash = -0x340d631b7bdddcdbL
            for (byte in text.encodeToByteArray()) hash = (hash xor (byte.toLong() and 0xff)) * 0x100000001b3L
            return java.lang.Long.toUnsignedString(hash, 16).padStart(16, '0')
        }
        const val APP = "com.example.app"
        const val OTHER_APP = "com.example.second"
        const val UDID = "90E767A1-5F25-4E8E-B1B2-D1A8F53295FA"
        const val IPHONE = "00008140-001A2B3C4D5E801E"
        val PROOF = "5e".repeat(32)
        val KEY = "a7".repeat(32)
        val ADB: Path = Paths.get("/sdk/platform-tools/adb")
    }
}
