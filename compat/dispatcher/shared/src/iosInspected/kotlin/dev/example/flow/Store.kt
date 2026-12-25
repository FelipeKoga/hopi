package dev.example.flow

import dev.koga.hopi.setup.Hopi

fun createCheckout(): Checkout {
    Hopi.start()
    return debugCheckout()
}
