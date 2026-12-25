package dev.koga.hopi.instrument

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode

/**
 * The build-time rewrite of docs/design/android-capture.md ("Interception points"). Every change
 * replaces one instruction with one of the same stack effect, or one bootstrap handle with another,
 * or adds one class annotation or one method without a branch: the app's own methods gain no local,
 * no branch and no stack, so frames copied from the input stay valid and no class hierarchy is loaded.
 *
 * - In OkHttp's `RealCall`: `invokevirtual OkHttpClient.interceptors()` becomes
 *   `invokestatic HopiOkHttpHooks.interceptors(OkHttpClient)`, and the class gains
 *   `@HopiInstrumented` when that happened.
 * - Everywhere: `invokevirtual URL.openConnection()`, `openConnection(Proxy)`, `openStream()`,
 *   `getContent()` and `getContent(Class[])`, and the same methods as `H_INVOKEVIRTUAL` handles of a
 *   `LambdaMetafactory` bootstrap (a method reference), go to the static hook of the same name in
 *   `HopiUrlHooks`, which takes the `URL` first.
 * - Everywhere but in the provider's own classes, with [Options.firebaseAnalytics]: `invokevirtual
 *   FirebaseAnalytics.logEvent(String, Bundle)`, and its method references, go to a private static
 *   method the calling class gains, which calls `HopiFirebaseHooks.logEvent(String, Bundle)` and then
 *   the real method with the same arguments. The hook is in `hopi-analytics`, which has no Firebase
 *   dependency; only the generated method names Firebase's type, in a class that named it already.
 * - In the class [Options.dispatch] names: its method starts with a call to a private static method
 *   the class gains, which calls `HopiDispatch.capture` and drops what it throws ([DispatchTarget]).
 *
 * Classes of Hopi's own network runtime (`dev.koga.hopi.android.`) are never rewritten.
 */
public object HopiRewriter {
    /** What a rewrite should touch. */
    public data class Options(
        val okhttp: Boolean = true,
        val urlConnection: Boolean = true,
        /** Off by default: its hook is in `hopi-analytics`, which the app may not have. */
        val firebaseAnalytics: Boolean = false,
        /** The app's analytics dispatcher; its hook is in `hopi-api`, which `hopi-analytics` brings. */
        val dispatch: DispatchTarget? = null,
    )

    /** Called once per rewritten instruction or handle, with the class's internal name. */
    public fun interface Listener {
        public fun rewrote(className: String, what: String)
    }

    /** Whether AGP must hand the class named [className] (dotted, as `ClassData` gives it) to [visitor]. */
    public fun isInstrumentable(className: String, options: Options): Boolean {
        val internal = className.replace('.', '/')
        if (internal.startsWith(HookDescriptors.RUNTIME_PACKAGE)) return false
        if (options.okhttp && internal in HookDescriptors.REAL_CALL_CLASSES) return true
        if (dispatchIn(internal, options) != null) return true
        // Call sites cannot be seen from the class's name, supertypes or annotations.
        return options.urlConnection || capturesFirebase(internal, options)
    }

    /**
     * The visitor that rewrites the class named [className] (internal or dotted name) into [next].
     * [api] is the ASM API level (AGP's `instrumentationContext.apiVersion`).
     */
    public fun visitor(api: Int, next: ClassVisitor, className: String, options: Options, listener: Listener? = null): ClassVisitor {
        val internal = className.replace('.', '/')
        if (internal.startsWith(HookDescriptors.RUNTIME_PACKAGE)) return next
        val dispatchStage = dispatchIn(internal, options)?.let { DispatchVisitor(api, next, it, listener) } ?: next
        val firebaseStage = if (capturesFirebase(internal, options)) FirebaseCallSiteVisitor(api, dispatchStage, listener) else dispatchStage
        val urlStage = if (options.urlConnection) UrlCallSiteVisitor(api, firebaseStage, listener) else firebaseStage
        return if (options.okhttp && internal in HookDescriptors.REAL_CALL_CLASSES) RealCallVisitor(api, urlStage, listener) else urlStage
    }

    private fun dispatchIn(internalName: String, options: Options): DispatchTarget? =
        options.dispatch?.takeIf { internalName in it.classNames }

    private fun capturesFirebase(internalName: String, options: Options): Boolean =
        options.firebaseAnalytics && !HookDescriptors.isFirebaseInternal(internalName)

    /** Rewrites one class file, for tests and tools; returns the input itself when nothing changed. */
    public fun rewrite(bytes: ByteArray, options: Options = Options(), listener: Listener? = null): ByteArray {
        val reader = ClassReader(bytes)
        if (!isInstrumentable(reader.className, options)) return bytes
        var changed = false
        val counting = Listener { name, what ->
            changed = true
            listener?.rewrote(name, what)
        }
        // COPY_FRAMES, as AGP's default: the reader's frames are written back unchanged.
        val writer = ClassWriter(reader, 0)
        reader.accept(visitor(Opcodes.ASM9, writer, reader.className, options, counting), 0)
        return if (changed) writer.toByteArray() else bytes
    }

    /**
     * Buffers OkHttp's `RealCall` (one class) so the annotation can be added in its place, before
     * the members, and only once the rewrite is known to have happened.
     */
    private class RealCallVisitor(api: Int, private val next: ClassVisitor, private val listener: Listener?) : ClassNode(api) {
        override fun visitEnd() {
            super.visitEnd()
            var rewritten = 0
            for (method in methods) {
                val instructions = method.instructions ?: continue
                for (instruction in instructions.toArray()) {
                    if (instruction !is MethodInsnNode) continue
                    if (instruction.opcode != Opcodes.INVOKEVIRTUAL || instruction.owner != HookDescriptors.OKHTTP_CLIENT ||
                        instruction.name != HookDescriptors.INTERCEPTORS || instruction.desc != HookDescriptors.INTERCEPTORS_DESCRIPTOR
                    ) {
                        continue
                    }
                    instructions.set(
                        instruction,
                        MethodInsnNode(Opcodes.INVOKESTATIC, HookDescriptors.OKHTTP_HOOKS, HookDescriptors.INTERCEPTORS, HookDescriptors.OKHTTP_HOOK_DESCRIPTOR, false),
                    )
                    rewritten++
                    listener?.rewrote(name, "OkHttpClient.interceptors in ${method.name}")
                }
            }
            val annotated = visibleAnnotations?.any { it.desc == HookDescriptors.INSTRUMENTED_ANNOTATION } == true
            if (rewritten > 0 && !annotated) {
                val list = visibleAnnotations ?: ArrayList<AnnotationNode>().also { visibleAnnotations = it }
                list += AnnotationNode(api, HookDescriptors.INSTRUMENTED_ANNOTATION)
            }
            accept(next)
        }
    }

    private class UrlCallSiteVisitor(api: Int, next: ClassVisitor, private val listener: Listener?) : ClassVisitor(api, next) {
        private var className = ""

        override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
            className = name
            super.visit(version, access, name, signature, superName, interfaces)
        }

        override fun visitMethod(access: Int, name: String?, descriptor: String?, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
            val method = super.visitMethod(access, name, descriptor, signature, exceptions) ?: return null
            return UrlMethodVisitor(api, method)
        }

        private inner class UrlMethodVisitor(api: Int, next: MethodVisitor) : MethodVisitor(api, next) {
            override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                val hook = if (opcode == Opcodes.INVOKEVIRTUAL && owner == HookDescriptors.URL) HookDescriptors.urlHook(name, descriptor) else null
                if (hook == null) {
                    super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                    return
                }
                super.visitMethodInsn(Opcodes.INVOKESTATIC, HookDescriptors.URL_HOOKS, hook.name, hook.hookDescriptor, false)
                listener?.rewrote(className, "call $hook")
            }

            override fun visitInvokeDynamicInsn(name: String?, descriptor: String?, bootstrap: Handle, vararg arguments: Any?) {
                if (bootstrap.owner != LAMBDA_METAFACTORY) {
                    super.visitInvokeDynamicInsn(name, descriptor, bootstrap, *arguments)
                    return
                }
                val rewritten = arguments.map { argument ->
                    val handle = argument as? Handle ?: return@map argument
                    val hook = if (handle.tag == Opcodes.H_INVOKEVIRTUAL && handle.owner == HookDescriptors.URL) HookDescriptors.urlHook(handle.name, handle.desc) else null
                    if (hook == null) return@map argument
                    listener?.rewrote(className, "handle $hook")
                    Handle(Opcodes.H_INVOKESTATIC, HookDescriptors.URL_HOOKS, hook.name, hook.hookDescriptor, false)
                }
                super.visitInvokeDynamicInsn(name, descriptor, bootstrap, *rewritten.toTypedArray())
            }
        }
    }

    /**
     * Sends the class's Firebase calls through [HookDescriptors.FIREBASE_BRIDGE], added at its end
     * when one was found. The bridge holds the only direct call left and is itself never rewritten,
     * so a second pass changes nothing and an event is recorded once.
     */
    private class FirebaseCallSiteVisitor(api: Int, next: ClassVisitor, private val listener: Listener?) : ClassVisitor(api, next) {
        private var className = ""
        private var isInterface = false
        private var canHoldBridge = true
        private var bridgeNeeded = false
        private var bridgePresent = false

        override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
            className = name
            isInterface = access and Opcodes.ACC_INTERFACE != 0
            // An interface has static methods from Java 8's class files on. An older one has no code
            // but its initializer, whose calls are left alone.
            canHoldBridge = !isInterface || version and 0xFFFF >= Opcodes.V1_8
            super.visit(version, access, name, signature, superName, interfaces)
        }

        override fun visitMethod(access: Int, name: String?, descriptor: String?, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
            val method = super.visitMethod(access, name, descriptor, signature, exceptions) ?: return null
            if (name == HookDescriptors.FIREBASE_BRIDGE && descriptor == HookDescriptors.FIREBASE_BRIDGE_DESCRIPTOR) {
                bridgePresent = true
                return method
            }
            return if (canHoldBridge) FirebaseMethodVisitor(api, method) else method
        }

        override fun visitEnd() {
            if (bridgeNeeded && !bridgePresent) addBridge()
            super.visitEnd()
        }

        private fun addBridge() {
            val access = Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC
            // Null only when a later visitor drops the method.
            val method = super.visitMethod(access, HookDescriptors.FIREBASE_BRIDGE, HookDescriptors.FIREBASE_BRIDGE_DESCRIPTOR, null, null) ?: return
            method.visitCode()
            // The hook first: it reads the Bundle before the provider's threads have it. It never throws.
            method.visitVarInsn(Opcodes.ALOAD, 1)
            method.visitVarInsn(Opcodes.ALOAD, 2)
            method.visitMethodInsn(Opcodes.INVOKESTATIC, HookDescriptors.FIREBASE_HOOKS, HookDescriptors.LOG_EVENT, HookDescriptors.LOG_EVENT_DESCRIPTOR, false)
            method.visitVarInsn(Opcodes.ALOAD, 0)
            method.visitVarInsn(Opcodes.ALOAD, 1)
            method.visitVarInsn(Opcodes.ALOAD, 2)
            method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, HookDescriptors.FIREBASE_ANALYTICS, HookDescriptors.LOG_EVENT, HookDescriptors.LOG_EVENT_DESCRIPTOR, false)
            method.visitInsn(Opcodes.RETURN)
            method.visitMaxs(3, 3)
            method.visitEnd()
        }

        private inner class FirebaseMethodVisitor(api: Int, next: MethodVisitor) : MethodVisitor(api, next) {
            override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                if (opcode != Opcodes.INVOKEVIRTUAL || !isLogEvent(owner, name, descriptor)) {
                    super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                    return
                }
                bridgeNeeded = true
                super.visitMethodInsn(
                    Opcodes.INVOKESTATIC,
                    className,
                    HookDescriptors.FIREBASE_BRIDGE,
                    HookDescriptors.FIREBASE_BRIDGE_DESCRIPTOR,
                    this@FirebaseCallSiteVisitor.isInterface,
                )
                listener?.rewrote(className, "call $LOG_EVENT_LABEL")
            }

            override fun visitInvokeDynamicInsn(name: String?, descriptor: String?, bootstrap: Handle, vararg arguments: Any?) {
                if (bootstrap.owner != LAMBDA_METAFACTORY) {
                    super.visitInvokeDynamicInsn(name, descriptor, bootstrap, *arguments)
                    return
                }
                val rewritten = arguments.map { argument ->
                    val handle = argument as? Handle ?: return@map argument
                    if (handle.tag != Opcodes.H_INVOKEVIRTUAL || !isLogEvent(handle.owner, handle.name, handle.desc)) return@map argument
                    bridgeNeeded = true
                    listener?.rewrote(className, "handle $LOG_EVENT_LABEL")
                    Handle(Opcodes.H_INVOKESTATIC, className, HookDescriptors.FIREBASE_BRIDGE, HookDescriptors.FIREBASE_BRIDGE_DESCRIPTOR, isInterface)
                }
                super.visitInvokeDynamicInsn(name, descriptor, bootstrap, *rewritten.toTypedArray())
            }
        }

        private fun isLogEvent(owner: String, name: String, descriptor: String): Boolean =
            owner == HookDescriptors.FIREBASE_ANALYTICS && name == HookDescriptors.LOG_EVENT && descriptor == HookDescriptors.LOG_EVENT_DESCRIPTOR
    }

    private const val LOG_EVENT_LABEL = "FirebaseAnalytics.${HookDescriptors.LOG_EVENT}${HookDescriptors.LOG_EVENT_DESCRIPTOR}"
    private const val LAMBDA_METAFACTORY = "java/lang/invoke/LambdaMetafactory"
}
