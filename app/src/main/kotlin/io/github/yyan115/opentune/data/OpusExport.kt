package io.github.yyan115.opentune.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** Copies the Opus packets from WebM into an Ogg file that Android can index as audio. */
internal fun exportOpus(input: File, output: File, checkCancelled: () -> Unit) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(input.path)
        val index = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_OPUS
        }
        extractor.selectTrack(index)
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        try {
            val audio = muxer.addTrack(extractor.getTrackFormat(index))
            val buffer = ByteBuffer.allocateDirect(64 * 1024)
            val sample = MediaCodec.BufferInfo()
            muxer.start()
            while (true) {
                checkCancelled()
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                sample.set(0, size, extractor.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(audio, buffer, sample)
                if (!extractor.advance()) break
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    } finally {
        extractor.release()
    }
}
