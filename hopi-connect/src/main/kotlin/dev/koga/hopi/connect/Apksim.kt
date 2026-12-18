package dev.koga.hopi.connect

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths

/** An app on APKSim, as the host found it: its instance, the instance's run directory and its engine. */
internal class ApksimApp(val serial: String, val instance: String, val packageName: String, val runDirectory: Path, val enginePid: Long) {
    /** Where the app's private files live on the host (the app sees them as its data directory). */
    fun dataDirectory(): Path = runDirectory.resolve("data").resolve("data").resolve(packageName)
}

/**
 * Detects APKSim (droidsim) from the host's own view, never from what the app or a peer says
 * (docs/APKSIM.md). Every step must match, or the device is treated as a common one:
 *
 * 1. adb lists the chosen device ready, with model `droidsim`, at a loopback TCP serial `127.0.0.1:PORT`;
 * 2. exactly one process listens on that port, run by this user: APKSim's `apksim adbd … --instance NAME`;
 * 3. exactly one process of this user is APKSim's engine for that instance and the app's package
 *    (`apksim_engine --config …/.apksim/run/NAME/launcher.conf … --run=PACKAGE`).
 */
internal class Apksim(private val processes: ProcessRunner, private val uid: Long?, private val socketDirectory: Path) {
    /** [app] null: the instance's only engine, whatever package it runs. */
    fun detect(device: AdbDevice, app: String?): ApksimApp? {
        if (!device.isReady || device.model != APKSIM_MODEL || uid == null) return null
        val port = LOOPBACK_SERIAL.matchEntire(device.serial)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val listeners = run(LSOF, "-nP", "-t", "-a", "-iTCP@127.0.0.1:$port", "-sTCP:LISTEN")
            ?.lineSequence()?.mapNotNull { it.trim().toLongOrNull() }?.distinct()?.toList() ?: return null
        if (listeners.size != 1) return null
        val table = parseProcesses(run(PS, "-A", "-o", "pid=,uid=,command=") ?: return null)
        val adbd = table.firstOrNull { it.pid == listeners[0] } ?: return null
        if (adbd.uid != uid || adbd.program != "apksim" || "adbd" !in adbd.args) return null
        val instance = adbd.valueOf("--instance")?.takeIf { INSTANCE.matches(it) } ?: return null
        val config = "/.apksim/run/$instance/launcher.conf"
        val engines = table.filter { p ->
            p.uid == uid && p.program == "apksim_engine" && p.valueOf("--config")?.endsWith(config) == true &&
                p.valueOf("--run").let { it != null && (app == null || it == app.substringBefore(':')) }
        }
        val engine = engines.singleOrNull() ?: return null
        val packageName = engine.valueOf("--run")!!.takeIf { TargetIds.APP.matches(it) } ?: return null
        val runDirectory = Paths.get(engine.valueOf("--config")!!).parent ?: return null
        return ApksimApp(device.serial, instance, packageName, runDirectory, engine.pid)
    }

    /**
     * The host socket that stands in for the abstract socket `@hopi.<appId>` in the app's engine:
     * `ds-abs-<engine pid>-<FNV-1a 64 of the name, hex>.sock`, owned by this user and a socket (not a
     * file, directory or link). Only that exact name is used, so the key never goes to any other
     * socket; null when it is absent (the bridge is not running, or APKSim named it otherwise).
     */
    fun socket(app: ApksimApp, appId: String): Path? {
        val file = socketDirectory.resolve("ds-abs-${app.enginePid}-${fnv1a64("hopi.$appId")}.sock")
        val isSocket = !Files.isSymbolicLink(file) && Files.exists(file, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)
        return file.takeIf { isSocket && ownerUid(it) == uid }
    }

    /** The proof file the app's bridge wrote, read as the host file it is (APKSim has no run-as). */
    fun readProof(app: ApksimApp, appId: String): BridgeSecrets? = try {
        val file = app.dataDirectory().resolve("cache").resolve("hopi").resolve("$appId.proof")
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || ownerUid(file) != uid) null else parseProofFile(Files.readString(file))
    } catch (_: IOException) {
        null
    }

    private fun run(vararg command: String): String? = try {
        processes.run(command.toList()).takeIf { it.exitCode == 0 }?.stdout
    } catch (_: IOException) {
        null
    }

    internal class HostProcess(val pid: Long, val uid: Long, val args: List<String>) {
        val program: String get() = args.firstOrNull()?.substringAfterLast('/').orEmpty()

        /** `--flag value` or `--flag=value`. */
        fun valueOf(flag: String): String? {
            val index = args.indexOf(flag)
            if (index >= 0) return args.getOrNull(index + 1)
            return args.firstOrNull { it.startsWith("$flag=") }?.substringAfter('=')
        }
    }

    internal companion object {
        const val LSOF = "/usr/sbin/lsof"
        const val PS = "/bin/ps"
        private val LOOPBACK_SERIAL = Regex("""127\.0\.0\.1:(\d{1,5})""")
        private val INSTANCE = Regex("[A-Za-z0-9._-]{1,128}")
        private val WHITESPACE = Regex("\\s+")

        /** `ps -o pid=,uid=,command=`; a path with a space splits, which then matches nothing. */
        fun parseProcesses(output: String): List<HostProcess> = output.lineSequence().mapNotNull { line ->
            val fields = line.trim().split(WHITESPACE)
            if (fields.size < 3) return@mapNotNull null
            val pid = fields[0].toLongOrNull() ?: return@mapNotNull null
            val uid = fields[1].toLongOrNull() ?: return@mapNotNull null
            HostProcess(pid, uid, fields.drop(2))
        }.toList()

        /** 64-bit FNV-1a of [text]'s UTF-8 bytes, as 16 lowercase hex digits. */
        fun fnv1a64(text: String): String {
            var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
            for (byte in text.encodeToByteArray()) {
                hash = (hash xor (byte.toLong() and 0xff)) * 0x100000001b3L
            }
            return java.lang.Long.toUnsignedString(hash, 16).padStart(16, '0')
        }

        fun ownerUid(path: Path): Long? = try {
            (Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS) as Number).toLong()
        } catch (_: Exception) {
            null
        }
    }
}
