package dev.koga.hopi.instrument

import java.io.File
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import javax.tools.ToolProvider
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode

class DispatchRewriterTest {
    /** The names hopi-api's HopiDispatch has. */
    @Test
    fun theHookIsHopiApisDispatch() {
        assertEquals("dev/koga/hopi/analytics/HopiDispatch", HookDescriptors.DISPATCH_HOOK)
        assertEquals("capture", HookDescriptors.CAPTURE)
        assertEquals("(Ljava/lang/String;Ljava/util/Map;Ljava/lang/String;)V", HookDescriptors.CAPTURE_DESCRIPTOR)
    }

    @Test
    fun theMethodStartsWithOneCallAndNothingElseOfTheClassChanges() {
        val rewrites = mutableListOf<String>()
        val before = node(CLASSES.getValue("fixture/Tracker"))
        val after = node(HopiRewriter.rewrite(CLASSES.getValue("fixture/Tracker"), options("fixture.Tracker.dispatch")) { _, what -> rewrites += what })
        assertEquals(listOf("entry dispatch$DESCRIPTOR"), rewrites)
        assertEquals(before.methods.map { it.name + it.desc } + (HookDescriptors.DISPATCH_BRIDGE + DESCRIPTOR), after.methods.map { it.name + it.desc })
        for ((old, new) in before.methods.zip(after.methods)) {
            assertEquals(old.maxLocals, new.maxLocals, old.name)
            assertEquals(old.tryCatchBlocks.size, new.tryCatchBlocks.size, old.name)
            val opcodes = opcodes(new)
            if (old.name == "dispatch" && old.desc == DESCRIPTOR) {
                assertEquals(listOf(Opcodes.ALOAD, Opcodes.ALOAD, Opcodes.INVOKESTATIC), opcodes.take(3))
                assertEquals(opcodes(old), opcodes.drop(3))
            } else {
                assertEquals(opcodes(old), opcodes, old.name)
            }
        }
        val bridge = after.methods.last()
        assertEquals(Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC, bridge.access)
        val field = bridge.instructions.filterIsInstance<FieldInsnNode>().single()
        assertEquals("178 ${HookDescriptors.DISPATCH_HOOK}.INSTANCE:L${HookDescriptors.DISPATCH_HOOK};", "${field.opcode} ${field.owner}.${field.name}:${field.desc}")
        val call = bridge.instructions.filterIsInstance<MethodInsnNode>().single()
        assertEquals("182 ${HookDescriptors.DISPATCH_HOOK}.capture${HookDescriptors.CAPTURE_DESCRIPTOR}", "${call.opcode} ${call.owner}.${call.name}${call.desc}")
        assertEquals("value,currency", bridge.instructions.filterIsInstance<LdcInsnNode>().single().cst)
    }

    @Test
    fun eachCallIsCapturedOnceBeforeTheBodyWithTheSameArguments() {
        val run = Fixture("fixture.Tracker.dispatch")
        val params = mapOf("value" to 2)
        run.call("dispatch", "purchase", params)
        run.call("dispatch", "purchase", params)
        run.call("dispatch", null, null)
        assertEquals(
            listOf("hook purchase value,currency", "body purchase", "hook purchase value,currency", "body purchase", "hook null value,currency", "body null"),
            run.log.map { it[0] },
        )
        for (entry in run.log.take(4)) assertSame(params, entry[1], "the Map itself, not a copy")
        run.log.clear()
        // Overloads are not observed.
        run.tracker.javaClass.getMethod("dispatch", String::class.java).invoke(run.tracker, "one")
        assertEquals(listOf("body one"), run.log.map { it[0] })
    }

    /** The loop's back edge goes to the body's first instruction, where javac puts a frame. */
    @Test
    fun aBodyThatLoopsToItsStartIsCapturedOnce() {
        val run = Fixture("fixture.Tracker.loop")
        run.call("loop", "three", null)
        assertEquals(listOf("hook three value,currency", "body", "body", "body"), run.log.map { it[0] })
        val empty = Fixture("fixture.Tracker.empty")
        empty.call("empty", "e", null)
        assertEquals(listOf("hook e value,currency"), empty.log.map { it[0] })
    }

    @Test
    fun whatTheHookThrowsNeverReachesTheAppAndWhatTheAppThrowsDoes() {
        val run = Fixture("fixture.Tracker.dispatch")
        run.call("dispatch", "hook fails", null)
        assertEquals(listOf("hook hook fails value,currency", "body hook fails"), run.log.map { it[0] })
        val thrown = assertFailsWith<InvocationTargetException> { run.call("dispatch", "body fails", null) }
        assertEquals("from the app", thrown.targetException.message)

        val missing = Fixture("fixture.Tracker.dispatch", without = "dev.koga.hopi.analytics.HopiDispatch")
        missing.call("dispatch", "no runtime", null)
        assertEquals(listOf("body no runtime"), missing.log.map { it[0] })
    }

    @Test
    fun otherClassesAndUnsuitableMethodsAreLeftAsTheyAre() {
        val target = options("fixture.Tracker.dispatch")
        assertTrue(HopiRewriter.isInstrumentable("fixture.Tracker", target))
        for (other in listOf("fixture.Tracker\$Nested", "fixture.Trackers", "other.Tracker")) assertFalse(HopiRewriter.isInstrumentable(other, target), other)
        val nested = CLASSES.getValue("fixture/Tracker\$Nested")
        assertSame(nested, HopiRewriter.rewrite(nested, target))
        for (method in listOf("fixture.Tracker.fixed", "fixture.Tracker.jni", "fixture.Tracker.hashMap", "fixture.Tracker.missing", "fixture.Base.dispatch", "fixture.Sink.dispatch", "fixture.Sink.standard")) {
            val bytes = CLASSES.getValue(method.substringBeforeLast('.').replace('.', '/'))
            assertSame(bytes, HopiRewriter.rewrite(bytes, options(method)), method)
        }
    }

    /** The source name of a nested class, as `observe` takes it. */
    @Test
    fun aNestedClassIsNamedWithDots() {
        assertEquals(setOf("a/b/C", "a/b\$C", "a\$b\$C"), DispatchTarget("a.b.C", "m", "").classNames)
        assertEquals(setOf("C"), DispatchTarget("C", "m", "").classNames)
        val target = options("fixture.Tracker.Nested.dispatch")
        assertTrue(HopiRewriter.isInstrumentable("fixture.Tracker\$Nested", target))
        assertNull(target.dispatch!!.problem(HopiRewriter.rewrite(CLASSES.getValue("fixture/Tracker\$Nested"), target)))
    }

    /** AGP reads classes with expanded frames; ASM refuses a method that mixes them with compressed ones. */
    @Test
    fun itRewritesClassesReadAsAgpReadsThem() {
        for (method in listOf("dispatch", "loop", "empty")) {
            for ((read, write) in listOf(ClassReader.EXPAND_FRAMES to 0, ClassReader.EXPAND_FRAMES to ClassWriter.COMPUTE_MAXS, ClassReader.SKIP_FRAMES to ClassWriter.COMPUTE_FRAMES)) {
                val run = Fixture("fixture.Tracker.$method") { bytes, options ->
                    val reader = ClassReader(bytes)
                    if (!HopiRewriter.isInstrumentable(reader.className, options)) return@Fixture bytes
                    val writer = ClassWriter(reader, write)
                    reader.accept(HopiRewriter.visitor(Opcodes.ASM9, writer, reader.className, options), read)
                    writer.toByteArray()
                }
                run.call(method, "three", null)
                assertEquals("hook three value,currency", run.log.first()[0], "$method $read $write")
            }
        }
    }

    @Test
    fun theNetworkHooksAreIndependent() {
        val bytes = CLASSES.getValue("fixture/Tracker")
        fun hooks(options: HopiRewriter.Options) = node(HopiRewriter.rewrite(bytes, options)).methods
            .flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }.map { it.owner }.filter { it.startsWith("dev/koga/hopi/") }.toSet()
        val dispatch = options("fixture.Tracker.dispatch")
        assertEquals(setOf(HookDescriptors.DISPATCH_HOOK), hooks(dispatch))
        assertEquals(setOf(HookDescriptors.URL_HOOKS), hooks(HopiRewriter.Options()))
        assertEquals(setOf(HookDescriptors.DISPATCH_HOOK, HookDescriptors.URL_HOOKS), hooks(dispatch.copy(urlConnection = true)))
    }

    @Test
    fun theCheckAcceptsOneCaptureAndSaysWhyAnythingElseIsNotObserved() {
        fun problem(method: String, rewrites: Int = 1): String? {
            val options = options(method)
            var bytes = CLASSES.getValue(method.substringBeforeLast('.').replace('.', '/'))
            repeat(rewrites) { bytes = HopiRewriter.rewrite(bytes, options) }
            return options.dispatch!!.problem(bytes)
        }
        for (method in listOf("dispatch", "loop", "empty")) assertNull(problem("fixture.Tracker.$method"))
        assertContains(problem("fixture.Tracker.dispatch", rewrites = 0)!!, "was not instrumented. Remove the exclude pattern")
        assertContains(problem("fixture.Tracker.fixed")!!, "is static")
        assertContains(problem("fixture.Tracker.jni")!!, "is native")
        assertContains(problem("fixture.Base.dispatch")!!, "is abstract")
        assertContains(problem("fixture.Sink.standard")!!, "is an interface")
        assertContains(problem("fixture.Tracker.missing")!!, "declares no missing(String, java.util.Map) returning void. ")
        assertContains(problem("fixture.Tracker.hashMap")!!, "only hashMap(java.lang.String, java.util.HashMap): void")
        assertContains(problem("fixture.Tracker.result")!!, "only result(java.lang.String, java.util.Map): boolean")
        assertContains(problem("fixture.Tracker.mangled")!!, "only mangled\$app_debug(java.lang.String, java.util.Map): void")
        // Inherited: the class that declares it is the one to name.
        assertContains(problem("fixture.Child.loop")!!, "declares no loop")
    }

    /** A second pass is not expected from AGP; if one ever happens, the build must not record events twice. */
    @Test
    fun theCheckRefusesTwoCaptures() {
        val once = HopiRewriter.rewrite(CLASSES.getValue("fixture/Tracker"), options("fixture.Tracker.dispatch"))
        val twice = node(once).apply {
            val dispatch = methods.single { it.name == "dispatch" && it.desc == DESCRIPTOR }
            dispatch.maxStack = 2
            val call = dispatch.instructions.filterIsInstance<MethodInsnNode>().first { it.name == HookDescriptors.DISPATCH_BRIDGE }
            dispatch.instructions.insert(call, call.clone(emptyMap()))
        }
        val bytes = ClassWriter(0).also(twice::accept).toByteArray()
        assertContains(options("fixture.Tracker.dispatch").dispatch!!.problem(bytes)!!, "must call Hopi once")
    }

    /** The method of the source is `dispatch(String, HashMap)`: calls to it never reach the bridge javac adds. */
    @Test
    fun aMethodTheCompilerAddedIsNotObserved() {
        val bytes = CLASSES.getValue("fixture/Specialized")
        val bridge = node(bytes).methods.single { it.name == "dispatch" && it.desc == DESCRIPTOR }
        assertTrue(bridge.access and Opcodes.ACC_BRIDGE != 0)
        val specialized = options("fixture.Specialized.dispatch")
        assertSame(bytes, HopiRewriter.rewrite(bytes, specialized))
        assertContains(
            specialized.dispatch!!.problem(bytes)!!,
            "as a bridge or synthetic method, only dispatch(java.lang.String, java.util.HashMap): void. Calls to the method in the source",
        )
        // A public method inherited from a class that is not: javac adds a bridge that calls it.
        val inherited = CLASSES.getValue("fixture/Visible")
        assertSame(inherited, HopiRewriter.rewrite(inherited, options("fixture.Visible.dispatch")))
        assertContains(options("fixture.Visible.dispatch").dispatch!!.problem(inherited)!!, "as a bridge or synthetic method. ")

        // Synthetic without being a bridge, as Kotlin's @JvmSynthetic leaves it.
        val synthetic = write(node(CLASSES.getValue("fixture/Tracker")).apply { methods.single { it.name == "empty" }.access += Opcodes.ACC_SYNTHETIC })
        assertSame(synthetic, HopiRewriter.rewrite(synthetic, options("fixture.Tracker.empty")))
        assertContains(options("fixture.Tracker.empty").dispatch!!.problem(synthetic)!!, "synthetic method")
    }

    private fun problem(type: Class<*>): String? {
        val options = options("${type.name}.dispatch")
        val bytes = type.getResourceAsStream("${type.simpleName}.class")!!.use { it.readBytes() }
        return options.dispatch!!.problem(HopiRewriter.rewrite(bytes, options))
    }

    @Test
    fun aGeneratedJvmOverloadCannotStandInForTheKotlinMethod() {
        assertContains(problem(GeneratedOverload::class.java)!!, "@JvmOverloads")
        assertNull(problem(DeclaredOverload::class.java))
    }

    /** What kotlinc, not javac, marks; [KotlinInline] and the others are this module's own test classes. */
    @Test
    fun aKotlinInlineFunctionIsRefusedAndACallToOneIsNot() {
        for (type in listOf(KotlinInline::class.java, KotlinInlineEmpty::class.java, KotlinInlinePrivate::class.java, KotlinInlineThrows::class.java, KotlinInlineCallsInline::class.java)) {
            assertContains(problem(type) ?: "${type.simpleName} accepted", "is a Kotlin inline function")
        }
        for (type in listOf(KotlinPlain::class.java, KotlinCallsInline::class.java, KotlinCallsInlineInALoop::class.java, KotlinCallsInlineMember::class.java)) {
            assertNull(problem(type), type.simpleName)
        }
    }

    /** Each wrong instruction, on the way from the entry to the hook, would lose the events or break the class. */
    @Test
    fun theCheckRefusesACallThatIsNotTheOneTheRewriteWrites() {
        val target = options("fixture.Tracker.dispatch")
        val rewritten = HopiRewriter.rewrite(CLASSES.getValue("fixture/Tracker"), target)
        fun problem(change: (entry: MethodNode, bridge: MethodNode) -> Unit): String? {
            val node = node(rewritten)
            change(node.methods.single { it.name == "dispatch" && it.desc == DESCRIPTOR }, node.methods.last())
            return target.dispatch!!.problem(write(node))
        }
        fun MethodNode.call() = instructions.filterIsInstance<MethodInsnNode>().first()
        fun MethodNode.load(index: Int) = instructions.filterIsInstance<VarInsnNode>()[index]
        assertNull(problem { _, _ -> })

        val entry = "the call to the bridge is not the expected one"
        val capture = "the bridge's call to capture is not the expected one"
        val changes: List<Pair<String, (MethodNode, MethodNode) -> Unit>> = listOf(
            entry to { method, _ -> method.call().owner = "fixture/Other" },
            entry to { method, _ -> method.call().desc = "(Ljava/lang/String;Ljava/lang/Object;)V" },
            entry to { method, _ -> method.call().opcode = Opcodes.INVOKEVIRTUAL },
            entry to { method, _ -> method.call().itf = true },
            entry to { method, _ -> method.load(1).`var` = 1 },
            // After a return the method may take instead.
            entry to { method, _ ->
                val start = LabelNode()
                method.instructions.insert(InsnList().apply { add(VarInsnNode(Opcodes.ALOAD, 1)); add(JumpInsnNode(Opcodes.IFNONNULL, start)); add(InsnNode(Opcodes.RETURN)); add(start) })
            },
            capture to { _, bridge -> bridge.call().desc = "(Ljava/lang/String;Ljava/util/Map;Ljava/lang/Object;)V" },
            capture to { _, bridge -> bridge.call().opcode = Opcodes.INVOKESPECIAL },
            "1 calls to a bridge with 0 captures" to { _, bridge -> bridge.call().owner = "fixture/HopiDispatch" },
            "1 calls to a bridge with 0 captures" to { _, bridge -> bridge.call().name = "record" },
            capture to { _, bridge -> bridge.load(0).`var` = 1 },
            capture to { _, bridge -> bridge.instructions.filterIsInstance<LdcInsnNode>().single().cst = "value" },
            capture to { _, bridge -> bridge.instructions.filterIsInstance<FieldInsnNode>().single().desc = "Ljava/lang/Object;" },
            capture to { _, bridge -> bridge.instructions.filterIsInstance<FieldInsnNode>().single().name = "Companion" },
            "the bridge is not static" to { _, bridge -> bridge.access -= Opcodes.ACC_STATIC },
            "the bridge does not catch" to { _, bridge -> bridge.tryCatchBlocks.clear() },
            "the bridge does not catch" to { _, bridge -> bridge.tryCatchBlocks.single().type = "java/lang/Exception" },
            "the bridge does not catch" to { _, bridge -> bridge.instructions.remove(bridge.instructions.first { it.opcode == Opcodes.POP }) },
        )
        changes.forEachIndexed { index, (expected, change) -> assertContains(problem(change) ?: "change $index accepted", expected, message = "change $index") }

        val unbridged = write(node(rewritten).apply { methods.removeLast() })
        assertContains(target.dispatch!!.problem(unbridged)!!, "its class has no hopi\$analytics\$dispatch")
        assertContains(target.dispatch!!.copy(fields = "value").problem(rewritten)!!, capture)
    }

    /** As JaCoCo does: a local and an array store at the entry and before each return. */
    @Test
    fun theCheckAcceptsWhatOtherInstrumentationAddsAroundTheCall() {
        val target = options("fixture.Tracker.loop")
        val node = node(HopiRewriter.rewrite(CLASSES.getValue("fixture/Tracker"), target))
        for (method in listOf(node.methods.single { it.name == "loop" }, node.methods.last())) {
            val local = method.maxLocals++
            method.instructions.insert(InsnList().apply { add(InsnNode(Opcodes.ACONST_NULL)); add(VarInsnNode(Opcodes.ASTORE, local)) })
            for (exit in method.instructions.filter { it.opcode == Opcodes.RETURN }) {
                method.instructions.insertBefore(exit, InsnList().apply { add(VarInsnNode(Opcodes.ALOAD, local)); add(InsnNode(Opcodes.POP)) })
            }
        }
        assertNull(target.dispatch!!.problem(write(node)))
    }

    @Test
    fun theHookMustBeOneTheBridgeCanCall() {
        val hook = CLASSES.getValue(HookDescriptors.DISPATCH_HOOK)
        assertNull(DispatchHook.problem(hook))
        val changes: List<(ClassNode) -> Unit> = listOf(
            { it.access -= Opcodes.ACC_PUBLIC },
            { it.fields.clear() },
            { it.fields.single().desc = "Ljava/lang/Object;" },
            { it.fields.single().access -= Opcodes.ACC_STATIC },
            { node -> node.methods.removeIf { it.name == "capture" } },
            { node -> node.methods.single { it.name == "capture" }.desc = "(Ljava/lang/String;Ljava/util/Map;)V" },
            { node -> node.methods.single { it.name == "capture" }.access += Opcodes.ACC_STATIC },
            { node -> node.methods.single { it.name == "capture" }.access -= Opcodes.ACC_PUBLIC },
        )
        changes.forEachIndexed { index, change ->
            assertContains(DispatchHook.problem(write(node(hook).also(change))) ?: "change $index accepted", "has no public capture(String, java.util.Map, String)")
        }
    }

    /** No maximums or frames computed: these classes are read, not run. */
    private fun write(node: ClassNode): ByteArray = ClassWriter(0).also(node::accept).toByteArray()

    private fun options(method: String) = HopiRewriter.Options(
        okhttp = false,
        urlConnection = false,
        dispatch = DispatchTarget(method.substringBeforeLast('.'), method.substringAfterLast('.'), "value,currency"),
    )

    private fun node(bytes: ByteArray): ClassNode = ClassNode().also { ClassReader(bytes).accept(it, 0) }

    private fun opcodes(method: MethodNode): List<Int> = method.instructions.map { it.opcode }.filter { it >= 0 }

    /** The fixture's classes, rewritten for [method] and loaded, so verified by the JVM. */
    private inner class Fixture(
        method: String,
        without: String? = null,
        rewrite: (ByteArray, HopiRewriter.Options) -> ByteArray = { bytes, options -> HopiRewriter.rewrite(bytes, options) },
    ) {
        private val loader = object : ClassLoader(DispatchRewriterTest::class.java.classLoader) {
            override fun findClass(name: String): Class<*> {
                val bytes = CLASSES[name.replace('.', '/')]?.takeIf { name != without } ?: throw ClassNotFoundException(name)
                val rewritten = rewrite(bytes, options(method))
                return defineClass(name, rewritten, 0, rewritten.size)
            }
        }
        val tracker: Any = loader.loadClass("fixture.Tracker").getConstructor().newInstance()

        /** What ran, in order: `[hook or body, params]`. */
        @Suppress("UNCHECKED_CAST")
        val log: MutableList<List<Any?>> = loader.loadClass("fixture.Log").getField("ENTRIES").get(null) as MutableList<List<Any?>>

        fun call(method: String, name: String?, params: Map<String, Any?>?) {
            tracker.javaClass.getMethod(method, String::class.java, Map::class.java).invoke(tracker, name, params)
        }
    }

    private companion object {
        const val DESCRIPTOR = HookDescriptors.DISPATCH_DESCRIPTOR

        val CLASSES: Map<String, ByteArray> by lazy {
            compile(
                mapOf(
                    "fixture/Log.java" to """
                        package fixture;
                        public final class Log {
                            public static final java.util.List<java.util.List<Object>> ENTRIES = new java.util.ArrayList<>();
                            public static void add(String what, Object params) { ENTRIES.add(java.util.Arrays.asList(what, params)); }
                        }
                    """,
                    "dev/koga/hopi/analytics/HopiDispatch.java" to """
                        package dev.koga.hopi.analytics;
                        public final class HopiDispatch {
                            public static final HopiDispatch INSTANCE = new HopiDispatch();
                            public void capture(String name, java.util.Map<?, ?> params, String fields) {
                                fixture.Log.add("hook " + name + " " + fields, params);
                                if ("hook fails".equals(name)) throw new StackOverflowError();
                            }
                        }
                    """,
                    "fixture/Sink.java" to
                        "package fixture; import java.util.Map; public interface Sink { void dispatch(String n, Map<String, Object> p); default void standard(String n, Map<String, Object> p) {} }",
                    "fixture/Base.java" to
                        "package fixture; import java.util.Map; public abstract class Base { public abstract void dispatch(String n, Map<String, Object> p); }",
                    "fixture/Specialized.java" to """
                        package fixture;
                        import java.util.HashMap;
                        import java.util.Map;
                        public class Specialized implements Generic<HashMap<String, Object>> {
                            @Override public void dispatch(String name, HashMap<String, Object> params) {}
                        }
                        interface Generic<M extends Map<String, Object>> { void dispatch(String name, M params); }
                    """,
                    "fixture/Visible.java" to
                        "package fixture; import java.util.Map; public class Visible extends Hidden {} class Hidden { public void dispatch(String n, Map<String, Object> p) {} }",
                    "fixture/Child.java" to "package fixture; public class Child extends Tracker {}",
                    "fixture/Tracker.java" to """
                        package fixture;
                        import java.util.HashMap;
                        import java.util.Map;
                        public class Tracker extends Base implements Sink {
                            private int left = 3;

                            @Override public synchronized void dispatch(String name, Map<String, Object> params) {
                                try {
                                    if ("body fails".equals(name)) throw new IllegalStateException("from the app");
                                } finally {
                                    Log.add("body " + name, params);
                                }
                                // Reassigned after the hook read them.
                                name = null;
                                params = null;
                            }
                            public void dispatch(String name) { Log.add("body " + name, null); }
                            public void loop(String name, Map<String, Object> params) { do { Log.add("body", null); } while (--left > 0); }
                            public void empty(String name, Map<String, Object> params) {}
                            public void hashMap(String name, HashMap<String, Object> params) {}
                            public void mangled${'$'}app_debug(String name, Map<String, Object> params) {}
                            public boolean result(String name, Map<String, Object> params) { return true; }
                            public static void fixed(String name, Map<String, Object> params) {}
                            public native void jni(String name, Map<String, Object> params);
                            java.io.InputStream open(java.net.URL url) throws java.io.IOException { return url.openStream(); }

                            public static class Nested { void dispatch(String name, Map<String, Object> params) { Log.add("nested " + name, params); } }
                        }
                    """,
                ),
            )
        }

        /** Compiles Java sources with the JDK's compiler; returns class files by internal name. */
        private fun compile(sources: Map<String, String>): Map<String, ByteArray> {
            val root = Files.createTempDirectory("hopi-dispatch-fixtures").toFile()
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

private var calls = 0

@Suppress("UNUSED_PARAMETER")
internal class GeneratedOverload {
    @JvmOverloads
    fun dispatch(name: String, params: Map<String, Any?>, source: String = "shop") {}
}

@Suppress("UNUSED_PARAMETER")
internal class DeclaredOverload {
    @JvmOverloads
    fun dispatch(name: String, params: Map<String, Any?> = emptyMap()) {}
}

@Suppress("NOTHING_TO_INLINE")
private inline fun dispatch() {
    calls++
}

@Suppress("NOTHING_TO_INLINE")
internal class KotlinInline {
    inline fun dispatch(name: String, params: Map<String, Any?>) = println("$name $params")
}

@Suppress("NOTHING_TO_INLINE", "UNUSED_PARAMETER")
internal class KotlinInlineEmpty {
    inline fun dispatch(name: String, params: Map<String, Any?>) {}
}

@Suppress("NOTHING_TO_INLINE")
internal class KotlinInlinePrivate {
    fun screen() = dispatch("screen", emptyMap())

    private inline fun dispatch(name: String, params: Map<String, Any?>) {
        if (params.isEmpty()) return
        for (param in params) println("$name $param")
    }
}

@Suppress("NOTHING_TO_INLINE")
internal class KotlinInlineThrows {
    inline fun dispatch(name: String, params: Map<String, Any?>) {
        throw IllegalStateException("$name $params")
    }
}

@Suppress("NOTHING_TO_INLINE", "UNUSED_PARAMETER")
internal class KotlinInlineCallsInline {
    private inline fun dispatch(name: String, params: Map<String, Any?>) = dispatch()

    fun screen() = dispatch("screen", emptyMap())
}

internal class KotlinPlain {
    fun dispatch(name: String, params: Map<String, Any?>) = println("$name $params")
}

@Suppress("UNUSED_PARAMETER")
internal class KotlinCallsInline {
    fun dispatch(name: String, params: Map<String, Any?>) = dispatch()
}

@Suppress("UNUSED_PARAMETER")
internal class KotlinCallsInlineInALoop {
    fun dispatch(name: String, params: Map<String, Any?>) {
        while (true) dispatch()
    }
}

internal class KotlinCallsInlineMember {
    fun dispatch(name: String, params: Map<String, Any?>) = KotlinInlineThrows().dispatch(name, params)
}
