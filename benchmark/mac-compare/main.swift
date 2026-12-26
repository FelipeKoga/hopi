// From the repository root in bash or zsh, set BASE to the revision to compare against.
// d=$(mktemp -d)
// git show "${BASE}:hopi-mac/Hopi/Model/Compare.swift" > "$d/Compare.swift"
// for source in "$d/Compare.swift" hopi-mac/Hopi/Model/Compare.swift; do
//   echo "$source"
//   swiftc -O -whole-module-optimization hopi-mac/Hopi/{Bridge/Wire,UI/Format,UI/JSONHighlight}.swift \
//     "$source" benchmark/mac-compare/main.swift -o "$d/bench" && "$d/bench"
// done
import Foundation

func body(_ text: String, contentType: String = "application/json") -> WireBody {
    WireBody(encoding: "utf8", text: text, data: nil, truncated: false, capturedBytes: Int64(text.utf8.count),
             totalBytes: nil, contentType: contentType, skippedReason: nil)
}

func measure(_ label: String, _ a: WireBody, _ b: WireBody, equal: Bool = false) {
    var times: [Double] = []
    for i in -3..<15 {
        let start = DispatchTime.now().uptimeNanoseconds
        let result = Compare.body(a, b).result
        let elapsed = DispatchTime.now().uptimeNanoseconds - start
        switch result {
        case .identical: precondition(equal)
        case .diff(let lines): precondition(!equal && !lines.isEmpty)
        default: fatalError("Unexpected comparison result")
        }
        if i >= 0 { times.append(Double(elapsed) / 1_000_000) }
    }
    times.sort()
    print(a.capturedBytes, label, String(format: "p50 %.5f ms, p90 %.5f ms",
                                       times[times.count / 2], times[times.count * 9 / 10]))
}

for count in [100, 1_000, 12_000] {
    func records(changeAt: Int? = nil) -> String {
        let items = (0..<count).map { i in
            let price = i == changeAt ? 12346 : 12345
            return #"{"id":\#(i),"name":"Item \#(i)","enabled":true,"price":\#(price)}"#
        }
        return "[" + items.joined(separator: ",") + "]"
    }
    let text = records()
    let a = body(text)
    // Allocate an independent copy outside the timed section.
    measure("equal", a, body(String(decoding: Array(text.utf8), as: UTF8.self)), equal: true)
    measure("first record", a, body(records(changeAt: 0)))
    measure("last record", a, body(records(changeAt: count - 1)))
    // Change every character in a single JSON string to keep the line diff bounded.
    let size = text.utf8.count - 2
    measure("different strings", body("\"" + String(repeating: "a", count: size) + "\""),
            body("\"" + String(repeating: "b", count: size) + "\""))
    // Plain text already skipped JSON formatting before the fast path.
    let plain = String(repeating: "x", count: text.utf8.count)
    let left = body(plain, contentType: "text/plain")
    measure("plain equal", left, body(String(decoding: Array(plain.utf8), as: UTF8.self),
                                      contentType: "text/plain"), equal: true)
    measure("plain last byte", left, body(plain.dropLast() + "y", contentType: "text/plain"))
}
