// Build-host only. Use the parser shipped with Xcode, never a textual method-name search.
import Foundation
import SwiftParser
import SwiftSyntax

func reject(_ reason: String) -> Never {
    FileHandle.standardError.write(Data("error: Hopi: \(reason)\n".utf8))
    exit(1)
}

let args = CommandLine.arguments
guard args.count == 7 else { reject("expected source, output, framework, type, method and fields") }
let (input, output, module, owner, method, fields) = (args[1], args[2], args[3], args[4], args[5], args[6])
var bytes = try Data(contentsOf: URL(fileURLWithPath: input))
// The parser does not include a UTF-8 BOM in declaration offsets.
if bytes.starts(with: [0xef, 0xbb, 0xbf]) { bytes = Data(bytes.dropFirst(3)) }
guard let source = String(data: bytes, encoding: .utf8) else { reject("expected UTF-8 input") }
let tree = Parser.parse(source: source)
guard !tree.hasError else { reject("Swift parsing failed for \(input)") }

// Restrict the selection to unconditional declarations. Choosing a method in an inactive
// #if branch would otherwise install nothing and still produce a successful build.
func members(of item: CodeBlockItemSyntax) -> MemberBlockItemListSyntax? {
    if let c = item.item.as(ClassDeclSyntax.self), c.name.text == owner { return c.memberBlock.members }
    if let s = item.item.as(StructDeclSyntax.self), s.name.text == owner { return s.memberBlock.members }
    return nil
}

func compact(_ type: TypeSyntax) -> String {
    type.tokens(viewMode: .sourceAccurate).map(\.text).joined()
}

let candidates = tree.statements.compactMap(members).flatMap { $0 }.compactMap {
    $0.decl.as(FunctionDeclSyntax.self)
}.filter { fn in
    let parameters = Array(fn.signature.parameterClause.parameters)
    let result = fn.signature.returnClause.map { compact($0.type) } ?? "Void"
    return fn.name.text == method && fn.body != nil && fn.genericParameterClause == nil &&
        fn.signature.effectSpecifiers == nil && (result == "Void" || result == "()") &&
        !fn.modifiers.contains { $0.name.text == "static" || $0.name.text == "class" } &&
        parameters.count == 2 && parameters.allSatisfy { $0.ellipsis == nil && $0.attributes.isEmpty } &&
        compact(parameters[0].type) == "String" &&
        ["[String:Any]", "[String:String]", "Dictionary<String,Any>", "Dictionary<String,String>"].contains(compact(parameters[1].type))
}
guard candidates.count == 1, let fn = candidates.first, let body = fn.body else {
    reject("expected exactly one concrete \(owner).\(method)(String, [String: Any]) -> Void in \(input), found \(candidates.count)")
}
let identifiers = fn.signature.parameterClause.parameters.map { ($0.secondName ?? $0.firstName).text }
guard identifiers.allSatisfy({ $0 != "_" && !$0.isEmpty }) else { reject("both arguments need local names") }

// An explicit projection also avoids bridging unselected custom objects into Objective-C.
// Keep the original parameter expressions, including their external labels and defaults, intact.
let keys = fields.split(separator: ",").map { "\"\($0)\"" }.joined(separator: ", ")
// Swift can reject a mix of implicit and explicit import access levels, even across files.
// Reuse existing unconditional imports and limit new ones to the symbols we actually use.
let imports = tree.statements.compactMap { $0.item.as(ImportDeclSyntax.self) }
func scopedImport(_ name: String, _ symbol: String) -> String {
    let existing = imports.filter { $0.path.first?.name.text == name }
    if existing.contains(where: { $0.path.count == 1 || $0.path.last?.name.text == symbol }) { return "" }
    let access = existing.first?.modifiers.first.map { $0.name.text + " " } ?? ""
    let kind = symbol == "class_getImageName" ? "func" : (symbol == "CGFloat" ? "struct" : "class")
    return "\(access)import \(kind) \(name).\(symbol)"
}
// A Kotlin Map<String, Any> exported by this framework can contain its own boxed numbers.
let kotlinNumbers = ["KotlinByte", "KotlinShort", "KotlinInt", "KotlinLong", "KotlinFloat", "KotlinDouble", "KotlinBoolean"]
let kotlinTypes = kotlinNumbers.map { "type == \(module).\($0).self" }.joined(separator: " ||\n            ")
let dependencies = [
    scopedImport(module, "Hopi"),
    scopedImport("CoreFoundation", "CGFloat"),
    scopedImport("ObjectiveC", "class_getImageName"),
] + ["NSNumber", "NSDecimalNumber", "NSNull", "NSString"].map { scopedImport("Foundation", $0) }
  + kotlinNumbers.map { scopedImport(module, $0) }
let helper = """

\(dependencies.filter { !$0.isEmpty }.joined(separator: "\n"))
nonisolated private func __hopiFoundationScalar(_ type: Any.Type) -> Swift.Bool {
    // App subclasses may run arbitrary code during conversion. Only allow Foundation's
    // own implementations. Decimal numbers also cannot be copied losslessly as doubles.
    guard !(type is Foundation.NSDecimalNumber.Type), let cls = type as? AnyClass,
          let image = ObjectiveC.class_getImageName(cls) else { return false }
    // A dynamically constructed Swift string bridged to NSString may use Swift's storage.
    return image == ObjectiveC.class_getImageName(Foundation.NSString.self) ||
           image == ObjectiveC.class_getImageName(Foundation.NSNull.self) ||
           (type is Foundation.NSString.Type && Swift.String(cString: image).hasSuffix("/libswiftCore.dylib"))
}

nonisolated private func __hopiObserveDispatch<Value>(_ name: Swift.String, _ params: [Swift.String: Value]) {
    var projected: [Swift.String: Any] = [:]
    let keys: [Swift.String] = [\(keys)]
    for key in keys {
        guard let item = params[key] else { continue }
        let value: Any = item
        // A dynamic cast to NSNumber can invoke an app-defined _bridgeToObjectiveC.
        // Check metatypes before casting. Do not bridge arbitrary values, even for selected keys.
        let type: Any.Type = Swift.type(of: value)
        let numeric = (type is Foundation.NSNumber.Type && __hopiFoundationScalar(type)) || type == Swift.Bool.self ||
            type == Swift.Int.self || type == Swift.Int8.self || type == Swift.Int16.self ||
            type == Swift.Int32.self || type == Swift.Int64.self || type == Swift.UInt.self ||
            type == Swift.UInt8.self || type == Swift.UInt16.self || type == Swift.UInt32.self ||
            type == Swift.UInt64.self || type == Swift.Float.self || type == Swift.Double.self ||
            type == CoreFoundation.CGFloat.self || \(kotlinTypes)
        if (type == Swift.String.self || (type is Foundation.NSString.Type && __hopiFoundationScalar(type))),
           let text = value as? Swift.String {
            projected[key] = text
        } else if numeric, let number = value as? Foundation.NSNumber,
                  number.objCType.pointee != Swift.Int8(Swift.UInt8(ascii: "Q")) ||
                  number.uint64Value <= Swift.UInt64(Swift.Int64.max) {
            projected[key] = number
        } else if type is Foundation.NSNull.Type && __hopiFoundationScalar(type) {
            projected[key] = value
        } else {
            // Pass an empty non-scalar instead of the app's object. The shared projection
            // omits this field and marks the event partial, including out-of-range integers.
            projected[key] = [Swift.String]()
        }
    }
    \(module).Hopi.shared.captureDispatch(name: name, params: projected)
}
#if !DEBUG
#error("Compile the original Swift dispatcher outside Debug.")
#endif

"""
let offset = body.leftBrace.endPositionBeforeTrailingTrivia.utf8Offset
var result = Data("#sourceLocation(file: \(String(reflecting: input)), line: 1)\n".utf8)
result.append(bytes.prefix(offset))
result.append(Data(" __hopiObserveDispatch(\(identifiers[0]), \(identifiers[1])); ".utf8))
result.append(bytes.dropFirst(offset))
result.append(Data(helper.utf8))
try result.write(to: URL(fileURLWithPath: output), options: .atomic)
