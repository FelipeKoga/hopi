package dev.koga.hopi.analytics.internal

internal actual fun dispatchEntries(params: Map<*, *>): Iterator<Map.Entry<*, *>> = params.entries.iterator()
