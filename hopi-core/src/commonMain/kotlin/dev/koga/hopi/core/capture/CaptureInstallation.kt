package dev.koga.hopi.core.capture

import dev.koga.hopi.api.HopiInternalApi
import dev.koga.hopi.core.bridge.AgentBridgeHook
import dev.koga.hopi.core.json.JsonWriter
import dev.koga.hopi.core.log.applyBeforeProcessDeath
import dev.koga.hopi.core.log.emitPlatformLogLine
import dev.koga.hopi.core.log.launchSummaryLogSink
import dev.koga.hopi.core.redact.Redactor
import dev.koga.hopi.core.store.HopiStore
import kotlin.concurrent.atomics.AtomicBoolean

/**
 * What every recorder does once when it is installed, so the store semantics are the same whichever
 * installs first: the Ktor plugin's recorder at each client's install (the start's settings first,
 * then the client's), Android capture at its first recorded request, URLSession capture at start,
 * and the start sequence itself with `agentBridge`. The first installation sets the caps (unless
 * the start preset them), redaction is the union, the summary log sink and the agent bridge start
 * once per process, for the default store only.
 */
@HopiInternalApi
public object CaptureInstallation {
    /** The store a recorder writes to and its effective per-body cap. */
    public class Installed(public val store: HopiStore, public val maxBodyBytes: Int)

    public fun install(
        maxEntries: Int,
        maxTotalBytes: Long,
        maxBodyBytes: Long,
        redactedHeaders: List<String>,
        redactedQueryParameters: List<String>,
        redactionDisabled: Boolean,
        summaryLog: Boolean,
        agentBridge: Boolean,
        injectedStore: HopiStore? = null,
    ): Installed {
        invalidCaps(maxEntries, maxTotalBytes, maxBodyBytes)?.let { throw IllegalArgumentException(it) }
        val store = injectedStore ?: HopiStore.configureDefault(maxEntries, maxTotalBytes)
        val policy = Redactor.create(extraHeaders = redactedHeaders, queryParameters = redactedQueryParameters)
        if (redactionDisabled) store.includeEditCredentials(policy)
        store.includeRedaction(if (redactionDisabled) Redactor.Disabled else policy)
        if (summaryLog && !store.redactor.enabled) announceRedactionDisabled()
        if (injectedStore == null) {
            if (summaryLog) startProcessSummarySink(store)
            if (agentBridge) AgentBridgeHook.requestStart(store)
        }
        val cap = minOf(maxBodyBytes, store.baseMaxTotalBytes / 2).toInt()
        FullBodies.installed(cap)
        return Installed(store, cap)
    }

    /** Why these caps would make [install] throw, or null when they are valid. */
    public fun invalidCaps(maxEntries: Int, maxTotalBytes: Long, maxBodyBytes: Long): String? = when {
        maxEntries <= 0 -> "maxEntries must be positive"
        maxTotalBytes <= 0 -> "maxTotalBytes must be positive"
        maxBodyBytes !in 0..Int.MAX_VALUE -> "maxBodyBytes must be in 0..${Int.MAX_VALUE}"
        else -> null
    }

    private val summarySinkStarted = AtomicBoolean(false)
    private val redactionNoticeEmitted = AtomicBoolean(false)

    private fun announceRedactionDisabled() {
        if (redactionNoticeEmitted.compareAndSet(false, true)) emitPlatformLogLine(redactionDisabledNotice())
    }

    private fun startProcessSummarySink(store: HopiStore) {
        if (summarySinkStarted.compareAndSet(false, true)) {
            launchSummaryLogSink(store)
            applyBeforeProcessDeath(store)
        }
    }

    private fun redactionDisabledNotice(): String = JsonWriter().beginObject()
        .field("hopi", 1)
        .field("notice", "redaction disabled by unsafeDisableRedaction()")
        .endObject()
        .toString()
}
