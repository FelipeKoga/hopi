import FirebaseAnalytics
import ProbeShared
import SwiftUI

@main
struct AnalyticsProbe: App {
    init() {
        #if DEBUG
        Hopi.shared.start()
        #endif
        let params: [String: Any] = [
            "currency": "BRL", "value": 42, "token": "synthetic_secret",
            "items": [["item_id": "item_1"]]
        ]
        Analytics.logEvent("checkout_started", parameters: params)
        Analytics.logEvent("checkout_finished", parameters: nil)
        precondition(params["token"] as? String == "synthetic_secret")
    }

    var body: some Scene {
        WindowGroup {
            Text(ProbeKt.screenName() + " · Two calls to Firebase Analytics")
        }
    }
}
