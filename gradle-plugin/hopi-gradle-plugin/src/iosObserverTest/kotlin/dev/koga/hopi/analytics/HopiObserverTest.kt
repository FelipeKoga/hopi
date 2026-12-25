package dev.koga.hopi.analytics

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** Stand-in on the fixture's classpath, resolved by the IR plugin as an external symbol. */
object HopiDispatch {
    lateinit var onCapture: (String?, Map<*, *>?, String) -> Unit

    fun capture(name: String?, params: Map<*, *>?, fields: String) = onCapture(name, params, fields)
}

/** Exercise the packaged compiler plugin and its service registrations without an iOS toolchain. */
class HopiObserverTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun capturesTheOriginalArgumentsBeforeTheBodyAndLeavesTheOverloadAlone() {
        for (value in listOf("String", "Any", "Any?", "*")) {
            val fields = if (value == "String") listOf("value", "currency") else emptyList()
            val output = compile(
                """
                class Checkout {
                    fun dispatch(name: String, params: Map<String, $value>): Unit = error(name)
                    fun dispatch(name: String, step: Int) {}
                }
                """,
                fields = fields,
            )
            URLClassLoader(arrayOf(output.toURI().toURL()), javaClass.classLoader).use { loader ->
                val type = loader.loadClass("demo.Checkout")
                val app = type.getConstructor().newInstance()
                val payload = mapOf("value" to "42")
                var calls = 0
                HopiDispatch.onCapture = { name, params, keys ->
                    assertEquals("purchase", name)
                    assertSame(payload, params)
                    assertEquals(fields.joinToString(","), keys)
                    calls++
                }
                type.getMethod("dispatch", String::class.java, Int::class.java).invoke(app, "other", 1)
                assertEquals(0, calls)
                val dispatch = type.getMethod("dispatch", String::class.java, Map::class.java)
                val failure = assertFailsWith<InvocationTargetException> { dispatch.invoke(app, "purchase", payload) }
                assertEquals("purchase", failure.cause?.message)
                assertEquals(1, calls)
            }
        }
    }

    @Test
    fun rejectsTargetsOutsideTheModuleAndIncompatibleMethods() {
        val method = "fun dispatch(name: String, params: Map<String, Any?>)"
        val dependency = compile("class Checkout { $method {} }", observe = false)
        compile("class Consumer(val checkout: Checkout)", dependency = dependency, error = "not found")
        compile("class Checkout { $method {} }", withApi = false, error = "missing HopiDispatch")
        for (source in listOf(
            "abstract class Checkout { abstract $method }",
            "class Checkout { suspend $method {} }",
            "class Checkout { inline $method {} }",
            "class Checkout<T> { $method {} }",
            "class Checkout { fun <T> dispatch(name: String, params: Map<String, T>) {} }",
            "class Checkout { $method = true }",
            "class Checkout { fun dispatch(name: String, params: Map<String, Any?>?) {} }",
            "class Checkout { fun dispatch(name: String, params: Map<Int, String>) {} }",
            "open class Parent { $method {} }; class Checkout : Parent()",
        )) {
            compile(source, error = "expected a concrete")
        }
        compile(
            """
            class Checkout {
                @Deprecated("legacy", level = DeprecationLevel.HIDDEN)
                @JvmName("legacyDispatch")
                $method {}
                $method {}
            }
            """,
            error = "ambiguous target",
        )
    }

    private fun compile(
        source: String,
        fields: List<String> = emptyList(),
        observe: Boolean = true,
        withApi: Boolean = true,
        dependency: File? = null,
        error: String? = null,
    ): File {
        val root = folder.newFolder()
        val input = root.resolve("App.kt").apply { writeText("package demo\n" + source.trimIndent()) }
        val output = root.resolve("app.jar")
        fun location(type: Class<*>) = File(type.protectionDomain.codeSource.location.toURI())
        val cp = listOfNotNull(location(Unit::class.java), if (withApi) location(HopiDispatch::class.java) else null, dependency)
        val args = mutableListOf("-no-stdlib", "-no-reflect", "-classpath", cp.joinToString(File.pathSeparator), "-Xverify-ir=error")
        if (observe) {
            args += "-Xplugin=${System.getProperty("hopi.observerJar")}"
            args += listOf("-P", "plugin:dev.koga.hopi.analytics:target=demo.Checkout.dispatch")
            for (field in fields) args += listOf("-P", "plugin:dev.koga.hopi.analytics:field=$field")
        }
        val log = ByteArrayOutputStream()
        val exit = K2JVMCompiler().exec(PrintStream(log), *args.toTypedArray(), input.path, "-d", output.path)
        assertEquals(if (error == null) ExitCode.OK else ExitCode.COMPILATION_ERROR, exit, "$source\n$log")
        if (error != null) {
            assertTrue(log.toString().contains(error), "$source\n$log")
            assertFalse(output.exists(), "Failed compilation wrote $output")
        }
        return output
    }
}
