package dev.koga.hopi.network.internal.ktor

import dev.koga.hopi.core.model.CapturedBody
import dev.koga.hopi.network.internal.CaptureBudget
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.availableForRead
import io.ktor.utils.io.close
import io.ktor.utils.io.pool.ByteArrayPool
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** What the send hook records for a request body, and the content to send in its place. */
internal class RequestCapture(
    val body: CapturedBody?,
    val outgoing: OutgoingContent,
    val upload: PendingUpload?,
)

/** Kept out of the unmetered start queue. Only the winning terminal path takes the copy. */
internal fun interface PendingUpload {
    fun takeBody(): CapturedBody
}

private class UploadCopy(limit: Int) : PendingUpload {
    val budget = if (limit > CaptureBudget.BASE) CaptureBudget(this) else null
    lateinit var body: CapturedBody

    override fun takeBody(): CapturedBody {
        budget?.release()
        return body
    }
}

internal fun captureRequest(content: OutgoingContent, limit: Int): RequestCapture = when (content) {
    is MultiPartFormDataContent -> skippedRequest(content, SkipReason.MULTIPART)
    is OutgoingContent.ProtocolUpgrade -> skippedRequest(content, SkipReason.PROTOCOL_UPGRADE)
    is OutgoingContent.NoContent -> RequestCapture(null, content, null)
    is OutgoingContent.ByteArrayContent -> {
        val bytes = content.bytes()
        val wanted = minOf(bytes.size, limit)
        val upload = if (wanted > CaptureBudget.BASE) UploadCopy(wanted) else null
        val kept = bytes.copyOf(upload?.budget?.allow(0, wanted) ?: wanted)
        val body = CapturedBody(
            kept, bytes.size.toLong(), truncated = kept.size < bytes.size, content.contentType?.toString(), null,
        )
        if (upload == null) {
            RequestCapture(body, content, null)
        } else {
            upload.body = body
            RequestCapture(null, content, upload)
        }
    }
    is OutgoingContent.ContentWrapper -> {
        val delegate = content.delegate()
        val inner = captureRequest(delegate, limit)
        val outgoing = if (inner.outgoing === delegate) content else content.copy(inner.outgoing)
        RequestCapture(inner.body, outgoing, inner.upload)
    }
    is OutgoingContent.ReadChannelContent, is OutgoingContent.WriteChannelContent -> {
        val streamed = StreamedRequestBody(content, limit)
        RequestCapture(null, streamed, streamed)
    }
}

private fun skippedRequest(content: OutgoingContent, reason: String) = RequestCapture(
    CapturedBody.skipped(reason, content.contentType?.toString(), content.contentLength),
    content,
    null,
)

/**
 * Sends [original]'s bytes unchanged while keeping a bounded copy. Every [writeTo] reads the
 * original afresh, so a resend (redirect, retry) still sends the whole body; the copy kept is the
 * last one that reached its end.
 */
internal class StreamedRequestBody(
    private val original: OutgoingContent,
    private val limit: Int,
) : OutgoingContent.WriteChannelContent(), PendingUpload {
    private var captured: UploadCopy? = null
    private var finished = false

    override val contentType: ContentType? get() = original.contentType
    override val contentLength: Long? get() = original.contentLength
    override val status: HttpStatusCode? get() = original.status
    override val headers: Headers get() = original.headers

    override fun <T : Any> getProperty(key: AttributeKey<T>): T? = original.getProperty(key)

    override fun <T : Any> setProperty(key: AttributeKey<T>, value: T?) {
        original.setProperty(key, value)
    }

    /** The captured body once fully sent; otherwise a skipped body marked incomplete. */
    override fun takeBody(): CapturedBody {
        val copy = synchronized(this) {
            finished = true
            captured.also { captured = null }
        }
        return copy?.takeBody()
            ?: CapturedBody.skipped(SkipReason.INCOMPLETE, original.contentType?.toString(), original.contentLength)
    }

    // A retry replaces the previous copy. An early response can win while the engine is still writing.
    @Synchronized
    private fun retain(copy: UploadCopy) {
        if (finished) {
            copy.budget?.release()
        } else {
            captured?.budget?.release()
            captured = copy
        }
    }

    override suspend fun writeTo(channel: ByteWriteChannel) {
        when (original) {
            is OutgoingContent.ReadChannelContent -> pump(original.readFrom(), channel)
            is OutgoingContent.WriteChannelContent -> coroutineScope {
                val pipe = ByteChannel()
                launch {
                    try {
                        original.writeTo(pipe)
                        pipe.flushAndClose()
                    } catch (cause: Throwable) {
                        pipe.close(cause)
                        throw cause
                    }
                }
                pump(pipe, channel)
            }
            else -> error("StreamedRequestBody wraps only channel contents")
        }
    }

    private suspend fun pump(source: ByteReadChannel, wire: ByteWriteChannel) {
        val copy = UploadCopy(limit)
        try {
            val buffer = BoundedBuffer(limit, original.contentLength, copy.budget)
            forward(source, wire, buffer)
            copy.body = buffer.body(original.contentType?.toString())
            retain(copy)
        } catch (cause: Throwable) {
            copy.budget?.release()
            throw cause
        }
    }

    private suspend fun forward(source: ByteReadChannel, wire: ByteWriteChannel, buffer: BoundedBuffer) {
        val chunk = ByteArrayPool.borrow()
        try {
            while (true) {
                val read = source.readAvailable(chunk)
                if (read < 0) break
                buffer.append(chunk, 0, read)
                wire.writeFully(chunk, 0, read)
                // The engine's channel does not auto-flush: without this a slow or live body would
                // reach the network only once 1 MiB has built up.
                if (source.availableForRead == 0) wire.flush()
            }
            source.closedCause?.let { throw it }
            wire.flush()
        } finally {
            ByteArrayPool.recycle(chunk)
        }
    }
}

/** Request headers in order, plus the content's own type, length and headers as the engine sends them. */
internal fun requestHeaders(request: HttpRequestBuilder, content: OutgoingContent): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    for ((name, values) in request.headers.entries()) {
        for (value in values) out += name to value
    }
    for ((name, values) in content.headers.entries()) {
        for (value in values) out += name to value
    }
    if (content !is OutgoingContent.NoContent) {
        content.contentType?.let { type ->
            if (out.none { it.first.equals(HttpHeaders.ContentType, ignoreCase = true) }) {
                out += HttpHeaders.ContentType to type.toString()
            }
        }
        content.contentLength?.let { length ->
            if (out.none { it.first.equals(HttpHeaders.ContentLength, ignoreCase = true) }) {
                out += HttpHeaders.ContentLength to length.toString()
            }
        }
    }
    return out
}
