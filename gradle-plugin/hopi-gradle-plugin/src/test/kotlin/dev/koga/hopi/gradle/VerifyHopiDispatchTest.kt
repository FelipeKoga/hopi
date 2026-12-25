package dev.koga.hopi.gradle

import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationContext
import dev.koga.hopi.instrument.HookDescriptors
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.testfixtures.ProjectBuilder
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

/** `verify<Variant>HopiDispatch` over the classes AGP's entry leaves, in jars and directories. */
class VerifyHopiDispatchTest {
    private val root: File = Files.createTempDirectory("hopi-dispatch").toFile()
    private val project: Project = ProjectBuilder.builder().withProjectDir(root).build()

    @AfterTest
    fun delete() {
        root.deleteRecursively()
    }

    @Test
    fun theFactoryInstrumentsTheDispatchersClassAlone() {
        val factory = factory()
        assertTrue(factory.isInstrumentable(classData("demo.Tracker")))
        assertFalse(factory.isInstrumentable(classData("demo.Screen")))
        assertFalse(factory(observe = false).isInstrumentable(classData("demo.Tracker")))
    }

    @Test
    fun oneInstrumentedClassInAJarOrADirectoryPasses() {
        verify(directories = listOf(directory("app", "demo/Tracker" to instrumented())), jars = listOf(jar("other", "demo/Screen" to tracker("demo/Screen"))))
        verify(jars = listOf(jar("library", "demo/Tracker" to instrumented())))
        // Gradle can list a directory that a module without sources never wrote.
        verify(jars = listOf(jar("library", "demo/Tracker" to instrumented())), directories = listOf(root.resolve("absent")))
        val nested = instrumented("demo/Outer\$Tracker", owner = "demo.Outer.Tracker")
        verify(owner = "demo.Outer.Tracker", directories = listOf(directory("nested", "demo/Outer\$Tracker" to nested)))
    }

    @Test
    fun aMissingClassFails() {
        val message = failure(directories = listOf(directory("app", "demo/Screen" to tracker("demo/Screen"))))
        assertEquals("Hopi: analytics { observe(\"demo.Tracker.dispatch\") } in variant debug: found no class demo.Tracker in the app or its dependencies.", message)
        assertContains(failure(), "found no class demo.Tracker")
        // Only the case differs, which macOS's file system ignores.
        assertContains(failure(directories = listOf(directory("case", "demo/tracker" to instrumented("demo/tracker")))), "found no class demo.Tracker")
    }

    @Test
    fun aClassFoundTwiceFails() {
        val app = directory("app", "demo/Tracker" to instrumented())
        val library = jar("library", "demo/Tracker" to instrumented())
        val message = failure(jars = listOf(library), directories = listOf(app))
        assertContains(message, "found 2 classes named demo.Tracker")
        assertContains(message, library.path)
        assertContains(message, app.path)
        // The same dotted name, as a class of a package and as a nested class.
        val both = directory("both", "demo/Outer/Tracker" to tracker("demo/Outer/Tracker"), "demo/Outer\$Tracker" to tracker("demo/Outer\$Tracker"))
        assertContains(failure(owner = "demo.Outer.Tracker", directories = listOf(both)), "found 2 classes")
    }

    @Test
    fun aClassWithoutTheMethodOrLeftOutOfTheInstrumentationFails() {
        assertContains(failure(method = "send", directories = listOf(directory("app", "demo/Tracker" to instrumented()))), "declares no send(String, java.util.Map)")
        assertContains(failure(directories = listOf(directory("excluded", "demo/Tracker" to tracker()))), "was not instrumented")
    }

    /** The bridge catches the error a runtime of another version causes, so only the build can report it. */
    @Test
    fun aRuntimeWithoutTheHookFails() {
        val app = listOf(directory("app", "demo/Tracker" to instrumented()))
        assertContains(failure(directories = app, runtime = null), "found no class dev.koga.hopi.analytics.HopiDispatch in the app's dependencies. Use ")
        val other = failure(directories = app, runtime = hook("(Ljava/lang/String;Ljava/util/Map;)V"))
        assertContains(other, "has no public capture(String, java.util.Map, String) on a public INSTANCE. Use ")
        assertContains(other, root.resolve("runtime.jar").path)
    }

    @Test
    fun otherFieldsThanTheObservedOnesFail() {
        val app = listOf(directory("app", "demo/Tracker" to instrumented()))
        assertContains(failure(directories = app, fields = "value"), "the bridge's call to capture is not the expected one")
    }

    private fun verify(
        owner: String = "demo.Tracker",
        method: String = "dispatch",
        jars: List<File> = emptyList(),
        directories: List<File> = emptyList(),
        fields: String = "",
        runtime: ByteArray? = hook(),
    ) {
        val task = project.tasks.create("verify${project.tasks.size}HopiDispatch", VerifyHopiDispatch::class.java)
        task.variantName.set("debug")
        task.owner.set(owner)
        task.method.set(method)
        task.fields.set(fields)
        task.jars.set((jars + listOfNotNull(runtime?.let { jar("runtime", HookDescriptors.DISPATCH_HOOK to it) })).map { project.layout.projectDirectory.file(it.path) })
        task.directories.set(directories.map { project.layout.projectDirectory.dir(it.path) })
        task.verify()
    }

    private fun failure(
        owner: String = "demo.Tracker",
        method: String = "dispatch",
        jars: List<File> = emptyList(),
        directories: List<File> = emptyList(),
        fields: String = "",
        runtime: ByteArray? = hook(),
    ): String = assertFailsWith<GradleException> { verify(owner, method, jars, directories, fields, runtime) }.message!!

    /** The runtime's `HopiDispatch`, with a `capture` of this descriptor. */
    private fun hook(capture: String = HookDescriptors.CAPTURE_DESCRIPTOR): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, HookDescriptors.DISPATCH_HOOK, null, "java/lang/Object", null)
        writer.visitField(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "INSTANCE", "L${HookDescriptors.DISPATCH_HOOK};", null, null).visitEnd()
        writer.visitMethod(Opcodes.ACC_PUBLIC, HookDescriptors.CAPTURE, capture, null, null).apply {
            visitCode()
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 4)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun directory(name: String, vararg classes: Pair<String, ByteArray>): File = root.resolve(name).also { directory ->
        for ((path, bytes) in classes) directory.resolve("$path.class").apply { parentFile.mkdirs() }.writeBytes(bytes)
    }

    private fun jar(name: String, vararg classes: Pair<String, ByteArray>): File = root.resolve("$name.jar").also { jar ->
        ZipOutputStream(jar.outputStream()).use { zip ->
            for ((path, bytes) in classes) {
                zip.putNextEntry(ZipEntry("$path.class"))
                zip.write(bytes)
            }
        }
    }

    private fun factory(owner: String = "demo.Tracker", observe: Boolean = true): HopiClassVisitorFactory {
        val values = project.objects.newInstance(HopiClassVisitorFactory.Parameters::class.java)
        values.okhttp.set(false)
        values.urlConnection.set(false)
        values.firebaseAnalytics.set(false)
        if (observe) {
            values.dispatchOwner.set(owner)
            values.dispatchMethod.set("dispatch")
            values.dispatchFields.set("")
        }
        return object : HopiClassVisitorFactory() {
            override val parameters: Property<Parameters> = project.objects.property(Parameters::class.java).value(values)
            override val instrumentationContext: InstrumentationContext = object : InstrumentationContext {
                override val apiVersion: Property<Int> = project.objects.property(Int::class.javaObjectType).value(Opcodes.ASM9)
            }
        }
    }

    private fun instrumented(name: String = "demo/Tracker", owner: String = name.replace('/', '.')): ByteArray {
        val context = object : ClassContext {
            override val currentClassData: ClassData = classData(name.replace('/', '.'))
            override fun loadClassData(className: String): ClassData? = null
        }
        val writer = ClassWriter(0)
        val visitor: ClassVisitor = factory(owner).createClassVisitor(context, writer)
        ClassReader(tracker(name)).accept(visitor, ClassReader.EXPAND_FRAMES)
        return writer.toByteArray()
    }

    private fun tracker(name: String = "demo/Tracker"): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC, "dispatch", "(Ljava/lang/String;Ljava/util/Map;)V", null, null).apply {
            visitCode()
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 3)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun classData(name: String): ClassData = object : ClassData {
        override val className: String = name
        override val classAnnotations: List<String> = emptyList()
        override val interfaces: List<String> = emptyList()
        override val superClasses: List<String> = listOf("java.lang.Object")
    }
}
