@file:OptIn(ExperimentalCompilerApi::class, UnsafeDuringIrConstructionAPI::class)

package dev.koga.hopi.compiler

import org.jetbrains.kotlin.analyzer.CompilationErrorException
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.compiler.plugin.AbstractCliOption
import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey
import org.jetbrains.kotlin.config.KotlinCompilerVersion
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationContainer
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.types.starProjectedType
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName

private val TARGET = CompilerConfigurationKey<String>("Hopi dispatcher")
private val FIELDS = CompilerConfigurationKey<List<String>>("Hopi allowed fields")

public class HopiObserverOptions : CommandLineProcessor {
    override val pluginId: String = "dev.koga.hopi.analytics"
    override val pluginOptions: List<CliOption> = listOf(
        CliOption("target", "class.method", "Fully qualified dispatcher method", required = true),
        CliOption("field", "name", "Allowed parameter name", required = false, allowMultipleOccurrences = true),
    )

    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) {
        when (option.optionName) {
            "target" -> configuration.put(TARGET, value)
            "field" -> configuration.add(FIELDS, value)
        }
    }
}

public class HopiObserverRegistrar : CompilerPluginRegistrar() {
    override val supportsK2: Boolean = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        val messages = configuration.messageCollector
        // A consumer can override the Native compiler independently of the Kotlin Gradle plugin.
        val version = KotlinCompilerVersion.getVersion()
        if (version != "2.2.21") messages.fail("requires Kotlin compiler 2.2.21, found $version")
        val target = configuration.get(TARGET) ?: messages.fail("missing dispatcher target")
        IrGenerationExtension.registerExtension(EntryObserver(messages, target, configuration.getList(FIELDS).joinToString(",")))
    }
}

private fun MessageCollector.fail(reason: String): Nothing {
    report(CompilerMessageSeverity.ERROR, "Hopi analytics.observe: $reason")
    // Reporting an error alone still lets Kotlin/Native write the klib.
    throw CompilationErrorException()
}

private class EntryObserver(
    private val messages: MessageCollector,
    private val target: String,
    private val fields: String,
) : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        // Search source declarations only. A symbol resolved from another module cannot be rewritten.
        val ownerName = target.substringBeforeLast('.')
        val methodName = target.substringAfterLast('.')
        val owners = mutableListOf<IrClass>()
        fun collect(container: IrDeclarationContainer) {
            for (declaration in container.declarations) {
                if (declaration !is IrClass) continue
                if (declaration.fqNameWhenAvailable?.asString() == ownerName) owners += declaration
                collect(declaration)
            }
        }
        moduleFragment.files.forEach(::collect)
        val signature = "$target(String, Map<String, *>): Unit"
        if (owners.isEmpty()) messages.fail(
            "owner of $signature not found in ${moduleFragment.name}. Configure observe in the KMP module that declares the method.",
        )
        val matches = owners.flatMap { owner ->
            owner.declarations.filterIsInstance<IrSimpleFunction>().filter {
                it.name.asString() == methodName && it.isDispatcher(owner, pluginContext)
            }
        }
        val method = matches.singleOrNull() ?: messages.fail(
            if (matches.isEmpty()) {
                "expected a concrete $signature in ${moduleFragment.name}. " +
                    "Use a non-generic class or object and a non-generic, non-inline, non-suspend member function."
            } else {
                "ambiguous target $signature in ${moduleFragment.name} (${matches.size} matches)"
            },
        )
        val hook = pluginContext.referenceClass(ClassId.topLevel(FqName("dev.koga.hopi.analytics.HopiDispatch")))
            ?: messages.fail("missing HopiDispatch in hopi-api. Use matching Hopi plugin and runtime versions.")
        val types = pluginContext.irBuiltIns
        val hookTypes = listOf(types.stringType.makeNullable(), types.mapClass.starProjectedType.makeNullable(), types.stringType)
        val capture = hook.owner.declarations.filterIsInstance<IrSimpleFunction>().singleOrNull {
            hook.owner.kind == ClassKind.OBJECT && it.name.asString() == "capture" && it.returnType == types.unitType &&
                it.parameters.drop(1).map { parameter -> parameter.type } == hookTypes
        } ?: messages.fail("incompatible HopiDispatch.capture in hopi-api. Use matching Hopi plugin and runtime versions.")

        val (_, name, params) = method.parameters
        val builder = DeclarationIrBuilder(pluginContext, method.symbol, method.startOffset, method.startOffset)
        val call = builder.irCall(capture.symbol).apply {
            arguments[0] = builder.irGetObject(hook)
            arguments[1] = builder.irGet(name)
            arguments[2] = builder.irGet(params)
            arguments[3] = builder.irString(fields)
        }
        (method.body as IrBlockBody).statements.add(0, call)
    }

    private fun IrSimpleFunction.isDispatcher(owner: IrClass, context: IrPluginContext): Boolean {
        if (owner.kind != ClassKind.CLASS && owner.kind != ClassKind.OBJECT) return false
        if (owner.isValue || owner.typeParameters.isNotEmpty()) return false
        if (origin != IrDeclarationOrigin.DEFINED || isFakeOverride || body !is IrBlockBody ||
            isSuspend || isInline || isTailrec || typeParameters.isNotEmpty()
        ) return false
        if (parameters.map { it.kind } != listOf(IrParameterKind.DispatchReceiver, IrParameterKind.Regular, IrParameterKind.Regular)) return false
        val types = context.irBuiltIns
        val map = parameters[2].type as? IrSimpleType ?: return false
        return returnType == types.unitType && parameters[1].type == types.stringType &&
            map.classifier == types.mapClass && !map.isNullable() && map.arguments.first().typeOrNull == types.stringType
    }
}
