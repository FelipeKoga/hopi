package dev.koga.hopi.gradle

import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import dev.koga.hopi.instrument.DispatchTarget
import dev.koga.hopi.instrument.HopiRewriter
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.objectweb.asm.ClassVisitor

/** AGP's entry into [HopiRewriter], registered for debuggable variants only. */
public abstract class HopiClassVisitorFactory : AsmClassVisitorFactory<HopiClassVisitorFactory.Parameters> {
    public interface Parameters : InstrumentationParameters {
        @get:Input
        public val okhttp: Property<Boolean>

        @get:Input
        public val urlConnection: Property<Boolean>

        @get:Input
        public val firebaseAnalytics: Property<Boolean>

        /** The analytics dispatcher to observe, its class (with dots), method and fields; all three or none. */
        @get:Input
        @get:Optional
        public val dispatchOwner: Property<String>

        @get:Input
        @get:Optional
        public val dispatchMethod: Property<String>

        @get:Input
        @get:Optional
        public val dispatchFields: Property<String>

        @get:Input
        @get:Optional
        public val dispatchExcludes: ListProperty<String>
    }

    private val options: HopiRewriter.Options
        get() = with(parameters.get()) {
            HopiRewriter.Options(
                okhttp = okhttp.get(),
                urlConnection = urlConnection.get(),
                firebaseAnalytics = firebaseAnalytics.get(),
                dispatch = dispatchOwner.orNull?.let { DispatchTarget(it, dispatchMethod.get(), dispatchFields.get()) },
            )
        }

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        HopiRewriter.visitor(instrumentationContext.apiVersion.get(), nextClassVisitor, classContext.currentClassData.className, options)

    override fun isInstrumentable(classData: ClassData): Boolean {
        val name = classData.className
        val selected = options
        if (!HopiRewriter.isInstrumentable(name, selected)) return false
        // AGP's classfile globs do not consistently accept the dotted package patterns exposed
        // by the DSL. Enforce those on the dispatcher too, including for library transforms.
        val internal = name.replace('.', '/')
        if (selected.dispatch?.classNames?.contains(internal) == true &&
            parameters.get().dispatchExcludes.getOrElse(emptyList()).any { excludes(it, internal) }
        ) return false
        return true
    }
}
