package dev.example.flow

import dev.koga.hopi.analytics.HopiAnalytics

/** Compiled into the Android Debug app and the iOS Debug framework only. */
internal fun debugCheckout(): Checkout = Checkout().apply {
    if (HopiAnalytics.isActive) {
        addDestination(HopiAnalytics.destination("value", "currency", "token", "internalId", "X-Api-Key", "clientRef"))
    }
}
