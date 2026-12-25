import SwiftUI
import CheckoutKit

@main
struct CheckoutProbe: App {
    let text: String

    init() {
        text = "Kotlin · " + StoreKt.createCheckout().exercise()
    }

    var body: some Scene {
        WindowGroup { Text(text) }
    }
}
