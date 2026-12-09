// viewer-ax: drive the Hopi macOS viewer through the Accessibility API.
// Built and cached by the `viewer-ax` wrapper script; see `viewer-ax --help`.
import ApplicationServices
import AppKit
import Foundation

let usage = """
usage: viewer-ax <command> [options]

commands:
  tree                     print the front window's accessibility tree, one line per element
  press <id|label>         AXPress the element (mouse click at its centre if it has no press action)
  click <id|label>         real mouse click at the element's centre; --cmd --shift --right
  row <n>                  mouse click on row n (from 1) of the requests table; --cmd --shift --right
  key <key>                send a key to the viewer; --cmd --shift --opt --ctrl
                           (up down left right tab escape return space delete a-z 0-9 ...)
  wait <id|label>          wait for the element to exist (--timeout s, default 10)

options:
  --app <name|pid>         target process (default: Hopi)
  --timeout <s>            for wait
  --cmd --shift --opt --ctrl --right   modifiers / right button

An <id|label> matches the accessibility identifier first, then the title, description or value
(exact), then a case-insensitive substring. No match or several matches exit with 1 and list them.
Exit codes: 0 ok, 1 not found / ambiguous / timeout, 2 usage, 3 no Accessibility permission.
"""

func die(_ msg: String, _ code: Int32 = 1) -> Never {
    FileHandle.standardError.write(Data((msg + "\n").utf8))
    exit(code)
}

// MARK: arguments

var args = Array(CommandLine.arguments.dropFirst())
var flags = Set<String>()
var appArg = "Hopi"
var timeout = 10.0
var positional: [String] = []
var i = 0
while i < args.count {
    let a = args[i]
    switch a {
    case "--app":
        i += 1; guard i < args.count else { die("--app needs a value", 2) }; appArg = args[i]
    case "--timeout":
        i += 1; guard i < args.count, let t = Double(args[i]) else { die("--timeout needs a number of seconds", 2) }
        timeout = t
    case "--cmd", "--shift", "--opt", "--ctrl", "--right": flags.insert(a)
    case "-h", "--help", "help": print(usage); exit(0)
    default:
        if a.hasPrefix("--") { die("unknown option \(a)\n\n" + usage, 2) }
        positional.append(a)
    }
    i += 1
}
guard let command = positional.first else { print(usage); exit(2) }
let operands = Array(positional.dropFirst())

// MARK: AX helpers

func attr(_ e: AXUIElement, _ n: String) -> AnyObject? {
    var v: AnyObject?
    return AXUIElementCopyAttributeValue(e, n as CFString, &v) == .success ? v : nil
}
func str(_ e: AXUIElement, _ n: String) -> String? {
    guard let v = attr(e, n) else { return nil }
    if let s = v as? String { return s.isEmpty ? nil : s }
    if let n = v as? NSNumber { return n.stringValue }
    return nil
}
func bool(_ e: AXUIElement, _ n: String) -> Bool? { (attr(e, n) as? NSNumber)?.boolValue }
func children(_ e: AXUIElement) -> [AXUIElement] { (attr(e, "AXChildren") as? [AXUIElement]) ?? [] }
func frame(_ e: AXUIElement) -> CGRect? {
    guard let p = attr(e, "AXPosition"), let s = attr(e, "AXSize") else { return nil }
    var pt = CGPoint.zero, sz = CGSize.zero
    guard AXValueGetValue(p as! AXValue, .cgPoint, &pt), AXValueGetValue(s as! AXValue, .cgSize, &sz) else { return nil }
    return CGRect(origin: pt, size: sz)
}

// MARK: permission and process

guard AXIsProcessTrusted() else {
    die("""
    viewer-ax: no Accessibility permission for this process.
    Grant it to the app that runs this command (Terminal, iTerm, your editor, the agent host) in
    System Settings > Privacy & Security > Accessibility, then run the command again.
    """, 3)
}

func findApp() -> NSRunningApplication {
    let running = NSWorkspace.shared.runningApplications
    if let pid = pid_t(appArg) {
        guard let a = running.first(where: { $0.processIdentifier == pid }) else { die("viewer-ax: no process with pid \(pid)") }
        return a
    }
    let matches = running.filter { $0.localizedName == appArg || $0.bundleIdentifier == appArg || $0.executableURL?.lastPathComponent == appArg }
    guard let a = matches.first else { die("viewer-ax: \(appArg) is not running (open the viewer first, or pass --app <name|pid>)") }
    return a
}

let target = findApp()
let axApp = AXUIElementCreateApplication(target.processIdentifier)
AXUIElementSetMessagingTimeout(axApp, 3)

func frontWindow() -> AXUIElement? {
    for n in ["AXFocusedWindow", "AXMainWindow"] { if let w = attr(axApp, n) { return (w as! AXUIElement) } }
    return ((attr(axApp, "AXWindows") as? [AXUIElement]) ?? []).first
}
/// The front window, plus any open context menu (an app-level child that is not a window).
func currentRoots() -> [AXUIElement]? {
    guard let w = frontWindow() else { return nil }
    let menus = children(axApp).filter { str($0, "AXRole") != "AXWindow" }
    return [w] + menus
}
func requireRoots() -> [AXUIElement] {
    let end = Date().addingTimeInterval(2)
    repeat {
        if let r = currentRoots() { return r }
        usleep(200_000)
    } while Date() < end
    die("viewer-ax: \(appArg) has no window (is the viewer open?)")
}
func collectAll(_ roots: [AXUIElement]) -> [Node] { roots.flatMap { collect($0) } }

// MARK: tree

let batchNames = ["AXRole", "AXIdentifier", "AXTitle", "AXDescription", "AXValue", "AXSelected", "AXEnabled", "AXChildren"] as CFArray

struct Node {
    let el: AXUIElement
    let depth: Int
    let role: String
    let id: String?
    let title: String?
    let desc: String?
    let value: String?
    let selected: Bool?
    let enabled: Bool?
}

func fetch(_ e: AXUIElement, _ depth: Int) -> (Node, [AXUIElement]) {
    var out: CFArray?
    var vals = [Any?](repeating: nil, count: 8)
    if AXUIElementCopyMultipleAttributeValues(e, batchNames, AXCopyMultipleAttributeOptions(rawValue: 0), &out) == .success,
       let arr = out as? [Any] {
        for (k, v) in arr.enumerated() where k < 8 {
            if CFGetTypeID(v as CFTypeRef) == AXValueGetTypeID() { continue } // AXError placeholder
            vals[k] = v
        }
    }
    func s(_ k: Int) -> String? {
        if let x = vals[k] as? String { return x.isEmpty ? nil : x }
        if let x = vals[k] as? NSNumber { return x.stringValue }
        return nil
    }
    let n = Node(el: e, depth: depth, role: s(0) ?? "?", id: s(1), title: s(2), desc: s(3), value: s(4),
                 selected: (vals[5] as? NSNumber)?.boolValue, enabled: (vals[6] as? NSNumber)?.boolValue)
    return (n, (vals[7] as? [AXUIElement]) ?? [])
}

/// Depth-first, document order.
func collect(_ root: AXUIElement) -> [Node] {
    var out: [Node] = []
    func walk(_ e: AXUIElement, _ d: Int) {
        if d > 60 { return }
        let (n, kids) = fetch(e, d)
        out.append(n)
        for k in kids { walk(k, d + 1) }
    }
    walk(root, 0)
    return out
}

func label(_ n: Node) -> String? { n.title ?? n.desc ?? n.value }

func describe(_ n: Node) -> String {
    var parts = [n.role]
    if let v = n.id { parts.append("id=\(v)") }
    if let v = n.title { parts.append("title=\(quote(v))") }
    if let v = n.desc { parts.append("desc=\(quote(v))") }
    if let v = n.value { parts.append("value=\(quote(v))") }
    if n.selected == true { parts.append("selected") }
    if n.enabled == false { parts.append("disabled") }
    return parts.joined(separator: " ")
}
func quote(_ s: String) -> String {
    let t = s.replacingOccurrences(of: "\n", with: "⏎")
    return "\"" + (t.count > 160 ? String(t.prefix(160)) + "…" : t) + "\""
}

func matches(_ nodes: [Node], _ q: String) -> [Node] {
    let byId = nodes.filter { $0.id == q }
    if !byId.isEmpty { return byId }
    let exact = nodes.filter { [$0.title, $0.desc, $0.value].contains(q) }
    if !exact.isEmpty { return exact }
    let lq = q.lowercased()
    return nodes.filter { n in
        ([n.id, n.title, n.desc, n.value].compactMap { $0 }).contains { $0.lowercased().contains(lq) }
    }
}

func resolve(_ q: String, _ nodes: [Node]) -> Node {
    let m = matches(nodes, q)
    if m.isEmpty { die("viewer-ax: no element matches \"\(q)\"") }
    if m.count > 1 {
        // A button and its label text often match together; prefer actionable elements when that disambiguates.
        let pressable = m.filter { n in
            var names: CFArray?
            AXUIElementCopyActionNames(n.el, &names)
            return ((names as? [String]) ?? []).contains("AXPress")
        }
        if pressable.count == 1 { return pressable[0] }
        var msg = "viewer-ax: \(m.count) elements match \"\(q)\":\n"
        for n in m.prefix(20) {
            let at = frame(n.el).map { " at (\(Int($0.midX)),\(Int($0.midY)))" } ?? ""
            msg += "  " + describe(n) + at + "\n"
        }
        if m.count > 20 { msg += "  … and \(m.count - 20) more\n" }
        die(msg + "use an identifier (see `viewer-ax tree`) to pick one")
    }
    return m[0]
}

// MARK: events

func activate() {
    target.activate(options: [.activateAllWindows])
    let end = Date().addingTimeInterval(3)
    while Date() < end {
        if NSWorkspace.shared.frontmostApplication?.processIdentifier == target.processIdentifier { break }
        usleep(50_000)
    }
    usleep(150_000)
}

func modFlags() -> CGEventFlags {
    var f: CGEventFlags = []
    if flags.contains("--cmd") { f.insert(.maskCommand) }
    if flags.contains("--shift") { f.insert(.maskShift) }
    if flags.contains("--opt") { f.insert(.maskAlternate) }
    if flags.contains("--ctrl") { f.insert(.maskControl) }
    return f
}

func mouseClick(at pt: CGPoint) {
    let right = flags.contains("--right")
    let f = modFlags()
    activate()
    CGEvent(mouseEventSource: nil, mouseType: .mouseMoved, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
    usleep(120_000)
    let down = CGEvent(mouseEventSource: nil, mouseType: right ? .rightMouseDown : .leftMouseDown, mouseCursorPosition: pt, mouseButton: right ? .right : .left)!
    let up = CGEvent(mouseEventSource: nil, mouseType: right ? .rightMouseUp : .leftMouseUp, mouseCursorPosition: pt, mouseButton: right ? .right : .left)!
    for e in [down, up] { e.setIntegerValueField(.mouseEventClickState, value: 1); e.flags = f }
    down.post(tap: .cghidEventTap)
    usleep(60_000)
    up.post(tap: .cghidEventTap)
    usleep(500_000)
}

func scrollIntoView(_ e: AXUIElement) {
    AXUIElementPerformAction(e, "AXScrollToVisible" as CFString)
    usleep(100_000)
}

func center(_ e: AXUIElement, xInset: CGFloat? = nil) -> CGPoint {
    guard let r = frame(e), r.width > 0, r.height > 0 else { die("viewer-ax: element has no on-screen frame") }
    return CGPoint(x: xInset.map { r.minX + min($0, r.width / 2) } ?? r.midX, y: r.midY)
}

let keyCodes: [String: CGKeyCode] = [
    "a": 0, "s": 1, "d": 2, "f": 3, "h": 4, "g": 5, "z": 6, "x": 7, "c": 8, "v": 9, "b": 11, "q": 12, "w": 13,
    "e": 14, "r": 15, "y": 16, "t": 17, "1": 18, "2": 19, "3": 20, "4": 21, "6": 22, "5": 23, "=": 24, "9": 25,
    "7": 26, "-": 27, "8": 28, "0": 29, "]": 30, "o": 31, "u": 32, "[": 33, "i": 34, "p": 35, "l": 37, "j": 38,
    "'": 39, "k": 40, ";": 41, "\\": 42, ",": 43, "/": 44, "n": 45, "m": 46, ".": 47, "`": 50,
    "return": 36, "enter": 36, "tab": 48, "space": 49, "delete": 51, "backspace": 51, "escape": 53, "esc": 53,
    "forwarddelete": 117, "home": 115, "end": 119, "pageup": 116, "pagedown": 121,
    "left": 123, "right": 124, "down": 125, "up": 126,
]

// MARK: commands

func requireOperand(_ what: String) -> String {
    guard let o = operands.first else { die("viewer-ax \(command): missing \(what)\n\n" + usage, 2) }
    return o
}

switch command {
case "tree":
    let nodes = collectAll(requireRoots())
    for n in nodes { print(String(repeating: "  ", count: n.depth) + describe(n)) }

case "press":
    let q = requireOperand("<id|label>")
    let n = resolve(q, collectAll(requireRoots()))
    var names: CFArray?
    AXUIElementCopyActionNames(n.el, &names)
    if ((names as? [String]) ?? []).contains("AXPress") {
        let r = AXUIElementPerformAction(n.el, "AXPress" as CFString)
        guard r == .success else { die("viewer-ax: AXPress failed on \(describe(n)) (AXError \(r.rawValue))") }
        print("pressed " + describe(n))
    } else {
        scrollIntoView(n.el)
        mouseClick(at: center(n.el))
        print("clicked (no AXPress) " + describe(n))
    }

case "click":
    let q = requireOperand("<id|label>")
    let n = resolve(q, collectAll(requireRoots()))
    scrollIntoView(n.el)
    mouseClick(at: center(n.el))
    print("clicked " + describe(n))

case "row":
    guard let k = operands.first.flatMap({ Int($0) }), k >= 1 else { die("viewer-ax row: needs a row number from 1", 2) }
    let nodes = collectAll(requireRoots())
    // The requests table is the table-like element with the most rows.
    var best: [Node] = []
    var idx = 0
    while idx < nodes.count {
        let n = nodes[idx]
        if ["AXTable", "AXOutline", "AXList"].contains(n.role) {
            var rows: [Node] = []
            var j = idx + 1
            while j < nodes.count, nodes[j].depth > n.depth {
                if nodes[j].role == "AXRow" && nodes[j].depth == n.depth + 1 { rows.append(nodes[j]) }
                j += 1
            }
            if rows.count > best.count { best = rows }
        }
        idx += 1
    }
    guard !best.isEmpty else { die("viewer-ax: no table rows on screen (is a request list showing, and an app connected?)") }
    guard k <= best.count else { die("viewer-ax: row \(k) out of range, the table has \(best.count) rows") }
    let row = best[k - 1]
    scrollIntoView(row.el)
    mouseClick(at: center(row.el, xInset: 120))
    print("clicked row \(k) of \(best.count)")

case "key":
    let name = requireOperand("<key>").lowercased()
    guard let code = keyCodes[name] else { die("viewer-ax key: unknown key \"\(name)\"", 2) }
    activate()
    let f = modFlags()
    let d = CGEvent(keyboardEventSource: nil, virtualKey: code, keyDown: true)!
    let u = CGEvent(keyboardEventSource: nil, virtualKey: code, keyDown: false)!
    d.flags = f; u.flags = f
    d.post(tap: .cghidEventTap)
    usleep(50_000)
    u.post(tap: .cghidEventTap)
    usleep(300_000)
    print("key \(name)")

case "wait":
    let q = requireOperand("<id|label>")
    let end = Date().addingTimeInterval(timeout)
    repeat {
        if let r = currentRoots() {
            let m = matches(collectAll(r), q)
            if let n = m.first { print("found " + describe(n) + (m.count > 1 ? " (+\(m.count - 1) more)" : "")); exit(0) }
        }
        usleep(250_000)
    } while Date() < end
    die("viewer-ax: timed out after \(timeout)s waiting for \"\(q)\"")

default:
    die("viewer-ax: unknown command \"\(command)\"\n\n" + usage, 2)
}
