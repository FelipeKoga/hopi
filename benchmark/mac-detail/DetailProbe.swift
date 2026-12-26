@inline(never)
func twoPasses(_ data: Data) throws -> Detail {
    let type = try JSONDecoder().decode(WireType.self, from: data)
    precondition(type.type == "transaction")
    return try JSONDecoder().decode(Detail.self, from: data)
}

@inline(never)
func onePass(_ data: Data) throws -> Detail {
    guard case .found(let detail) = try JSONDecoder().decode(Session.Fetched.self, from: data)
        else { fatalError("Detail expected") }
    return detail
}

let size = 8 * 1024 * 1024
let body = String(repeating: "x", count: size)
let line = #"{"type":"transaction","id":17,"method":"GET","url":"u","state":"complete","code":200,"request":{"headers":[]},"response":{"headers":[],"body":{"encoding":"utf8","text":"\#(body)","truncated":false,"capturedBytes":\#(size)}}}"#
let data = Data(line.utf8)
let reference = try twoPasses(data)
precondition(reference.response?.body?.text == body)
let warmups = 4
let runs = 40
var samples = Array(repeating: [UInt64](), count: 3)
for i in 0..<(warmups + runs) {
    for j in i.isMultiple(of: 2) ? [0, 1, 2] : [2, 1, 0] {
        if j == 2 {
            let start = DispatchTime.now().uptimeNanoseconds
            let type = try JSONDecoder().decode(WireType.self, from: data)
            let elapsed = DispatchTime.now().uptimeNanoseconds - start
            precondition(type.type == "transaction")
            if i >= warmups { samples[j].append(elapsed) }
        } else {
            let start = DispatchTime.now().uptimeNanoseconds
            let detail = try (j == 0 ? twoPasses(data) : onePass(data))
            let elapsed = DispatchTime.now().uptimeNanoseconds - start
            precondition(detail == reference)
            if i >= warmups { samples[j].append(elapsed) }
        }
    }
}
print("body_bytes=\(size) line_bytes=\(data.count) warmups=\(warmups) runs=\(runs)")
for (name, timings) in zip(["two_passes", "one_pass", "type_only"], samples) {
    let ns = timings.sorted()
    let median = Double(ns[(runs - 1) / 2] + ns[runs / 2]) / 2_000
    let p95 = Double(ns[(runs * 95 - 1) / 100]) / 1_000
    print("\(name) p50_us=\(median) p95_us=\(p95)")
}
