package dev.koga.hopi.gradle

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

class HopiReleaseArtifactsTest {
    private val root = Files.createTempDirectory("release-guard").toFile()
    private val trackClass = "dev/koga/hopi/analytics/HopiAnalytics"

    @AfterTest
    fun clean() {
        root.deleteRecursively()
    }

    private fun archive(name: String, data: ByteArray): ByteArray = archive(name to data)

    private fun archive(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
            }
        }
        return bytes.toByteArray()
    }

    @Test
    fun localCopiesStayOutsideTheStubViewEvenBesideTheMatchingPublication() {
        val project = ProjectBuilder.builder().build()
        val files = root.resolve("repo").apply { mkdirs() }
        val module = "hopi-track-jvm"
        val published = files.resolve("$module-$HOPI_VERSION.jar").apply { writeBytes(archive("$trackClass.class", trackBytecode())) }
        val local = published.copyTo(root.resolve(published.name))
        project.repositories.flatDir { it.dirs(files) }
        val configuration = project.configurations.detachedConfiguration(
            project.dependencies.create("${HopiModules.GROUP}:$module:$HOPI_VERSION"), project.dependencies.create(project.files(local)),
        )
        val stub = HopiReleaseArtifacts.androidTrackFiles(configuration)
        val regular = HopiReleaseArtifacts.androidFiles(configuration)
        assertEquals(setOf(published), stub.files)
        assertEquals(setOf(local), regular.files)
        HopiTrackArtifacts.checkAndroid(stub)
        assertFailsWith<GradleException> { HopiReleaseArtifacts.check(regular) }
    }

    @Test
    fun theAndroidStubAllowsOnlyTheEmptyObjectInItsJar() {
        val project = ProjectBuilder.builder().build()
        val file = root.resolve("hopi-track.jar")
        val files = project.files(file)
        val api = "$trackClass.class" to trackBytecode()
        val jar = archive(api)
        val aar = root.resolve("hopi-track.aar").apply { writeBytes(archive("classes.jar", jar)) }
        assertFailsWith<GradleException> { HopiTrackArtifacts.checkAndroid(project.files(aar)) }
        file.writeBytes(jar)
        HopiTrackArtifacts.checkAndroid(files)
        assertFailsWith<GradleException> { HopiReleaseArtifacts.check(files) }
        for (unexpected in listOf(
            archive("classes.jar" to jar, "libs/sdk.jar" to jar),
            archive(api, "dev/koga/hopi/api/HopiRuntimes.class" to byteArrayOf()),
            archive("$trackClass.class", byteArrayOf()),
        )) {
            file.writeBytes(unexpected)
            assertFailsWith<GradleException> { HopiTrackArtifacts.checkAndroid(files) }
        }
        for (method in listOf("track", "<init>", "<clinit>")) {
            file.writeBytes(archive("$trackClass.class", trackBytecode(method)))
            assertFailsWith<GradleException>(method) { HopiTrackArtifacts.checkAndroid(files) }
        }
    }

    private fun trackBytecode(extraCall: String? = null): ByteArray {
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        val publicFinal = Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL
        writer.visit(Opcodes.V17, publicFinal or Opcodes.ACC_SUPER, trackClass, null, "java/lang/Object", null)
        writer.visitField(publicFinal or Opcodes.ACC_STATIC, "INSTANCE", "L$trackClass;", null, null).visitEnd()
        fun method(access: Int, name: String, desc: String, body: MethodVisitor.() -> Unit) {
            writer.visitMethod(access, name, desc, null, null).apply {
                visitCode()
                body()
                if (name == extraCall) visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "gc", "()V", false)
                visitInsn(Opcodes.RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
        }
        method(Opcodes.ACC_PRIVATE, "<init>", "()V") {
            visitVarInsn(Opcodes.ALOAD, 0)
            visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
        }
        method(Opcodes.ACC_STATIC, "<clinit>", "()V") {
            visitTypeInsn(Opcodes.NEW, trackClass)
            visitInsn(Opcodes.DUP)
            visitMethodInsn(Opcodes.INVOKESPECIAL, trackClass, "<init>", "()V", false)
            visitFieldInsn(Opcodes.PUTSTATIC, trackClass, "INSTANCE", "L$trackClass;")
        }
        method(publicFinal, "track", "(Ljava/lang/String;)V") {}
        method(publicFinal, "track", "(Ljava/lang/String;Ljava/util/Map;)V") {}
        writer.visitEnd()
        return writer.toByteArray()
    }

    @Test
    fun theTrackKlibNeedsItsOwnManifestAndSinglePackageEvenWhenUnpacked() {
        val project = ProjectBuilder.builder().build()
        val file = root.resolve("hopi-track.klib")
        val files = project.files(file)
        val manifest = "unique_name=${HopiModules.GROUP}\\:hopi-track\nshort_name=hopi-track\ndepends=stdlib\nnative_targets=ios_arm64"
        val fragment = "default/linkdata/package_dev.koga.hopi.analytics/0_analytics.knm"
        val entries = mapOf(
            "default/manifest" to manifest.encodeToByteArray(),
            "default/linkdata/module" to byteArrayOf(),
            fragment to "HopiAnalytics track".encodeToByteArray(),
            "default/ir/bodies.knb" to byteArrayOf(),
        )
        file.writeBytes(archive(*entries.toList().toTypedArray()))
        HopiTrackArtifacts.checkNative(files)
        assertFailsWith<GradleException> { HopiReleaseArtifacts.check(files) }
        for (extra in listOf(
            "default/manifest" to manifest.replace("hopi-track", "hopi-api").encodeToByteArray(),
            "default/manifest" to manifest.replace("stdlib", "stdlib sdk").encodeToByteArray(),
            fragment to "HopiAnalytics track HopiAnalyticsRuntime".encodeToByteArray(),
            "default/linkdata/package_dev.koga.hopi.analytics/1_analytics.knm" to byteArrayOf(),
            "default/linkdata/package_dev.koga.hopi.api/0_api.knm" to byteArrayOf(),
            "default/targets/ios_arm64/included/capture.a" to byteArrayOf(),
        )) {
            file.writeBytes(archive(*(entries + extra).toList().toTypedArray()))
            assertFailsWith<GradleException>(extra.first) { HopiTrackArtifacts.checkNative(files) }
        }
        val directory = root.resolve("unpacked")
        for ((path, bytes) in entries) directory.resolve(path).apply { parentFile.mkdirs(); writeBytes(bytes) }
        HopiTrackArtifacts.checkNative(project.files(directory))
        assertFailsWith<GradleException> { HopiReleaseArtifacts.check(project.files(directory)) }
    }

    @Test
    fun checksCodeInsideRenamedArchivesAndNestedAndroidJars() {
        val foreign = archive("com/example/Hopi.class", byteArrayOf())
        val api = archive("dev/koga/hopi/rules/HopiRules.class", byteArrayOf())
        val jar = root.resolve("unrelated.jar")
        jar.writeBytes(api)
        assertTrue(HopiReleaseArtifacts.containsHopi(jar))
        val aar = root.resolve("sdk.aar")
        for (name in listOf("classes.jar", "libs/bundled.jar")) {
            aar.writeBytes(archive(name, api))
            assertTrue(HopiReleaseArtifacts.containsHopi(aar))
            aar.writeBytes(archive(name, foreign))
            assertFalse(HopiReleaseArtifacts.containsHopi(aar))
        }
    }

    @Test
    fun theSamplePackageDoesNotExcludeItsSiblingsOrAnEntireProject() {
        val classes = root.resolve("classes/dev/koga/hopi")
        classes.resolve("sample/shared").mkdirs()
        classes.resolve("sample/shared/Screen.class").writeBytes(byteArrayOf())
        assertFalse(HopiReleaseArtifacts.containsHopi(root))
        classes.resolve("sampleextra").mkdirs()
        classes.resolve("sampleextra/Tool.class").writeBytes(byteArrayOf())
        assertTrue(HopiReleaseArtifacts.containsHopi(root))
    }

    @Test
    fun checksKlibPackagesAndInteropManifestsIncludingUnpackedLibraries() {
        val file = root.resolve("sdk.klib")
        val manifest = "unique_name=io.github.felipekoga.hopi\\:hopi-network-cinterop-urlsession".encodeToByteArray()
        file.writeBytes(archive("default/manifest", manifest))
        assertTrue(HopiReleaseArtifacts.containsHopi(file))
        file.writeBytes(archive("default/linkdata/package_dev.koga.hopi.ktor/0_ktor.knm", byteArrayOf()))
        assertTrue(HopiReleaseArtifacts.containsHopi(file))
        file.writeBytes(archive("default/manifest", "unique_name=com.example:hopi".encodeToByteArray()))
        assertFalse(HopiReleaseArtifacts.containsHopi(file))
        val directory = root.resolve("sdk")
        directory.resolve("default").mkdirs()
        directory.resolve("default/manifest").writeBytes(manifest)
        assertTrue(HopiReleaseArtifacts.containsHopi(directory))
    }

    @Test
    fun rejectsAnUnreadableArchive() {
        val file = root.resolve("broken.jar")
        file.writeText("invalid zip")
        val files = ProjectBuilder.builder().build().files(file)
        assertFailsWith<GradleException> { HopiReleaseArtifacts.check(files) }
    }
}
