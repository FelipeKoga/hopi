package compat.kmp

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine

fun client(engine: HttpClientEngine): HttpClient = HttpClient(engine)
