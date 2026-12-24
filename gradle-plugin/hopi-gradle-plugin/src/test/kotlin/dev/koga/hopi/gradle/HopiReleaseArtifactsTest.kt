package dev.koga.hopi.gradle

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder

class HopiReleaseArtifactsTest {
    private val root = Files.createTempDirectory("release-guard").toFile()

    @AfterTest
    fun clean() {
        root.deleteRecursively()
    }

    private fun archive(name: String, data: ByteArray): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use {
            it.putNextEntry(ZipEntry(name))
            it.write(data)
        }
        return bytes.toByteArray()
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
