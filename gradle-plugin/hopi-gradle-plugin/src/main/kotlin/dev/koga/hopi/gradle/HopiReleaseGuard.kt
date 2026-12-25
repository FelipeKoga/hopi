package dev.koga.hopi.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * The build-time release guard (docs/ARCHITECTURE.md, "Release guards"): `hopiReleaseGuard<Variant>`,
 * registered for every variant that is not debuggable, whatever `hopi { enabled }` says, and run
 * before the variant's `pre<Variant>Build`. Check both classpaths for Hopi components and
 * packaged code. With no outputs the guard runs even if the previous build passed.
 */
@DisableCachingByDefault(because = "A check with no outputs")
public abstract class HopiReleaseGuard : DefaultTask() {
    @get:Input
    public abstract val variantName: Property<String>

    /** The variant's build type, whose `<buildType>Implementation` would name a dependency for it. */
    @get:Input
    public abstract val buildType: Property<String>

    /**
     * The Hopi modules found, each with the components that bring it ([HopiRuntimeGraph.refused]):
     * mapped from the variant's resolution result, so resolved when the task's inputs are read (or
     * when the configuration cache stores the task), never while projects are configured.
     */
    @get:Input
    public abstract val runtimes: ListProperty<String>

    /** The modules to remove ([HopiRuntimeGraph.toRemove]), mapped from the same result. */
    @get:Input
    public abstract val remove: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    internal abstract val localArtifacts: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    internal abstract val trackArtifacts: ConfigurableFileCollection

    @TaskAction
    public fun check() {
        val found = runtimes.get()
        if (found.isNotEmpty()) throw GradleException(message(variantName.get(), buildType.get(), found, remove.get()))
        HopiReleaseArtifacts.check(localArtifacts)
        HopiTrackArtifacts.checkAndroid(trackArtifacts)
    }

    internal companion object {
        fun message(variant: String, buildType: String, runtimes: List<String>, remove: List<String>): String =
            "io.github.felipekoga.hopi: variant $variant is not debuggable, but its classpath includes Hopi: " +
                "${runtimes.joinToString()}. Only the hopi-track stub at $HOPI_VERSION is allowed in release. Please declare " +
                "${remove.joinToString()} as debugImplementation, not as implementation or ${buildType}Implementation " +
                "(in this module or the one that brings it), nor as compileOnly."
    }
}

/**
 * Hopi components in a resolved dependency graph, for both release guards (Android's and iOS's,
 * [HopiIosReleaseGuard]). An object, not a function of the plugin: the configuration cache stores
 * the provider mappings that use it.
 */
internal object HopiRuntimeGraph {
    private val modules = setOf(
        HopiModules.API, HopiModules.KTOR, HopiModules.CORE, HopiModules.NETWORK, HopiModules.PERF,
        HopiModules.A11Y, HopiModules.ANALYTICS, HopiModules.LOGS, HopiModules.START, HopiModules.TRACK,
        "hopi-connect", "hopi-cli", "hopi-gradle-plugin", "hopi-instrument",
    )
    private val platformSuffixes = listOf("-android", "-jvm", "-iosarm64", "-iossimulatorarm64", "-iosx64")

    /** The entire published group, including older no-op artifacts and KMP target modules. */
    fun isRuntime(id: ComponentIdentifier): Boolean = when (id) {
        is ProjectComponentIdentifier -> {
            val name = id.projectName
            val base = platformSuffixes.firstOrNull { name.endsWith(it) }?.let { name.removeSuffix(it) } ?: name
            base.removeSuffix("-noop") in modules
        }
        is ModuleComponentIdentifier -> id.group == HopiModules.GROUP
        else -> false
    }

    /** Select the stub's artifacts separately. A project's coordinates are available only in the graph. */
    fun isTrackCandidate(id: ComponentIdentifier): Boolean = when (id) {
        is ModuleComponentIdentifier -> id.group == HopiModules.GROUP && id.module in HopiModules.trackModules && id.version == HOPI_VERSION
        is ProjectComponentIdentifier -> id.projectPath == ":${HopiModules.TRACK}"
        else -> false
    }

    private fun isTrack(component: ResolvedComponentResult, root: ComponentIdentifier): Boolean {
        val id = component.id
        if (!isTrackCandidate(id)) return false
        if (id is ProjectComponentIdentifier) {
            val module = component.moduleVersion ?: return false
            if (id.build != (root as? ProjectComponentIdentifier)?.build ||
                module.group != HopiModules.GROUP || module.name != HopiModules.TRACK || module.version != HOPI_VERSION
            ) return false
        }
        // KMP redirects the root to a platform module. Neither may pull in a runtime or another library.
        return component.dependencies.all { dependency ->
            if (dependency.isConstraint) return@all true
            val target = (dependency as? ResolvedDependencyResult)?.selected?.id as? ModuleComponentIdentifier ?: return@all false
            (target.group == "org.jetbrains.kotlin" && target.module == "kotlin-stdlib") || isTrackCandidate(target)
        }
    }

    /**
     * Each Hopi module in the graph under [root], in the order a walk from the root meets them, as its
     * display name followed by the components that depend on it, the root left out
     * (`project ':hopi-core' (via project ':hopi-network')`, `io.github.felipekoga.hopi:hopi-network:0.1.0`).
     */
    fun refused(root: ResolvedComponentResult): List<String> = runtimesIn(root).map { describe(it, root.id) }

    /**
     * Report the modules a consumer needs to remove. Their Hopi-only transitives go with them.
     */
    fun toRemove(root: ResolvedComponentResult): List<String> {
        val refused = runtimesIn(root)
        val ids = refused.mapTo(HashSet()) { it.id }
        return refused.filter { runtime -> broughtBy(runtime).any { it !in ids } }.map { it.id.displayName }
    }

    /** [refused] of the runtime classpath, then of what only the compile classpath holds. */
    fun refusedByEither(runtime: ResolvedComponentResult, compile: ResolvedComponentResult): List<String> {
        val found = runtimesIn(runtime)
        val ids = found.mapTo(HashSet()) { it.id.displayName }
        return refused(runtime) + runtimesIn(compile).filter { it.id.displayName !in ids }.map { describe(it, compile.id) }
    }

    /** [toRemove] of both classpaths, each runtime once. */
    fun toRemoveFromEither(runtime: ResolvedComponentResult, compile: ResolvedComponentResult): List<String> =
        (toRemove(runtime) + toRemove(compile)).distinct()

    private fun runtimesIn(root: ResolvedComponentResult): List<ResolvedComponentResult> {
        val found = ArrayList<ResolvedComponentResult>()
        val visited = HashSet<ComponentIdentifier>()
        visited.add(root.id)
        val queue = ArrayDeque<ResolvedComponentResult>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val component = queue.removeFirst()
            if (component !== root && isRuntime(component.id) && !isTrack(component, root.id)) found += component
            for (dependency in component.dependencies) {
                if (dependency is ResolvedDependencyResult && visited.add(dependency.selected.id)) queue.add(dependency.selected)
            }
        }
        return found
    }

    /** The components whose dependencies, not constraints, bring [component]: a constraint brings nothing. */
    private fun broughtBy(component: ResolvedComponentResult): List<ComponentIdentifier> =
        component.dependents.filter { !it.isConstraint }.map { it.from.id }

    private fun describe(component: ResolvedComponentResult, root: ComponentIdentifier): String {
        val via = component.dependents.map { it.from.id }.filter { it != root }.map { it.displayName }.distinct()
        return if (via.isEmpty()) component.id.displayName else via.joinToString(prefix = "${component.id.displayName} (via ", postfix = ")")
    }
}
