import Foundation

let session = AccessibilitySession(target: Target(kind: .android, app: "fixture", device: "d", id: "id",
                                                endpoint: BridgeEndpoint(port: 1, token: "t", proof: nil)))

func bounds(_ i: Int, shift: Int = 0) -> [Int] {
    let x = (i % 32) * 32
    let y = (i / 32) * 32 + shift
    return [x, y, x + 30, y + 30]
}

for (n, m, stale) in [(100, 10, 0), (100, 10, 10), (500, 100, 0), (500, 100, 100),
                      (2_000, 1_999, 0), (2_000, 1_999, 1), (2_000, 1_999, 199), (2_000, 1_999, 1_999)] {
    let nodes = (0..<n).map { i -> [String: Any] in
        ["id": i, "parent": i == 0 ? -1 : 0, "depth": i == 0 ? 0 : 1,
         "class": i == 0 ? "android.view.View" : "android.widget.Button",
         "bounds": i == 0 ? [0, 0, 1080, 2400] : bounds(i), "flags": ["clickable"]]
    }
    let findings = (1...m).map { i -> [String: Any] in
        ["check": "touchTarget", "severity": "warning", "message": "small", "node": i,
         "class": "android.widget.Button", "bounds": bounds(i, shift: i <= stale ? 1 : 0), "path": "Button[\(i)]"]
    }
    // The viewer decodes two separate replies, so equal class names need not share storage.
    func reply(_ key: String, _ rows: [[String: Any]]) throws -> Data {
        try JSONSerialization.data(withJSONObject: ["screen": "App", "nodes": n, "truncated": false,
                                                    "ms": 1, key: rows] as [String: Any])
    }
    let audit = try JSONDecoder().decode(A11yAudit.self, from: reply("findings", findings))
    let tree = try JSONDecoder().decode(A11yTree.self, from: reply("tree", nodes))
    let expected = (1...m).map { $0 <= stale ? nil : $0 }
    var times: [Double] = []
    for i in 0..<18 {
        let start = DispatchTime.now().uptimeNanoseconds
        session.apply(audit, tree)
        let elapsed = DispatchTime.now().uptimeNanoseconds - start
        precondition(session.nodeOfFinding == expected && session.worstOfNode.count == m - stale)
        if i >= 3 { times.append(Double(elapsed) / 1e6) }
    }
    times.sort()
    print("nodes=\(n) findings=\(m) stale=\(stale)", String(format: "p50 %.5f p90 %.5f ms", times[7], times[13]))
}
