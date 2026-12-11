package dev.koga.hopi.sample

import java.io.File

/** The first field of the thread's `schedstat`: its time on a CPU. */
internal actual fun benchThreadCpuNs(name: String): Long {
    val tasks = File("/proc/self/task").listFiles() ?: return -1
    val task = tasks.firstOrNull { runCatching { File(it, "comm").readText().trim() }.getOrNull() == name } ?: return -1
    return runCatching { File(task, "schedstat").readText().trim().substringBefore(' ').toLong() }.getOrDefault(-1)
}
