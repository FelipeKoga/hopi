import SwiftUI
import CheckoutKit

@main
struct CheckoutProbe: App {
    let text: String

    init() {
        #if DEBUG && !NO_HOPI
        Hopi.shared.start()
        #endif
        #if NATIVE
        text = "Swift · " + NativeCheckout().exercise()
        #else
        text = "Kotlin · " + Checkout().exercise()
        #endif
    }

    var body: some Scene {
        WindowGroup { Text(text) }
    }
}
