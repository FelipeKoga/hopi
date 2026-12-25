package dev.koga.hopi.gradle

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/** Test the actual generator against the active Xcode. No simulator or iOS dependencies. */
class SwiftDispatcherTest {
    @Test
    fun theSwiftObserverUsesTheSelectedMethodAndHandlesFoundationValues() {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        val dir = createTempDirectory("dispatcher").toFile()
        try {
            verify(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun verify(dir: File) {
        fun tool(vararg args: String, failure: String? = null): String {
            val process = ProcessBuilder("/usr/bin/xcrun", "--sdk", "macosx", *args)
                .directory(dir).redirectErrorStream(true).start()
            val log = process.inputStream.bufferedReader().readText()
            val status = process.waitFor()
            if (failure == null) assertEquals(0, status, log)
            else assertTrue(status != 0 && failure in log, log)
            return log.trim()
        }

        val host = File(tool("--find", "swiftc")).parentFile.parentFile.resolve("lib/swift/host").path
        val script = requireNotNull(javaClass.getResourceAsStream("Observe.swift"))
        script.use { dir.resolve("Observe.swift").writeBytes(it.readBytes()) }
        val source = dir.resolve("Tracker.swift")
        val original = """
            import Foundation
            struct Custom: _ObjectiveCBridgeable {
                typealias _ObjectiveCType = NSNumber
                func _bridgeToObjectiveC() -> NSNumber { fatalError("read an app object") }
                static func _forceBridgeFromObjectiveC(_ x: NSNumber, result: inout Custom?) {}
                static func _conditionallyBridgeFromObjectiveC(_ x: NSNumber, result: inout Custom?) -> Bool { false }
                static func _unconditionallyBridgeFromObjectiveC(_ x: NSNumber?) -> Custom { Custom() }
            }
            final class CustomText: NSString {
                override var length: Int { fatalError("custom length") }
                override func character(at index: Int) -> unichar { fatalError("custom character") }
            }
            final class Tracker {
                private(set) var sent = 0
                func dispatch(_ name: String, fields data: [String: Any]) {
                    precondition(data["hidden"] as? String == "private")
                    sent += 1
                }
                func dispatch(_ name: String) { sent += 1 }
            }
            let json = #"{"value":42,"currency":"BRL","hidden":"private","large":[1,2]}"#
            var fields = try JSONSerialization.jsonObject(with: Data(json.utf8)) as! [String: Any]
            fields["custom"] = Custom()
            fields["subclass"] = CustomText()
            fields["decimal"] = NSDecimalNumber(string: "19.99")
            fields["wrapped"] = Optional("a") as Any
            fields["big"] = UInt64.max
            fields["small"] = UInt16(7)
            fields["dynamic"] = String(repeating: "BRL", count: fields.count + 10) as NSString
            let tracker = Tracker()
            tracker.dispatch("purchase", fields: fields)
            tracker.dispatch("other")
            precondition(tracker.sent == 2)
        """.trimIndent()
        fun generate(error: String? = null) = tool(
            "swift", "-I", host, "-L", host, "Observe.swift", "Tracker.swift", "main.swift", "Shared",
            "Tracker", "dispatch", "currency,value,large,custom,decimal,wrapped,big,small,subclass,dynamic", failure = error,
        )
        source.writeText("\uFEFF" + original)
        generate()
        assertEquals("\uFEFF" + original, source.readText())
        dir.resolve("Shared.swift").writeText(
            """
            public final class KotlinByte {}
            public final class KotlinShort {}
            public final class KotlinInt {}
            public final class KotlinLong {}
            public final class KotlinFloat {}
            public final class KotlinDouble {}
            public final class KotlinBoolean {}
            public final class Hopi {
                public static let shared = Hopi()
                public func captureDispatch(name: String, params: [String: Any]) {
                    precondition(name == "purchase")
                    precondition(params["value"] as? Int == 42 && params["currency"] as? String == "BRL")
                    precondition(params["hidden"] == nil)
                    precondition((params["large"] as? [String])?.isEmpty == true)
                    precondition(params["small"] as? Int == 7)
                    precondition((params["dynamic"] as? String)?.hasPrefix("BRL") == true)
                    for key in ["custom", "decimal", "wrapped", "big", "subclass"] {
                        precondition((params[key] as? [String])?.isEmpty == true)
                    }
                    print("purchase observed")
                }
            }
            """.trimIndent(),
        )
        tool("swiftc", "-module-name", "Shared", "-emit-module", "-emit-object", "-parse-as-library", "Shared.swift")
        tool("swiftc", "-D", "DEBUG", "-I", ".", "main.swift", "Shared.o", "-o", "probe")
        val proc = ProcessBuilder(dir.resolve("probe").path).directory(dir).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        assertEquals(0, proc.waitFor(), output)
        assertEquals("purchase observed", output.trim())
        tool("swiftc", "-typecheck", "-I", ".", "main.swift", failure = "Compile the original Swift dispatcher outside Debug")
        source.writeText("internal import Shared\ninternal " + original)
        dir.resolve("Other.swift").writeText("internal import Foundation\ninternal import Shared\n")
        generate()
        tool("swiftc", "-typecheck", "-D", "DEBUG", "-I", ".", "main.swift", "Other.swift")
        source.writeText("struct Tracker { func dispatch(_ name: String, data: [String: String]) {} }")
        generate()
        assertTrue(dir.resolve("main.swift").readText().contains("import class Foundation.NSNumber"))
        tool("swiftc", "-swift-version", "6", "-typecheck", "-D", "DEBUG", "-I", ".", "main.swift")
        source.writeText(original.replace("func dispatch(", "func renamed("))
        generate("found 0")
        source.writeText(original.replace("private(set)", "func dispatch(_ x: String, data: [String: String]) {}\nprivate(set)"))
        generate("found 2")
    }
}
