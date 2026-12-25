package dev.koga.hopi.gradle

import java.io.File
import java.io.InputStream
import java.util.Properties
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.gradle.api.GradleException
import org.gradle.api.file.FileCollection
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.VarInsnNode

/** Only the artifacts selected by the stub component view get these checks. Local copies still fail. */
internal object HopiTrackArtifacts {
    private const val TRACK_FRAGMENT = "default/linkdata/package_dev.koga.hopi.analytics/0_analytics.knm"

    fun checkAndroid(files: FileCollection) = check(files) { file ->
        when (file.extension) {
            "jar" -> file.inputStream().use { TrackBytecode.checkJar(it) }
            "aar" -> ZipFile(file).use { aar ->
                val entries = aar.entries().asSequence().filterNot { it.isDirectory }.toList()
                val jar = entries.single { it.name == "classes.jar" }
                require(entries.all {
                    it == jar || it.name == "AndroidManifest.xml" || it.name == "R.txt" ||
                        it.name == "META-INF/com/android/build/gradle/aar-metadata.properties"
                })
                aar.getInputStream(jar).use { TrackBytecode.checkJar(it) }
            }
            else -> error("Expected a JAR or AAR")
        }
    }

    // Check the published KLIB's structure and identity. This does not interpret Kotlin/Native IR bodies.
    fun checkNative(files: FileCollection) = check(files) { file ->
        val paths = hashSetOf<String>()
        fun inspect(path: String, input: InputStream) {
            require(paths.add(path))
            when (path) {
                "default/manifest" -> {
                    val manifest = Properties().apply { load(input) }
                    require(manifest.getProperty("unique_name") == "${HopiModules.GROUP}:${HopiModules.TRACK}")
                    require(manifest.getProperty("short_name") == HopiModules.TRACK)
                    require(manifest.getProperty("depends") == "stdlib")
                    require(manifest.getProperty("native_targets") in setOf("ios_arm64", "ios_simulator_arm64"))
                }
                "default/linkdata/module" -> Unit
                TRACK_FRAGMENT -> {
                    val metadata = input.readBytes().decodeToString()
                    require("HopiAnalytics" in metadata && "track" in metadata && "HopiAnalyticsRuntime" !in metadata)
                }
                // No other package fragments, native libraries or cinterop payloads.
                else -> require(path.substringBeforeLast('/') == "default/ir" && path.substringAfterLast('.') in setOf("knb", "knd", "knf", "knt"))
            }
        }
        if (file.isDirectory) {
            file.walkTopDown().onFail { _, cause -> throw cause }.filter { it.isFile }.forEach { entry ->
                entry.inputStream().use { inspect(entry.relativeTo(file).invariantSeparatorsPath, it) }
            }
        } else {
            ZipFile(file).use { klib ->
                for (entry in klib.entries()) {
                    if (!entry.isDirectory) klib.getInputStream(entry).use { inspect(entry.name, it) }
                }
            }
        }
        require(paths.containsAll(listOf("default/manifest", "default/linkdata/module", TRACK_FRAGMENT, "default/ir/bodies.knb")))
    }

    private fun check(files: FileCollection, inspect: (File) -> Unit) {
        for (file in files) {
            try {
                inspect(file)
            } catch (failure: Exception) {
                throw GradleException("Invalid hopi-track release stub in $file. Use the official hopi-track at $HOPI_VERSION.", failure)
            }
        }
    }
}

// AGP supplies ASM on Android. Do not load it for a build with the Kotlin/Native plugin alone.
private object TrackBytecode {
    private const val CLASS = "dev/koga/hopi/analytics/HopiAnalytics"

    fun checkJar(input: InputStream) {
        var found = false
        ZipInputStream(input).use { jar ->
            for (entry in generateSequence { jar.nextEntry }) {
                if (entry.isDirectory) continue
                when (entry.name) {
                    "META-INF/MANIFEST.MF", "META-INF/hopi-track.kotlin_module" -> Unit
                    "$CLASS.class" -> {
                        require(!found)
                        checkClass(ClassReader(jar))
                        found = true
                    }
                    else -> error("Unexpected ${entry.name}")
                }
            }
        }
        require(found)
    }

    private fun checkClass(reader: ClassReader) {
        val type = ClassNode()
        reader.accept(type, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        require(type.name == CLASS && type.superName == "java/lang/Object" && type.interfaces.isEmpty())
        require(type.access == (Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER))
        val instance = type.fields.single()
        require(instance.name == "INSTANCE" && instance.desc == "L$CLASS;" &&
            instance.access == (Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL))
        require(type.methods.size == 4)
        fun code(name: String, descriptor: String, access: Int) = type.methods.single {
            it.name == name && it.desc == descriptor && it.access == access && it.tryCatchBlocks.isEmpty()
        }.instructions.toArray()

        for (parameters in listOf("Ljava/lang/String;", "Ljava/lang/String;Ljava/util/Map;")) {
            val track = code("track", "($parameters)V", Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL)
            require(track.single().opcode == Opcodes.RETURN)
        }

        fun MethodInsnNode.constructs(type: String) =
            opcode == Opcodes.INVOKESPECIAL && owner == type && name == "<init>" && desc == "()V"

        val init = code("<init>", "()V", Opcodes.ACC_PRIVATE)
        require(init.size == 3 && init[0].opcode == Opcodes.ALOAD && (init[0] as VarInsnNode).`var` == 0 &&
            (init[1] as MethodInsnNode).constructs("java/lang/Object") && init[2].opcode == Opcodes.RETURN)
        val static = code("<clinit>", "()V", Opcodes.ACC_STATIC)
        require(static.size == 5 && static[0].opcode == Opcodes.NEW && (static[0] as TypeInsnNode).desc == CLASS &&
            static[1].opcode == Opcodes.DUP && (static[2] as MethodInsnNode).constructs(CLASS) &&
            static[3].opcode == Opcodes.PUTSTATIC && static[4].opcode == Opcodes.RETURN)
        val store = static[3] as FieldInsnNode
        require(store.owner == CLASS && store.name == instance.name && store.desc == instance.desc)
    }
}
