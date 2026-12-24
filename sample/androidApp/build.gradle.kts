import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifactsLoader
import dev.koga.hopi.instrument.DexReader
import dev.koga.hopi.instrument.DexReader.MethodRef
import dev.koga.hopi.instrument.HookDescriptors
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    // The one line an Android app needs for automatic capture (docs/design/android-capture.md).
    id("io.github.felipekoga.hopi")
}

android {
    namespace = "dev.koga.hopi.sample"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "dev.koga.hopi.sample"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"
        // `-Psample.largeHeap=true` gives the app ART's large heap (512 MB instead of 192 MB on the
        // API 35 emulator), so the giant-body measurements can see past the app's own limit.
        manifestPlaceholders["largeHeap"] = providers.gradleProperty("sample.largeHeap").orNull ?: "false"
    }

    buildTypes {
        debug {
            // `-Psample.applicationIdSuffix=.probe` builds a second install with its own uid, the
            // "another app" whose connection the bridge's peer uid check must refuse.
            providers.gradleProperty("sample.applicationIdSuffix").orNull?.let { applicationIdSuffix = it }
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// Benchmark control: same Debug workloads and API calls, without the capture runtime or instrumentation.
val hopiCapture: Boolean = providers.gradleProperty("sample.hopiCapture").map { it.toBoolean() }.orElse(true).get()

hopi {
    enabled.set(hopiCapture)
    // The CLI and the macOS viewer reach the app through its bridge.
    agentBridge.set(true)
    // The analytics debugger (docs/design/analytics-debugger.md), off by default in the plugin.
    analytics { enabled.set(true) }
    // The log viewer (docs/design/logs-viewer.md), off by default in the plugin.
    logs { enabled.set(true) }
    // Capture's caps, read at build time and preset for the store at start: the giant-body
    // measurements and DeviceViewerUiTest's 5 MB body install the debug build with
    // `-Psample.maxBodyBytes=8388608` (a body cap is clamped to half the store's,
    // `-Psample.maxTotalBytes`). The defaults are the plugin's, 256 KiB and 16 MiB.
    maxBodyBytes.set(providers.gradleProperty("sample.maxBodyBytes").map { it.toLong() }.orElse(256L * 1024))
    maxTotalBytes.set(providers.gradleProperty("sample.maxTotalBytes").map { it.toLong() }.orElse(16L * 1024 * 1024))
}

dependencies {
    // Only the app's debug sources install the Ktor plugin and exercise the code APIs.
    debugImplementation(project(":hopi-api"))
    debugImplementation(project(":hopi-ktor"))
    debugImplementation(libs.ktor.client.core)
    debugImplementation(libs.kotlinx.serialization.json)
    if (hopiCapture) {
        debugImplementation(project(":hopi-network"))
        debugImplementation(project(":hopi-perf"))
        debugImplementation(project(":hopi-a11y"))
        debugImplementation(project(":hopi-analytics"))
        debugImplementation(project(":hopi-logs"))
    }
    implementation(project(":sample:shared"))
    // The third-party stand-in: its own OkHttp and HttpURLConnection, no Hopi.
    implementation(project(":sample:fakesdk"))
    implementation(libs.androidx.activity.compose)
    // The shared module's Compose (compose-multiplatform-sample); foundation and ui for the
    // accessibility test screen (A11yFaults.kt).
    implementation(libs.compose.sample.runtime)
    implementation(libs.compose.sample.foundation)
    implementation(libs.compose.sample.ui)
}

/**
 * Checks the release graph, DEX definitions and references (including the API and Ktor),
 * hook calls and merged manifest. Only the app's own dev.koga.hopi.sample namespace is allowed.
 *
 * - the negative control: OkHttp's `RealCall` still calls `OkHttpClient.interceptors()` and the fake
 *   SDK still calls `URL.openConnection()`, so the check is known to look at the right code;
 * - the merged manifest declares no provider, activity, service or receiver of `dev.koga.hopi.`
 *   other than the app's own (`dev.koga.hopi.sample.`);
 * - no Hopi class calls the APIs the performance monitors are built on (`Window.addOnFrameMetricsAvailableListener`,
 *   `Looper.setMessageLogging`).
 *
 * The plugin rejects dependencies before packaging. Inspect the finished APK and AAB independently.
 */
abstract class VerifyReleaseHasNoRuntime : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apkDirectory: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bundle: RegularFileProperty

    @get:Internal
    abstract val builtArtifactsLoader: Property<BuiltArtifactsLoader>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** The Hopi components on the release runtime classpath ([HopiGraph.componentsIn]). */
    @get:Input
    abstract val hopiComponents: SetProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val builtArtifacts = builtArtifactsLoader.get().load(apkDirectory.get())
            ?: throw GradleException("No release APK in ${apkDirectory.get().asFile}")
        val apk = File(builtArtifacts.elements.single().outputFile)
        val problems = mutableListOf<String>()

        val components = hopiComponents.get()
        if (components.isNotEmpty()) problems += "Hopi components on the release runtime classpath: ${components.sorted()}"

        val manifest = hopiManifestComponents(mergedManifest.get().asFile)
        if (manifest.isNotEmpty()) problems += "the merged manifest declares Hopi components: $manifest"

        val summary = buildString {
            appendLine("Hopi components on the release classpath: ${components.sorted()}")
            appendLine("Hopi manifest components: ${manifest.size}")
            appendLine(inspect(apk, "classes.dex", problems))
            appendLine(inspect(bundle.get().asFile, "base/dex/classes.dex", problems))
        }
        if (problems.isNotEmpty()) {
            throw GradleException("Release isolation failed:\n- " + problems.joinToString("\n- ") + "\n" + summary)
        }
        report.get().asFile.writeText(summary)
        logger.lifecycle(summary.trimEnd())
    }

    private fun inspect(archive: File, mainDex: String, problems: MutableList<String>): String = ZipFile(archive).use { zip ->
        val entries = zip.entries().asSequence().toList()
        require(zip.getEntry(mainDex) != null) { "${archive.name} is missing $mainDex" }
        val dexFiles = entries.filter { it.name.endsWith(".dex") }
        val dex = DexReader.of(*dexFiles.map { zip.getInputStream(it).use { input -> input.readBytes() } }.toTypedArray())
        fun fail(message: String) { problems += "${archive.name}: $message" }
        fun isLibrary(type: String): Boolean = type.startsWith("dev/koga/hopi/") && !type.startsWith("dev/koga/hopi/sample/")
        val classes = dex.definedClasses.filter(::isLibrary)
        if (classes.isNotEmpty()) fail("Hopi classes: ${classes.take(20)}")
        val forbidden = dex.referencedTypes.filter(::isLibrary)
        if (forbidden.isNotEmpty()) fail("${forbidden.size} referenced Hopi types, e.g. ${forbidden.take(5)}")
        val hookCalls = dex.invokesByClass.filterValues { calls -> calls.any { it.owner == HookDescriptors.OKHTTP_HOOKS || it.owner == HookDescriptors.URL_HOOKS } }.keys
        if (hookCalls.isNotEmpty()) fail("classes that call a Hopi hook: ${hookCalls.take(10)}")
        val realCallCalls = dex.callersOf(INTERCEPTORS)
        if (HookDescriptors.REAL_CALL_CLASSES.none { it in realCallCalls }) fail("RealCall does not call OkHttpClient.interceptors() (the negative control found nothing)")
        val sdkCalls = dex.callersOf(OPEN_CONNECTION).filter { it.startsWith("dev/koga/fakesdk/") }
        if (sdkCalls.isEmpty()) fail("the fake SDK does not call URL.openConnection() (the negative control found nothing)")
        val perfCalls = dex.invokesByClass.filter { (owner, calls) -> owner.startsWith("dev/koga/hopi/") && calls.any { it in PerfApis.ALL } }.keys
        if (perfCalls.isNotEmpty()) fail("Hopi classes that call the perf monitors' APIs: ${perfCalls.take(10)}")

        val native = entries.filter { it.name.endsWith(".so") }
        for (entry in native) {
            val contents = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.ISO_8859_1) }
            if (entry.name.contains("hopi", ignoreCase = true) || NATIVE_MARKER.containsMatchIn(contents)) {
                fail("Hopi native library or symbols in ${entry.name}")
            }
        }
        "${archive.name}: ${dexFiles.size} DEX files, ${native.size} native libraries, ${classes.size} Hopi classes, " +
            "${forbidden.size} referenced Hopi types, ${hookCalls.size} classes calling a hook, ${sdkCalls.size} direct SDK URL callers"
    }

    /** The `android:name` of every provider, activity, service and receiver of `dev.koga.hopi.` but the app's own. */
    private fun hopiManifestComponents(manifest: File): List<String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        return MANIFEST_COMPONENTS.flatMap { tag ->
            val elements = document.getElementsByTagName(tag)
            (0 until elements.length).map { (elements.item(it) as org.w3c.dom.Element).getAttribute("android:name") }
        }.filter { it.startsWith("dev.koga.hopi.") && !it.startsWith("dev.koga.hopi.sample.") }
    }

    private companion object {
        val NATIVE_MARKER = Regex("""dev[./_]koga[./_]hopi[./_](?!sample[./_])|_?hopi_(us|hits|perf)_""")
        val MANIFEST_COMPONENTS = listOf("provider", "activity", "service", "receiver")
        val INTERCEPTORS = MethodRef(HookDescriptors.OKHTTP_CLIENT, HookDescriptors.INTERCEPTORS, HookDescriptors.INTERCEPTORS_DESCRIPTOR)
        val OPEN_CONNECTION = MethodRef(HookDescriptors.URL, "openConnection", "()Ljava/net/URLConnection;")
    }
}

/** What the performance monitors call: absent from every Hopi class of a release APK, present in debug. */
object PerfApis {
    val ALL = setOf(
        MethodRef("android/view/Window", "addOnFrameMetricsAvailableListener", "(Landroid/view/Window\$OnFrameMetricsAvailableListener;Landroid/os/Handler;)V"),
        MethodRef("android/os/Looper", "setMessageLogging", "(Landroid/util/Printer;)V"),
    )
}

/**
 * The positive control on the debug APK: the instrumentation is there. OkHttp's `RealCall` calls
 * Hopi's interceptors hook and no longer `OkHttpClient.interceptors()`; no class outside Hopi's own
 * runtime still opens a `URL` connection directly; the fake SDK's classes and Kotlin's
 * `kotlin.io.TextStreamsKt` (the sample's `URL.readText()`, inlined into a call of its
 * `readBytes()`) call the URL hooks; the merged manifest
 * declares the provider; the rule engine is packaged (the release check's absent core, seen from
 * the other side); the Ktor plugin's recorder is packaged (`KtorHooks`, the forwarder the network
 * tool registers); and the debug runtime classpath holds the runtimes.
 */
abstract class VerifyDebugCapture : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apkDirectory: DirectoryProperty

    @get:Internal
    abstract val builtArtifactsLoader: Property<BuiltArtifactsLoader>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** The Hopi components on the debug runtime classpath ([HopiGraph.componentsIn]). */
    @get:Input
    abstract val hopiComponents: SetProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val apk = File(builtArtifactsLoader.get().load(apkDirectory.get())?.elements?.single()?.outputFile ?: throw GradleException("No debug APK"))
        val dex = DexReader.ofApk(apk)
        val problems = mutableListOf<String>()
        val projects = hopiComponents.get()
        val required = setOf(":hopi-a11y", ":hopi-analytics", ":hopi-api", ":hopi-core", ":hopi-ktor", ":hopi-logs", ":hopi-network", ":hopi-perf")
        if (!projects.containsAll(required)) problems += "the debug runtime classpath holds ${projects.sorted()}, expected $required"

        val hookCallers = dex.callersOf(OKHTTP_HOOK)
        val realCalls = HookDescriptors.REAL_CALL_CLASSES.filter { it in dex.definedClasses }
        if (realCalls.isEmpty()) problems += "no RealCall in the APK"
        realCalls.filter { it !in hookCallers }.forEach { problems += "$it does not call ${OKHTTP_HOOK}" }
        val stillDirect = dex.callersOf(INTERCEPTORS).filter { it in HookDescriptors.REAL_CALL_CLASSES }
        if (stillDirect.isNotEmpty()) problems += "$stillDirect still call OkHttpClient.interceptors()"

        val urlMethods = HookDescriptors.URL_HOOK_METHODS.map { MethodRef(HookDescriptors.URL, it.name, it.descriptor) }.toSet()
        val direct = dex.invokesByClass.filter { (owner, calls) -> !owner.startsWith(HookDescriptors.RUNTIME_PACKAGE) && calls.any { it in urlMethods } }.keys
        if (direct.isNotEmpty()) problems += "classes that still open URL connections directly: ${direct.take(10)}"
        val urlHookCallers = dex.invokesByClass.filterValues { calls -> calls.any { it.owner == HookDescriptors.URL_HOOKS } }.keys
        for (prefix in listOf("dev/koga/fakesdk/", "kotlin/io/TextStreamsKt")) {
            if (urlHookCallers.none { it.startsWith(prefix) }) problems += "no class $prefix* calls a URL hook"
        }
        val manifest = mergedManifest.get().asFile.readText()
        if (PROVIDER !in manifest) problems += "the merged manifest does not declare $PROVIDER"
        val ruleEngine = RULE_ENGINE in dex.definedClasses
        if (!ruleEngine) problems += "the debug APK holds no $RULE_ENGINE"
        val ktorRecorder = KTOR_HOOKS in dex.definedClasses
        if (!ktorRecorder) problems += "the debug APK holds no $KTOR_HOOKS"
        val a11yEntry = A11Y_ENTRY in dex.definedClasses
        if (!a11yEntry) problems += "the debug APK holds no $A11Y_ENTRY"
        val analyticsEntry = ANALYTICS_ENTRY in dex.definedClasses
        if (!analyticsEntry) problems += "the debug APK holds no $ANALYTICS_ENTRY"
        val logsEntry = LOGS_ENTRY in dex.definedClasses
        if (!logsEntry) problems += "the debug APK holds no $LOGS_ENTRY"
        // The perf monitors: the tool the generated configuration lists, and the calls they are built on.
        val perfEntry = PERF_ENTRY in dex.definedClasses
        if (!perfEntry) problems += "the debug APK holds no $PERF_ENTRY"
        val perfCalls = PerfApis.ALL.filter { api -> dex.invokesByClass.any { (owner, calls) -> owner.startsWith("dev/koga/hopi/perf/") && api in calls } }
        if (perfCalls.size != PerfApis.ALL.size) problems += "hopi-perf calls ${perfCalls.map { it.name }}, expected ${PerfApis.ALL.map { it.name }}"

        val summary = buildString {
            appendLine("apk: ${apk.name}")
            appendLine("hopi projects on the debug classpath: ${projects.sorted().joinToString()}")
            appendLine("RealCall calling the interceptors hook: ${realCalls.filter { it in hookCallers }}")
            appendLine("classes calling a URL hook: ${urlHookCallers.size}, e.g. ${urlHookCallers.filter { !it.startsWith("dev/koga/hopi/android/") }.take(8)}")
            appendLine("classes still opening URL connections directly: ${direct.size}; provider declared: ${PROVIDER in manifest}; rule engine packaged: $ruleEngine")
            appendLine("perf entry packaged: $perfEntry; perf monitor calls: ${perfCalls.map { it.name }}")
            appendLine("ktor recorder packaged: $ktorRecorder")
            appendLine("accessibility entry packaged: $a11yEntry")
            appendLine("analytics entry packaged: $analyticsEntry")
            appendLine("logs entry packaged: $logsEntry")
        }
        if (problems.isNotEmpty()) throw GradleException("The debug APK is not instrumented as expected:\n- " + problems.joinToString("\n- ") + "\n" + summary)
        report.get().asFile.writeText(summary)
        logger.lifecycle(summary.trimEnd())
    }

    private companion object {
        val OKHTTP_HOOK = MethodRef(HookDescriptors.OKHTTP_HOOKS, HookDescriptors.INTERCEPTORS, HookDescriptors.OKHTTP_HOOK_DESCRIPTOR)
        val INTERCEPTORS = MethodRef(HookDescriptors.OKHTTP_CLIENT, HookDescriptors.INTERCEPTORS, HookDescriptors.INTERCEPTORS_DESCRIPTOR)
        const val PROVIDER = "dev.koga.hopi.android.internal.HopiInitProvider"
        const val RULE_ENGINE = "dev/koga/hopi/core/rules/RuleEngine"
        const val PERF_ENTRY = "dev/koga/hopi/perf/internal/PerfEntry"
        const val A11Y_ENTRY = "dev/koga/hopi/a11y/internal/A11yEntry"
        const val ANALYTICS_ENTRY = "dev/koga/hopi/analytics/internal/AnalyticsEntry"
        const val LOGS_ENTRY = "dev/koga/hopi/logs/internal/LogsEntry"
        const val KTOR_HOOKS = "dev/koga/hopi/network/internal/ktor/KtorHooks"
    }
}

// An object, not a script function: the configuration cache stores the provider mapping that
// uses it, and a script function would capture the script.
object HopiGraph {
    /**
     * The Hopi components in a resolved dependency graph: this repository's projects by path
     * (`:hopi-api`), published ones as `io.github.felipekoga.hopi:<module>`.
     */
    fun componentsIn(root: ResolvedComponentResult): Set<String> {
        val found = sortedSetOf<String>()
        val visited = mutableSetOf(root.id)
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val component = queue.removeFirst()
            name(component.id)?.let(found::add)
            component.dependencies.filterIsInstance<ResolvedDependencyResult>().map { it.selected }.filter { visited.add(it.id) }.forEach(queue::add)
        }
        return found
    }

    private fun name(id: ComponentIdentifier): String? = when (id) {
        is ProjectComponentIdentifier -> id.projectPath.takeIf { it.startsWith(":hopi-") }
        is ModuleComponentIdentifier -> "${id.group}:${id.module}".takeIf { id.group == "io.github.felipekoga.hopi" }
        else -> null
    }
}

val verifyReleaseHasNoRuntime = tasks.register<VerifyReleaseHasNoRuntime>("verifyReleaseHasNoRuntime") {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Checks that the release APK and app bundle have no Hopi dependencies, code or instrumentation."
    report.set(layout.buildDirectory.file("reports/hopi/release-has-no-runtime.txt"))
}

val verifyDebugCapture = tasks.register<VerifyDebugCapture>("verifyDebugCapture") {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Checks that the debug APK is instrumented: RealCall and every URL call site go to Hopi's hooks."
    report.set(layout.buildDirectory.file("reports/hopi/debug-capture.txt"))
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        verifyReleaseHasNoRuntime.configure {
            apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
            bundle.set(variant.artifacts.get(SingleArtifact.BUNDLE))
            builtArtifactsLoader.set(variant.artifacts.getBuiltArtifactsLoader())
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            val classpath = variant.runtimeConfiguration
            hopiComponents.set(classpath.incoming.resolutionResult.rootComponent.map(HopiGraph::componentsIn))
        }
    }
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.sources.kotlin?.addStaticSourceDirectory("../shared/src/inspected/kotlin")
        verifyDebugCapture.configure {
            apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
            builtArtifactsLoader.set(variant.artifacts.getBuiltArtifactsLoader())
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            hopiComponents.set(variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map(HopiGraph::componentsIn))
        }
    }
}

tasks.named("check") {
    dependsOn(verifyReleaseHasNoRuntime)
    // The positive control needs instrumentation, which -Psample.hopiCapture=false turns off.
    if (providers.gradleProperty("sample.hopiCapture").orNull != "false") dependsOn(verifyDebugCapture)
}
