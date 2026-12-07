package io.github.yyan115.opentune.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.EOFException

/** Some YouTube media URLs accept only byte ranges that specify both endpoints. */
@UnstableApi
internal class BoundedRangeSource(private val upstream: DataSource) : DataSource {
    private lateinit var request: DataSpec
    private var offset = 0L
    private var remaining = C.LENGTH_UNSET.toLong()
    private var chunkRemaining = 0L
    private var open = false

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun open(dataSpec: DataSpec): Long {
        request = dataSpec
        offset = 0
        remaining = dataSpec.length
        openChunk()
        return remaining
    }

    private fun openChunk() {
        val length = if (remaining == C.LENGTH_UNSET.toLong()) CHUNK_BYTES else minOf(CHUNK_BYTES, remaining)
        open = true
        val reported = upstream.open(request.subrange(offset, length))
        val contentRange = upstream.responseHeaders.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
            ?.value?.firstOrNull()
        val total = contentRange?.substringAfterLast('/')?.toLongOrNull()
        if (total != null) {
            val available = (total - request.position - offset).coerceAtLeast(0)
            remaining = if (remaining == C.LENGTH_UNSET.toLong()) available else minOf(remaining, available)
        }
        chunkRemaining = if (reported == C.LENGTH_UNSET.toLong()) length else minOf(length, reported)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (chunkRemaining == 0L) {
            close()
            openChunk()
            if (remaining == 0L || chunkRemaining == 0L) return C.RESULT_END_OF_INPUT
        }
        val count = upstream.read(buffer, offset, minOf(length.toLong(), chunkRemaining).toInt())
        if (count == C.RESULT_END_OF_INPUT) {
            if (remaining > 0) throw EOFException("YouTube media ended before the requested range.")
            return count
        }
        this.offset += count
        chunkRemaining -= count
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= count
        return count
    }

    override fun close() {
        if (open) {
            open = false
            upstream.close()
        }
    }

    private companion object {
        const val CHUNK_BYTES = 512L * 1024
    }
}
