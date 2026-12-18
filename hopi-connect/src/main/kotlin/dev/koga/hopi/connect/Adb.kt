package dev.koga.hopi.connect

import dev.koga.hopi.api.HopiInternalApi
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths

/** One line of `adb devices -l`. [state] is adb's word: `device` (ready), `unauthorized`, `offline`, … */
@HopiInternalApi
public class AdbDevice(public val serial: String, public val state: String, public val model: String?) {
    public val isReady: Boolean get() = state == "device"
}

/** `$ANDROID_HOME/platform-tools/adb`, then `~/Library/Android/sdk/platform-tools/adb`, then `PATH`. */
internal fun locateAdb(environment: HostEnvironment): Path? {
    val candidates = buildList {
        environment.env["ANDROID_HOME"]?.takeIf { it.isNotEmpty() }?.let { add(Paths.get(it, "platform-tools", "adb")) }
        if (environment.userHome.isNotEmpty()) {
            add(Paths.get(environment.userHome, "Library", "Android", "sdk", "platform-tools", "adb"))
        }
        pathEntries(environment.env).forEach { add(it.resolve("adb")) }
    }
    return candidates.firstOrNull(environment.isExecutable)
}

/** Parses `adb devices -l`; skips the header, daemon start-up chatter and blank lines. */
internal fun parseAdbDevices(output: String): List<AdbDevice> = output.lineSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") && !it.startsWith("adb ") }
    .mapNotNull { line ->
        val fields = line.split(WHITESPACE)
        if (fields.size < 2) return@mapNotNull null
        val model = fields.drop(2).firstOrNull { it.startsWith("model:") }?.removePrefix("model:")
        AdbDevice(fields[0], fields[1], model)
    }
    .toList()

/** `adb devices -l` names an APKSim (droidsim) endpoint by its model; [Apksim] checks the rest. */
internal const val APKSIM_MODEL = "droidsim"

/** The host simulator mode was turned off for an APKSim device the host detected. */
internal fun apksimRefused(serial: String): String =
    "APKSim host trust is off (--no-trust-host-simulator): $serial is an APKSim device, whose app " +
        "runs as a host process without Android uid isolation, so Hopi does not connect to it (docs/APKSIM.md)"

/** `adb forward tcp:0 …` prints the host port it picked, alone on a line. */
internal fun parseForwardPort(output: String): Int? =
    output.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it.length <= 5 }
        ?.toInt()?.takeIf { it in 1..65535 }

/** `adb forward --list`: one `<serial> <local> <remote>` line per forward, as (serial, local) pairs. */
internal fun parseForwards(output: String): List<Pair<String, String>> = output.lineSequence()
    .map { it.trim().split(WHITESPACE) }
    .filter { it.size == 3 }
    .map { it[0] to it[1] }
    .toList()

/**
 * The process names of `@hopi.<name>` sockets in `/proc/net/unix` (the path is the last
 * field; a connected client repeats it), sorted, without duplicates.
 */
internal fun parseUnixSocketBridges(output: String): List<String> = output.lineSequence()
    .mapNotNull { line -> line.trim().split(WHITESPACE).lastOrNull()?.takeIf { it.startsWith(BRIDGE_SOCKET_PREFIX) } }
    .map { it.removePrefix(BRIDGE_SOCKET_PREFIX) }
    .filter { TargetIds.APP.matches(it) }
    .distinct()
    .sorted()
    .toList()

private const val BRIDGE_SOCKET_PREFIX = "@hopi."

/** What APKSim's adbd answers to `run-as`. */
private const val DROIDSIM_RUN_AS = "run-as: not supported by droidsim adbd"

private val WHITESPACE = Regex("\\s+")
/** The proof file: the proof `hello` shows, then the key a client sends first. */
private val PROOF_FILE = Regex("([0-9a-f]{64})\\n([0-9a-f]{64})")

/** The proof file's two lines, or null when it is not one; its content is never echoed. */
internal fun parseProofFile(text: String): BridgeSecrets? =
    PROOF_FILE.matchEntire(text.trim())?.let { BridgeSecrets(it.groupValues[1], it.groupValues[2]) }

/** What the app's bridge wrote to its private storage; never printed. */
public class BridgeSecrets(public val proof: String, public val key: String) {
    override fun toString(): String = "BridgeSecrets(<redacted>)"
}

/** adb, located once; every call names the program by its absolute path. */
internal class Adb(private val path: Path, private val processes: ProcessRunner) {
    fun devices(): List<AdbDevice> {
        val result = run("devices", "-l")
        if (result.exitCode != 0) throw notReachable("adb devices failed: ${firstLine(result.stderr)}")
        return parseAdbDevices(result.stdout)
    }

    /**
     * The device's own serial number (`ro.serialno`): one phone that adb lists twice (USB and
     * Wi-Fi, or Wi-Fi by address and by its mDNS name) has one. Null when adb cannot tell.
     */
    fun hardwareSerial(serial: String): String? = try {
        run("-s", serial, "shell", "getprop", "ro.serialno").takeIf { it.exitCode == 0 }?.stdout?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: CliException) {
        null
    }

    /** Forwards a free host loopback port to the app's abstract socket and returns that port. */
    fun forward(serial: String, socketName: String): Int {
        val result = run("-s", serial, "forward", "tcp:0", "localabstract:$socketName")
        if (result.exitCode != 0) throw notReachable("adb forward on $serial failed: ${firstLine(result.stderr)}")
        return parseForwardPort(result.stdout)
            ?: throw notReachable("adb forward on $serial printed no port; update platform-tools")
    }

    /**
     * Whether adb still holds the forward of host [port] on [serial]: adb drops every forward of a
     * device whose transport resets (an emulator's adb connection can, while the app keeps running).
     * Null when adb cannot tell.
     */
    fun hasForward(serial: String, port: Int): Boolean? {
        val result = try {
            run("-s", serial, "forward", "--list")
        } catch (_: CliException) {
            return null
        }
        if (result.exitCode != 0) return null
        return parseForwards(result.stdout).any { it.first == serial && it.second == "tcp:$port" }
    }

    /**
     * Best effort: a forward that outlives the CLI only points at a closed or foreign socket. Never
     * throws, so it cannot fail a command that already succeeded or escape a shutdown hook.
     */
    fun removeForward(serial: String, port: Int) {
        try {
            run("-s", serial, "forward", "--remove", "tcp:$port")
        } catch (_: CliException) {
            // adb could not start or did not finish; the forward goes when the adb server or device does.
        }
    }

    /**
     * The secrets the bridge of process [app] wrote to its app's private storage (null when there
     * is no file: the bridge is not running), read as that app
     * with `run-as` (debuggable builds only). adbd runs the arguments through the device's shell,
     * so only validated values reach it: the package (the process name up to `:`) and a fixed path
     * around the process name, both matching the `--app` pattern. Never printed.
     */
    fun readProof(serial: String, app: String): BridgeSecrets? {
        val packageName = app.substringBefore(':')
        val result = run("-s", serial, "exec-out", "run-as", packageName, "cat", "cache/hopi/$app.proof")
        if (result.exitCode == 0) parseProofFile(result.stdout)?.let { return it }
        // The app deletes the file when its bridge stops, and never wrote one if it never started.
        if ("No such file" in result.stdout || "No such file" in result.stderr) return null
        // Neither stream is echoed: a partial or malformed file can still hold the key.
        val notDebuggable = "run-as: package not debuggable: $packageName"
        val reason = when {
            result.stdout.trim() == notDebuggable || result.stderr.trim() == notDebuggable -> notDebuggable
            DROIDSIM_RUN_AS in result.stdout || DROIDSIM_RUN_AS in result.stderr -> throw notReachable(
                "$serial has no run-as (droidsim adbd), but Hopi could not detect APKSim from this host " +
                    "(its adbd and engine processes), so it does not trust it (docs/APKSIM.md)",
            )
            else -> "the proof file is unreadable or malformed"
        }
        throw notReachable(
            "cannot verify the bridge of $app on $serial: run-as $packageName could not read its proof ($reason); " +
                "the app must be a debuggable build whose bridge started (another app may hold the socket name)",
        )
    }

    /**
     * The bridges listening on [serial]: the `@hopi.<process name>` entries of
     * `/proc/net/unix` (readable by the shell on API 35; other levels unverified, then empty).
     * A fixed command; only names that pass [TargetIds.APP] are returned.
     */
    fun bridges(serial: String): List<String> {
        val result = run("-s", serial, "exec-out", "cat", "/proc/net/unix")
        if (result.exitCode != 0) return emptyList()
        return parseUnixSocketBridges(result.stdout)
    }

    private fun run(vararg args: String): ProcessResult {
        val command = listOf(path.toString()) + args
        return try {
            processes.run(command)
        } catch (e: IOException) {
            throw notReachable("cannot run adb at $path: ${e.message}")
        }
    }
}

internal fun firstLine(text: String): String =
    text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "no output"
