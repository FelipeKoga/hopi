package dev.koga.hopi.gradle

import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationContext
import dev.koga.hopi.instrument.HookDescriptors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.testfixtures.ProjectBuilder
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/** Firebase capture on Android: when the plugin asks for it, and what AGP's entry then does to a class. */
class HopiFirebaseCaptureUnitTest {
    private val project: Project = ProjectBuilder.builder().build()

    @Test
    fun itNeedsFirebaseAndAnEnabledAnalyticsBlock() {
        fun captures(configure: HopiAnalyticsExtension.() -> Unit): Boolean {
            val analytics = ProjectBuilder.builder().build().extensions.create("hopi", HopiExtension::class.java).apply { applyDefaults() }.analytics
            return HopiAndroid.capturesFirebase(analytics.apply(configure))
        }
        assertFalse(captures { })
        assertFalse(captures { enabled.set(true) })
        assertTrue(captures { firebase.set(true) })
        assertTrue(captures { firebase.set(true); enabled.set(true) })
        assertFalse(captures { firebase.set(true); enabled.set(false) })
    }

    @Test
    fun theFactoryRewritesFirebaseCallsWithoutTheNetworkTool() {
        val factory = factory(network = false, firebase = true)
        assertTrue(factory.isInstrumentable(classData("com.example.Screen")))
        assertFalse(factory.isInstrumentable(classData("com.google.firebase.analytics.FirebaseAnalytics")))
        assertEquals(setOf(HookDescriptors.FIREBASE_HOOKS), hooksIn(factory))
    }

    @Test
    fun withFirebaseOffTheFactoryLeavesItsCallsAlone() {
        val network = factory(network = true, firebase = false)
        assertTrue(network.isInstrumentable(classData("com.example.Screen")))
        assertEquals(setOf(HookDescriptors.URL_HOOKS), hooksIn(network))
        assertEquals(setOf(HookDescriptors.URL_HOOKS, HookDescriptors.FIREBASE_HOOKS), hooksIn(factory(network = true, firebase = true)))
        assertFalse(factory(network = false, firebase = false).isInstrumentable(classData("com.example.Screen")))
    }

    private fun factory(network: Boolean, firebase: Boolean): HopiClassVisitorFactory {
        val values = project.objects.newInstance(HopiClassVisitorFactory.Parameters::class.java)
        values.okhttp.set(network)
        values.urlConnection.set(network)
        values.firebaseAnalytics.set(firebase)
        return object : HopiClassVisitorFactory() {
            override val parameters: Property<Parameters> = project.objects.property(Parameters::class.java).value(values)
            override val instrumentationContext: InstrumentationContext = object : InstrumentationContext {
                override val apiVersion: Property<Int> = project.objects.property(Int::class.javaObjectType).value(Opcodes.ASM9)
            }
        }
    }

    /** Hopi's hook classes that a class calling both `URL.openStream` and `logEvent` calls after [factory]'s visitor. */
    private fun hooksIn(factory: HopiClassVisitorFactory): Set<String> {
        val data = classData("com.example.Screen")
        val context = object : ClassContext {
            override val currentClassData: ClassData = data
            override fun loadClassData(className: String): ClassData? = null
        }
        val writer = ClassWriter(0)
        ClassReader(screen()).accept(factory.createClassVisitor(context, writer), 0)
        val hooks = sortedSetOf<String>()
        ClassReader(writer.toByteArray()).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor =
                    object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                            if (owner.startsWith("dev/koga/hopi/")) hooks += owner
                        }
                    }
            },
            0,
        )
        return hooks
    }

    private fun screen(): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "com/example/Screen", null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_STATIC, "open", "(L${HookDescriptors.FIREBASE_ANALYTICS};Ljava/net/URL;)V", null, null).apply {
            visitCode()
            visitVarInsn(Opcodes.ALOAD, 1)
            visitMethodInsn(Opcodes.INVOKEVIRTUAL, HookDescriptors.URL, "openStream", "()Ljava/io/InputStream;", false)
            visitInsn(Opcodes.POP)
            visitVarInsn(Opcodes.ALOAD, 0)
            visitLdcInsn("open")
            visitInsn(Opcodes.ACONST_NULL)
            visitMethodInsn(Opcodes.INVOKEVIRTUAL, HookDescriptors.FIREBASE_ANALYTICS, HookDescriptors.LOG_EVENT, HookDescriptors.LOG_EVENT_DESCRIPTOR, false)
            visitInsn(Opcodes.RETURN)
            visitMaxs(3, 2)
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
