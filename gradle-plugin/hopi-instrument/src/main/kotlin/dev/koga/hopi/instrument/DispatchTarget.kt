package dev.koga.hopi.instrument

import java.util.Collections
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

/**
 * The app's own analytics dispatcher, `hopi { analytics { observe("demo.Tracker.dispatch", "value") } }`:
 * the concrete instance method [method]`(String, Map)` returning void that the class [owner] declares
 * in its source (not one the compiler added).
 * [owner] is the source name, with dots for nested classes too; [fields] is the comma-separated list
 * the hook takes.
 */
public data class DispatchTarget(val owner: String, val method: String, val fields: String) {
    /**
     * The internal names [owner] can stand for: a dot separates packages or, from some point on,
     * nested classes (`demo.Outer.Inner` is `demo/Outer/Inner`, `demo/Outer$Inner` or `demo$Outer$Inner`).
     */
    public val classNames: Set<String>
        get() {
            val names = linkedSetOf(owner.replace('.', '/'))
            var name = names.first()
            while ('/' in name) {
                val split = name.lastIndexOf('/')
                name = name.substring(0, split) + "$" + name.substring(split + 1)
                names += name
            }
            return names
        }

    internal fun isMethod(access: Int, name: String?, descriptor: String?): Boolean =
        name == method && descriptor == HookDescriptors.DISPATCH_DESCRIPTOR && access and NO_ENTRY == 0

    /**
     * Why the class file [bytes], as the app packages it, does not observe this method exactly once;
     * null when it does. Reads what the rewrite left, so a class AGP never handed to it (an exclude
     * pattern) is reported too. The calls are compared whole, from the method's entry to the hook,
     * and what other instrumentation adds around them is accepted.
     */
    public fun problem(bytes: ByteArray): String? {
        val found = Reader()
        // With the local variables' names, where kotlinc marks an inline function.
        ClassReader(bytes).accept(found, ClassReader.SKIP_FRAMES)
        val access = found.access
        val only = if (found.similar.isEmpty()) "" else ", only ${found.similar.joinToString()}"
        return when {
            found.isInterface -> "$owner is an interface. Name the class that implements the method"
            access == null -> "$owner declares no $method(String, java.util.Map) returning void$only" +
                ". Name the class that declares the method; a Kotlin internal function has another name in bytecode"
            access and Opcodes.ACC_STATIC != 0 -> "$owner.$method is static, not an instance method"
            access and Opcodes.ACC_ABSTRACT != 0 -> "$owner.$method is abstract. Name the class that implements it"
            access and Opcodes.ACC_NATIVE != 0 -> "$owner.$method is native, so it has no body to observe"
            access and GENERATED != 0 -> "$owner declares $method(String, java.util.Map) as a bridge or synthetic method$only" +
                ". Calls to the method in the source do not pass through it; name a method declared with exactly (String, java.util.Map)"
            found.entry.isKotlinInline(method) -> "$owner.$method is a Kotlin inline function: its callers have a copy of its body and never call it. Remove inline"
            found.entry.forwardsToDefaults(found.className, method) ->
                "$owner.$method forwards to a Kotlin default-argument method. Kotlin calls can bypass an @JvmOverloads overload. " +
                    "Select a method declared with exactly (String, java.util.Map)"
            found.bridge == null && found.entry.mentions(HookDescriptors.DISPATCH_BRIDGE) == 0 -> "$owner was not instrumented. Remove the exclude pattern that matches it " +
                "(hopi { network { excludeClasses(...) } } or another plugin's instrumentation excludes)"
            else -> callProblem(found)?.let { "$owner.$method must call Hopi once, at its start, but $it. Another plugin's instrumentation may have changed it" }
        }
    }

    private fun callProblem(found: Reader): String? {
        val entry = found.entry
        val bridge = found.bridge ?: return "its class has no ${HookDescriptors.DISPATCH_BRIDGE}"
        val calls = entry.mentions(HookDescriptors.DISPATCH_BRIDGE)
        val captures = bridge.mentions(HookDescriptors.DISPATCH_HOOK + "." + HookDescriptors.CAPTURE)
        return when {
            calls != 1 || captures != 1 -> "it has $calls calls to a bridge with $captures captures"
            found.bridgeAccess and Opcodes.ACC_STATIC == 0 -> "the bridge is not static"
            !entry.startsWithCall(entryCall(found.className)) -> "the call to the bridge is not the expected one"
            !bridge.startsWithCall(captureCall(fields)) -> "the bridge's call to ${HookDescriptors.CAPTURE} is not the expected one"
            !bridge.dropsWhatItThrows(captureCall(fields)) -> "the bridge does not catch what ${HookDescriptors.CAPTURE} throws"
            else -> null
        }
    }

    private inner class Reader : ClassVisitor(Opcodes.ASM9) {
        var className = ""
        var isInterface = false
        var access: Int? = null
        val entry = Code()
        var bridgeAccess = 0
        var bridge: Code? = null
        val similar = ArrayList<String>()

        override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
            className = name
            isInterface = access and Opcodes.ACC_INTERFACE != 0
        }

        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
            if (name == HookDescriptors.DISPATCH_BRIDGE && descriptor == HookDescriptors.DISPATCH_DESCRIPTOR) {
                bridgeAccess = access
                return Code().also { bridge = it }
            }
            if (name == method && descriptor == HookDescriptors.DISPATCH_DESCRIPTOR) {
                this.access = access
                return entry
            }
            // Overloads, and the names Kotlin mangles: `dispatch$app_debug`, `dispatch-1a2b3c`.
            if (name == method || name.startsWith("$method$") || name.startsWith("$method-")) similar += describe(name, descriptor)
            return null
        }

        private fun describe(name: String, descriptor: String): String =
            Type.getArgumentTypes(descriptor).joinToString(", ", "$name(", "): ${Type.getReturnType(descriptor).className}") { it.className }
    }

    private companion object {
        /** What the compiler adds: a bridge to an override with other types, an accessor. */
        const val GENERATED = Opcodes.ACC_BRIDGE or Opcodes.ACC_SYNTHETIC
        const val NO_ENTRY = Opcodes.ACC_STATIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE or GENERATED
    }
}

/** The hook an observed class calls, `HopiDispatch` of `hopi-api`. */
public object DispatchHook {
    /**
     * Why the class file [bytes] of [HookDescriptors.DISPATCH_HOOK] cannot take the bridge's call, which
     * would drop every event without a word, since the bridge catches linkage errors too; null when it can.
     */
    public fun problem(bytes: ByteArray): String? {
        var classAccess = 0
        var instance = 0
        var capture = 0
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
                    classAccess = access
                }

                override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                    if (name == INSTANCE && descriptor == HOOK_TYPE) instance = access
                    return null
                }

                override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                    if (name == HookDescriptors.CAPTURE && descriptor == HookDescriptors.CAPTURE_DESCRIPTOR) capture = access
                    return null
                }
            },
            ClassReader.SKIP_CODE,
        )
        val fits = classAccess and (Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE) == Opcodes.ACC_PUBLIC &&
            instance and PUBLIC_STATIC == PUBLIC_STATIC &&
            capture and (PUBLIC_STATIC or Opcodes.ACC_ABSTRACT) == Opcodes.ACC_PUBLIC
        return if (fits) null else "has no public ${HookDescriptors.CAPTURE}(String, java.util.Map, String) on a public $INSTANCE"
    }

    private const val PUBLIC_STATIC = Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC
}

private const val INSTANCE = "INSTANCE"
private const val HOOK_TYPE = "L${HookDescriptors.DISPATCH_HOOK};"
private const val THROWABLE = "java/lang/Throwable"

/** The three instructions [DispatchVisitor] puts at the entry of a method of [className], as [Code] has them. */
private fun entryCall(className: String): List<String> = Code().apply { callBridge(className) }.instructions

/** The bridge's call to the hook, as [Code] has it. */
private fun captureCall(fields: String): List<String> = Code().apply { callHook(fields) }.instructions

private fun MethodVisitor.callBridge(className: String) {
    visitVarInsn(Opcodes.ALOAD, 1)
    visitVarInsn(Opcodes.ALOAD, 2)
    visitMethodInsn(Opcodes.INVOKESTATIC, className, HookDescriptors.DISPATCH_BRIDGE, HookDescriptors.DISPATCH_DESCRIPTOR, false)
}

private fun MethodVisitor.callHook(fields: String) {
    visitFieldInsn(Opcodes.GETSTATIC, HookDescriptors.DISPATCH_HOOK, INSTANCE, HOOK_TYPE)
    visitVarInsn(Opcodes.ALOAD, 0)
    visitVarInsn(Opcodes.ALOAD, 1)
    visitLdcInsn(fields)
    visitMethodInsn(Opcodes.INVOKEVIRTUAL, HookDescriptors.DISPATCH_HOOK, HookDescriptors.CAPTURE, HookDescriptors.CAPTURE_DESCRIPTOR, false)
}

/** One method's instructions as text, opcode and operands, to compare with the expected ones. */
private class Code : MethodVisitor(Opcodes.ASM9) {
    val instructions = ArrayList<String>()
    private val labels = HashMap<Label, Int>()
    private val catches = ArrayList<Catch>()
    private val variables = ArrayList<Variable>()

    /** Where the code first can leave the straight line from its entry. */
    private var firstBranch = Int.MAX_VALUE

    private class Catch(val start: Label, val end: Label, val handler: Label, val type: String?)

    private class Variable(val name: String, val end: Label, val index: Int)

    fun mentions(member: String): Int = instructions.count { member in it }

    // @JvmOverloads stubs have neither ACC_BRIDGE nor ACC_SYNTHETIC. The generated
    // two-argument method calls the wider declaration through its static default stub.
    fun forwardsToDefaults(owner: String, method: String): Boolean {
        val prefix = "${Opcodes.INVOKESTATIC} $owner.$method\$default "
        return instructions.any { it.startsWith(prefix) }
    }

    /** Whether [call] is here, unbroken, and every run of the method reaches it. */
    fun startsWithCall(call: List<String>): Boolean {
        val at = Collections.indexOfSubList(instructions, call)
        return at >= 0 && at <= firstBranch
    }

    /** Whether the first handler around [call] is for every throwable and starts by dropping it. */
    fun dropsWhatItThrows(call: List<String>): Boolean {
        val at = Collections.indexOfSubList(instructions, call)
        val around = catches.firstOrNull { labels.getValue(it.start) <= at && labels.getValue(it.end) >= at + call.size } ?: return false
        return (around.type == null || around.type == THROWABLE) && instructions.getOrNull(labels.getValue(around.handler)) == "${Opcodes.POP}"
    }

    /**
     * kotlinc gives the body of `inline fun [method]` a variable `$i$f$<method>`, its first after the
     * parameters, in scope to the end. A body that calls another inline function of that name has the
     * same variable, but after that function's arguments or in scope for a part of the code only.
     */
    fun isKotlinInline(method: String): Boolean {
        // Slots 0 to 2 are `this`, the name and the parameters.
        val first = variables.filter { it.index > 2 }.minOfOrNull { it.index } ?: return false
        return variables.any { it.index == first && it.name == "\$i\$f\$$method" && labels[it.end] == instructions.size }
    }

    private fun add(opcode: Int, vararg operands: Any?) {
        val branches = opcode in Opcodes.IFEQ..Opcodes.RETURN || opcode == Opcodes.ATHROW || opcode == Opcodes.IFNULL || opcode == Opcodes.IFNONNULL
        if (branches && firstBranch == Int.MAX_VALUE) firstBranch = instructions.size
        instructions += (listOf(opcode) + operands).joinToString(" ")
    }

    override fun visitInsn(opcode: Int) = add(opcode)
    override fun visitIntInsn(opcode: Int, operand: Int) = add(opcode, operand)
    override fun visitVarInsn(opcode: Int, varIndex: Int) = add(opcode, varIndex)
    override fun visitTypeInsn(opcode: Int, type: String) = add(opcode, type)
    override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) = add(opcode, "$owner.$name", descriptor)
    override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) =
        add(opcode, "$owner.$name", descriptor, isInterface)

    override fun visitInvokeDynamicInsn(name: String, descriptor: String, bootstrapMethodHandle: Handle, vararg bootstrapMethodArguments: Any?) =
        add(Opcodes.INVOKEDYNAMIC, name, descriptor)

    override fun visitJumpInsn(opcode: Int, label: Label) = add(opcode)
    override fun visitLdcInsn(value: Any) = add(Opcodes.LDC, value.javaClass.name, value)
    override fun visitIincInsn(varIndex: Int, increment: Int) = add(Opcodes.IINC, varIndex, increment)
    override fun visitTableSwitchInsn(min: Int, max: Int, dflt: Label, vararg labels: Label) = add(Opcodes.TABLESWITCH)
    override fun visitLookupSwitchInsn(dflt: Label, keys: IntArray, labels: Array<out Label>) = add(Opcodes.LOOKUPSWITCH)
    override fun visitMultiANewArrayInsn(descriptor: String, numDimensions: Int) = add(Opcodes.MULTIANEWARRAY, descriptor, numDimensions)

    override fun visitLabel(label: Label) {
        labels[label] = instructions.size
    }

    override fun visitTryCatchBlock(start: Label, end: Label, handler: Label, type: String?) {
        catches += Catch(start, end, handler, type)
    }

    override fun visitLocalVariable(name: String, descriptor: String, signature: String?, start: Label, end: Label, index: Int) {
        variables += Variable(name, end, index)
    }
}

/**
 * Makes [target]'s method start by calling [HookDescriptors.DISPATCH_BRIDGE], added at the class's
 * end, with its own two arguments. The bridge holds the hook's call and its `catch`, so the app's
 * method gains no branch, no local and no frame, and nothing the hook does (not even a missing
 * class) reaches it. A class without that method, or an interface, is left alone:
 * [DispatchTarget.problem] says why, once the build has every class.
 */
internal class DispatchVisitor(
    api: Int,
    next: ClassVisitor,
    private val target: DispatchTarget,
    private val listener: HopiRewriter.Listener?,
) : ClassVisitor(api, next) {
    private var className = ""
    private var isInterface = false
    private var observed = false

    override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
        className = name
        isInterface = access and Opcodes.ACC_INTERFACE != 0
        super.visit(version, access, name, signature, superName, interfaces)
    }

    override fun visitMethod(access: Int, name: String?, descriptor: String?, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
        val method = super.visitMethod(access, name, descriptor, signature, exceptions) ?: return null
        if (isInterface || !target.isMethod(access, name, descriptor)) return method
        observed = true
        return EntryVisitor(api, method)
    }

    override fun visitEnd() {
        if (observed) {
            addBridge()
            listener?.rewrote(className, "entry ${target.method}${HookDescriptors.DISPATCH_DESCRIPTOR}")
        }
        super.visitEnd()
    }

    private inner class EntryVisitor(api: Int, next: MethodVisitor) : MethodVisitor(api, next) {
        /** Before the body's first label, so a loop back to the start does not repeat it. */
        override fun visitCode() {
            super.visitCode()
            callBridge(className)
        }

        override fun visitMaxs(maxStack: Int, maxLocals: Int) = super.visitMaxs(maxOf(maxStack, 2), maxLocals)
    }

    private fun addBridge() {
        val access = Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC
        // Null only when a later visitor drops the method.
        val method = super.visitMethod(access, HookDescriptors.DISPATCH_BRIDGE, HookDescriptors.DISPATCH_DESCRIPTOR, null, null) ?: return
        val start = Label()
        val end = Label()
        val handler = Label()
        method.visitCode()
        method.visitTryCatchBlock(start, end, handler, THROWABLE)
        method.visitLabel(start)
        method.callHook(target.fields)
        method.visitLabel(end)
        method.visitInsn(Opcodes.RETURN)
        method.visitLabel(handler)
        // Expanded, the form AGP reads classes in, which every visitor after this one accepts.
        method.visitFrame(Opcodes.F_NEW, 2, arrayOf<Any>("java/lang/String", "java/util/Map"), 1, arrayOf<Any>(THROWABLE))
        method.visitInsn(Opcodes.POP)
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(4, 2)
        method.visitEnd()
    }
}
