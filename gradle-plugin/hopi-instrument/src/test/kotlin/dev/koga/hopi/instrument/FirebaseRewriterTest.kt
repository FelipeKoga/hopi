package dev.koga.hopi.instrument

import java.io.File
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import javax.tools.ToolProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.BasicVerifier

class FirebaseRewriterTest {
    private val firebaseOnly = HopiRewriter.Options(okhttp = false, urlConnection = false, firebaseAnalytics = true)

    /** The names hopi-analytics' HopiFirebaseHooksTest checks its hook against. */
    @Test
    fun theHookIsTheOneHopiAnalyticsHas() {
        assertEquals("dev/koga/hopi/analytics/internal/HopiFirebaseHooks", HookDescriptors.FIREBASE_HOOKS)
        assertEquals("logEvent", HookDescriptors.LOG_EVENT)
        assertEquals("(Ljava/lang/String;Landroid/os/Bundle;)V", HookDescriptors.LOG_EVENT_DESCRIPTOR)
    }

    @Test
    fun everyCallAndMethodReferenceGoesThroughOneBridgeAndNothingElseChanges() {
        val original = CLASSES.getValue("fixture/Calls")
        val rewrites = mutableListOf<String>()
        val rewritten = HopiRewriter.rewrite(original, firebaseOnly) { _, what -> rewrites += what }
        val before = node(original)
        val after = node(rewritten)

        val label = "FirebaseAnalytics.logEvent(Ljava/lang/String;Landroid/os/Bundle;)V"
        // A plain call, one before super(), one in a try block, one in a lambda; a bound and an unbound reference.
        assertEquals(mapOf("call $label" to 4, "handle $label" to 2), rewrites.groupingBy { it }.eachCount())

        assertEquals(before.methods.map { it.name + it.desc } + BRIDGE, after.methods.map { it.name + it.desc })
        for ((old, new) in before.methods.zip(after.methods)) {
            assertEquals(old.maxStack, new.maxStack, old.name)
            assertEquals(old.maxLocals, new.maxLocals, old.name)
            assertSameExceptBridge(old, new)
        }
        assertBridge(after, isInterface = false)
        after.methods.forEach { verify(after.name, it) }
    }

    @Test
    fun theHookRunsOnceBeforeEachCallWithTheSameArguments() {
        val run = Fixture(firebaseOnly)
        val bundle = run.bundle()
        run.calls("plain", run.analytics, "a", bundle)
        run.calls("inTry", run.analytics, "b", bundle)
        run.calls("inLambda", run.analytics, "c", bundle)
        run.calls("bound", run.analytics, "d", bundle)
        run.calls("unbound", run.analytics, "e", bundle)
        run.calls("beforeSuper", run.analytics, "f", bundle)
        run.calls("plain", run.analytics, null, null)
        val expected = listOf("a", "b", "c", "d", "e", "f", null).flatMap { name ->
            val params = if (name == null) null else bundle
            listOf(listOf("hook", name, params), listOf("real", name, params))
        }
        assertEquals(expected.map { it.take(2) }, run.log.map { it.take(2) })
        for ((want, got) in expected.zip(run.log)) assertSame(want[2], got[2], "the Bundle itself, not a copy")
    }

    @Test
    fun theProvidersExceptionsReachTheSameHandler() {
        val run = Fixture(firebaseOnly)
        val plain = assertFailsWith<InvocationTargetException> { run.calls("plain", run.analytics, "throw", null) }
        assertEquals("from the provider", plain.targetException.message)
        assertEquals("caught from the provider", run.calls("inTry", run.analytics, "throw", null))
        val nullReceiver = assertFailsWith<InvocationTargetException> { run.calls("plain", null, "a", null) }
        assertTrue(nullReceiver.targetException is NullPointerException)
    }

    @Test
    fun anInterfacesDefaultAndStaticMethodsHoldTheBridgeToo() {
        val rewritten = node(HopiRewriter.rewrite(CLASSES.getValue("fixture/Tracker"), firebaseOnly))
        assertBridge(rewritten, isInterface = true)
        rewritten.methods.forEach { verify(rewritten.name, it) }
        val run = Fixture(firebaseOnly)
        run.calls("throughInterface", run.analytics, "i", null)
        assertEquals(listOf("hook", "real", "hook", "real"), run.log.map { it[0] })
    }

    /** Java 7's interfaces cannot hold a static method, and only their initializer has code. */
    @Test
    fun anInterfaceOlderThanJava8IsLeftAsItIs() {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V1_7, Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT, "fixture/Old", null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).apply {
            visitCode()
            repeat(3) { visitInsn(Opcodes.ACONST_NULL) }
            visitMethodInsn(Opcodes.INVOKEVIRTUAL, HookDescriptors.FIREBASE_ANALYTICS, HookDescriptors.LOG_EVENT, HookDescriptors.LOG_EVENT_DESCRIPTOR, false)
            visitInsn(Opcodes.RETURN)
            visitMaxs(3, 0)
            visitEnd()
        }
        writer.visitEnd()
        val bytes = writer.toByteArray()
        assertSame(bytes, HopiRewriter.rewrite(bytes, firebaseOnly))
    }

    @Test
    fun aSecondPassChangesNothing() {
        val once = HopiRewriter.rewrite(CLASSES.getValue("fixture/Calls"), firebaseOnly)
        assertSame(once, HopiRewriter.rewrite(once, firebaseOnly))
    }

    /** A class rewritten before that gained a call since then keeps its one bridge. */
    @Test
    fun aClassThatHasTheBridgeGetsNoSecondOne() {
        val partly = node(HopiRewriter.rewrite(CLASSES.getValue("fixture/Calls"), firebaseOnly))
        val direct = MethodInsnNode(Opcodes.INVOKEVIRTUAL, HookDescriptors.FIREBASE_ANALYTICS, HookDescriptors.LOG_EVENT, HookDescriptors.LOG_EVENT_DESCRIPTOR, false)
        val plain = partly.methods.single { it.name == "plain" }
        plain.instructions.set(plain.instructions.toArray().filterIsInstance<MethodInsnNode>().single(), direct)
        val again = node(HopiRewriter.rewrite(ClassWriter(0).also(partly::accept).toByteArray(), firebaseOnly))
        assertBridge(again, isInterface = false)
    }

    @Test
    fun theProvidersOwnClassesAreNotObservedButItsKotlinExtensionIs() {
        for (name in listOf("com/google/firebase/analytics/FirebaseAnalytics", "com/google/firebase/analytics/Internal", "com/google/android/gms/measurement/Internal")) {
            assertFalse(HopiRewriter.isInstrumentable(name.replace('/', '.'), firebaseOnly), name)
            val bytes = CLASSES.getValue(name)
            assertSame(bytes, HopiRewriter.rewrite(bytes, firebaseOnly), name)
            // Taken for the URL hooks, it is still not observed.
            assertSame(bytes, HopiRewriter.rewrite(bytes, firebaseOnly.copy(urlConnection = true)), name)
        }
        val extension = "com/google/firebase/analytics/ktx/AnalyticsKt"
        assertBridge(node(HopiRewriter.rewrite(CLASSES.getValue(extension), firebaseOnly)), isInterface = false)
        val run = Fixture(firebaseOnly)
        run.calls("throughExtension", run.analytics, "x", null)
        assertEquals(listOf("hook", "real"), run.log.map { it[0] })
        // An app may live under Firebase's own prefix, as its samples do.
        assertTrue(HopiRewriter.isInstrumentable("com.google.firebase.quickstart.analytics.MainActivity", firebaseOnly))
    }

    @Test
    fun onlyThePublicMethodOfThatClassIsRewritten() {
        val bytes = CLASSES.getValue("fixture/Lookalikes")
        assertSame(bytes, HopiRewriter.rewrite(bytes, firebaseOnly))
    }

    @Test
    fun networkAndFirebaseAreRewrittenIndependently() {
        val both = CLASSES.getValue("fixture/Both")
        fun hooks(options: HopiRewriter.Options): Set<String> = node(HopiRewriter.rewrite(both, options)).methods
            .flatMap { it.instructions.toArray().filterIsInstance<MethodInsnNode>() }
            .map { it.owner }.filterTo(sortedSetOf()) { it.startsWith("dev/koga/hopi/") }
        assertEquals(setOf(HookDescriptors.FIREBASE_HOOKS), hooks(firebaseOnly))
        assertEquals(setOf(HookDescriptors.URL_HOOKS), hooks(HopiRewriter.Options()))
        assertEquals(setOf(HookDescriptors.FIREBASE_HOOKS, HookDescriptors.URL_HOOKS), hooks(HopiRewriter.Options(firebaseAnalytics = true)))

        val none = HopiRewriter.Options(okhttp = false, urlConnection = false)
        assertSame(both, HopiRewriter.rewrite(both, none))
        assertFalse(HopiRewriter.isInstrumentable("fixture.Both", none))
        assertTrue(HopiRewriter.isInstrumentable("fixture.Both", firebaseOnly))
        assertFalse(HopiRewriter.isInstrumentable("dev.koga.hopi.android.internal.HopiUrlHooks", firebaseOnly))
    }

    /** One private static synthetic bridge: the hook, then the real call, each once and with the same arguments. */
    private fun assertBridge(node: ClassNode, isInterface: Boolean) {
        val bridge = node.methods.single { it.name == HookDescriptors.FIREBASE_BRIDGE }
        assertEquals(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC, bridge.access)
        assertEquals(
            listOf(
                "25 1", "25 2", "184 ${HookDescriptors.FIREBASE_HOOKS}.logEvent${HookDescriptors.LOG_EVENT_DESCRIPTOR}",
                "25 0", "25 1", "25 2", "182 ${HookDescriptors.FIREBASE_ANALYTICS}.logEvent${HookDescriptors.LOG_EVENT_DESCRIPTOR}",
                "177",
            ),
            bridge.instructions.toArray().map(::describe),
        )
        for (method in node.methods - bridge) {
            for (instruction in method.instructions) {
                if (instruction is MethodInsnNode) {
                    assertFalse(instruction.owner == HookDescriptors.FIREBASE_ANALYTICS, "${method.name} still calls Firebase")
                    if (instruction.name == HookDescriptors.FIREBASE_BRIDGE) assertEquals(isInterface, instruction.itf)
                }
                if (instruction is InvokeDynamicInsnNode) {
                    assertFalse(instruction.bsmArgs.any { it is Handle && it.owner == HookDescriptors.FIREBASE_ANALYTICS }, method.name)
                }
            }
        }
    }

    private fun assertSameExceptBridge(old: MethodNode, new: MethodNode) {
        val a = old.instructions.toArray().filter { it.opcode >= 0 }
        val b = new.instructions.toArray().filter { it.opcode >= 0 }
        assertEquals(a.size, b.size, old.name)
        for ((x, y) in a.zip(b)) {
            if (x is MethodInsnNode && x.owner == HookDescriptors.FIREBASE_ANALYTICS) {
                assertEquals("184 fixture/Calls.$BRIDGE", describe(y))
            } else {
                assertEquals(describe(x), describe(y), old.name)
            }
        }
    }

    private fun describe(instruction: AbstractInsnNode): String = when (instruction) {
        is MethodInsnNode -> "${instruction.opcode} ${instruction.owner}.${instruction.name}${instruction.desc}"
        is VarInsnNode -> "${instruction.opcode} ${instruction.`var`}"
        is InvokeDynamicInsnNode -> "${instruction.opcode} ${instruction.name}${instruction.desc}"
        else -> "${instruction.opcode}"
    }

    private fun verify(owner: String, method: MethodNode) {
        if (method.instructions.size() > 0) Analyzer(BasicVerifier()).analyze(owner, method)
    }

    private fun node(bytes: ByteArray): ClassNode = ClassNode().also { ClassReader(bytes).accept(it, 0) }

    /** The fixture's classes, each rewritten with [options], loaded (so verified by the JVM) apart from other tests'. */
    private class Fixture(options: HopiRewriter.Options) {
        private val loader = object : ClassLoader(FirebaseRewriterTest::class.java.classLoader) {
            override fun findClass(name: String): Class<*> {
                val bytes = CLASSES[name.replace('.', '/')] ?: throw ClassNotFoundException(name)
                val rewritten = HopiRewriter.rewrite(bytes, options)
                return defineClass(name, rewritten, 0, rewritten.size)
            }
        }
        private val analyticsClass = loader.loadClass("com.google.firebase.analytics.FirebaseAnalytics")
        private val bundleClass = loader.loadClass("android.os.Bundle")
        val analytics: Any = analyticsClass.getConstructor().newInstance()

        /** What ran, in order: `[hook or real, name, params]`. */
        @Suppress("UNCHECKED_CAST")
        val log: List<List<Any?>> = loader.loadClass("fixture.Log").getField("ENTRIES").get(null) as List<List<Any?>>

        fun bundle(): Any = bundleClass.getConstructor().newInstance()

        fun calls(method: String, analytics: Any?, name: String?, params: Any?): Any? =
            loader.loadClass("fixture.Calls").getMethod(method, analyticsClass, String::class.java, bundleClass).invoke(null, analytics, name, params)
    }

    private companion object {
        const val BRIDGE = HookDescriptors.FIREBASE_BRIDGE + HookDescriptors.FIREBASE_BRIDGE_DESCRIPTOR

        private const val IMPORTS = "import android.os.Bundle; import com.google.firebase.analytics.FirebaseAnalytics;"

        val CLASSES: Map<String, ByteArray> by lazy {
            compile(
                mapOf(
                    "android/os/Bundle.java" to "package android.os; public final class Bundle {}",
                    "fixture/Log.java" to """
                        package fixture;
                        public final class Log {
                            public static final java.util.List<java.util.List<Object>> ENTRIES = new java.util.ArrayList<>();
                            public static void add(String what, String name, Object params) { ENTRIES.add(java.util.Arrays.asList(what, name, params)); }
                        }
                    """,
                    "com/google/firebase/analytics/FirebaseAnalytics.java" to """
                        package com.google.firebase.analytics;
                        import android.os.Bundle;
                        public final class FirebaseAnalytics {
                            public void logEvent(String name, Bundle params) {
                                fixture.Log.add("real", name, params);
                                if ("throw".equals(name)) throw new IllegalStateException("from the provider");
                            }
                            public void logEvent(String name) { logEvent(name, null); }
                            public void setUserId(String id) {}
                        }
                    """,
                    "com/google/firebase/analytics/Internal.java" to
                        "package com.google.firebase.analytics; public class Internal { void log(FirebaseAnalytics fa) { fa.logEvent(\"internal\", null); } }",
                    "com/google/android/gms/measurement/Internal.java" to
                        "package com.google.android.gms.measurement; $IMPORTS public class Internal { void log(FirebaseAnalytics fa) { fa.logEvent(\"internal\", null); } }",
                    "com/google/firebase/analytics/ktx/AnalyticsKt.java" to """
                        package com.google.firebase.analytics.ktx; $IMPORTS
                        public final class AnalyticsKt { public static void logEvent(FirebaseAnalytics fa, String name, Bundle params) { fa.logEvent(name, params); } }
                    """,
                    "dev/koga/hopi/analytics/internal/HopiFirebaseHooks.java" to """
                        package dev.koga.hopi.analytics.internal;
                        public final class HopiFirebaseHooks { public static void logEvent(String name, android.os.Bundle params) { fixture.Log.add("hook", name, params); } }
                    """,
                    "fixture/Tracker.java" to """
                        package fixture; $IMPORTS
                        public interface Tracker {
                            default void track(FirebaseAnalytics fa, String name, Bundle params) { fa.logEvent(name, params); }
                            static void trackStatic(FirebaseAnalytics fa, String name, Bundle params) { fa.logEvent(name, params); }
                        }
                    """,
                    "fixture/Lookalikes.java" to """
                        package fixture; $IMPORTS
                        public class Lookalikes {
                            void logEvent(String name, Bundle params) {}
                            void all(FirebaseAnalytics fa, Bundle params) { logEvent("own", params); fa.logEvent("overload"); fa.setUserId("u"); }
                        }
                    """,
                    "fixture/Both.java" to """
                        package fixture; $IMPORTS
                        public class Both { void both(FirebaseAnalytics fa, java.net.URL url) throws Exception { url.openStream(); fa.logEvent("n", null); } }
                    """,
                    "fixture/Calls.java" to """
                        package fixture; $IMPORTS
                        public class Calls extends Base {
                            interface Bound { void log(String name, Bundle params); }
                            interface Unbound { void log(FirebaseAnalytics fa, String name, Bundle params); }

                            Calls(FirebaseAnalytics fa, String name, Bundle params) { super(log(fa, name, params)); }
                            private static int log(FirebaseAnalytics fa, String name, Bundle params) { fa.logEvent(name, params); return 0; }

                            public static void beforeSuper(FirebaseAnalytics fa, String name, Bundle params) { new Calls(fa, name, params); }
                            public static void plain(FirebaseAnalytics fa, String name, Bundle params) { fa.logEvent(name, params); }
                            public static String inTry(FirebaseAnalytics fa, String name, Bundle params) {
                                String result = "none";
                                try { fa.logEvent(name, params); result = "logged"; } catch (IllegalStateException e) { result = "caught " + e.getMessage(); }
                                return result;
                            }
                            public static void inLambda(FirebaseAnalytics fa, String name, Bundle params) { Runnable r = () -> fa.logEvent(name, params); r.run(); }
                            public static void bound(FirebaseAnalytics fa, String name, Bundle params) { Bound b = fa::logEvent; b.log(name, params); }
                            public static void unbound(FirebaseAnalytics fa, String name, Bundle params) { Unbound u = FirebaseAnalytics::logEvent; u.log(fa, name, params); }
                            public static void throughInterface(FirebaseAnalytics fa, String name, Bundle params) {
                                new Tracker() {}.track(fa, name, params);
                                Tracker.trackStatic(fa, name, params);
                            }
                            public static void throughExtension(FirebaseAnalytics fa, String name, Bundle params) {
                                com.google.firebase.analytics.ktx.AnalyticsKt.logEvent(fa, name, params);
                            }
                        }
                        class Base { Base(int ignored) {} }
                    """,
                ),
            )
        }

        /** Compiles Java sources with the JDK's compiler; returns class files by internal name. */
        private fun compile(sources: Map<String, String>): Map<String, ByteArray> {
            val root = Files.createTempDirectory("hopi-firebase-fixtures").toFile()
            try {
                val out = File(root, "out").apply { mkdirs() }
                val files = sources.map { (path, text) -> File(root, "src/$path").apply { parentFile.mkdirs(); writeText(text) } }
                val args = listOf("-d", out.path, "--release", "11", "-g") + files.map { it.path }
                assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, *args.toTypedArray()), "javac failed")
                return out.walkTopDown().filter { it.isFile && it.extension == "class" }
                    .associate { it.relativeTo(out).invariantSeparatorsPath.removeSuffix(".class") to it.readBytes() }
            } finally {
                root.deleteRecursively()
            }
        }
    }
}
