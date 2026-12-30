package com.example.project_1.audio

import com.example.project_1.separation.AudioConvert
import com.example.project_1.separation.SAMPLE_RATE
import com.example.project_1.separation.SampleFifo

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.nio.ByteOrder

/**
 * Đọc một file âm thanh người dùng chọn (WAV, MP3, M4A/AAC, OGG, FLAC... tùy máy hỗ trợ) bằng bộ giải mã
 * của Android, rồi đổi về một kênh 16 kHz. Chỉ đọc tối đa [maxSeconds] giây đầu. Không sửa file gốc.
 */
object AudioFileDecoder {
    class Decoded(
        val samples: FloatArray,
        val sourceRate: Int,
        val channels: Int,
        /** Đã cắt bớt vì file dài hơn giới hạn. */
        val truncated: Boolean,
    ) {
        val seconds get() = samples.size.toDouble() / SAMPLE_RATE
    }

    fun displayName(context: Context, uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "tệp âm thanh"

    fun decode(context: Context, uri: Uri, maxSeconds: Int): Decoded {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("Tệp này không có âm thanh")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            val decoder = MediaCodec.createDecoderByType(mime).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()

            val pcm = SampleFifo(1 shl 16)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var truncated = false
            while (true) {
                if (!inputDone) {
                    val i = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (i >= 0) {
                        val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = decoder.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    val buffer = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    buffer.position(info.offset).limit(info.offset + info.size)
                    val block = if (floatPcm) {
                        FloatArray(info.size / 4).also { buffer.asFloatBuffer().get(it) }
                    } else {
                        val s = buffer.asShortBuffer()
                        FloatArray(info.size / 2) { s.get(it) / 32768f }
                    }
                    decoder.releaseOutputBuffer(o, false)
                    pcm.append(block)
                    if (pcm.size >= maxSeconds.toLong() * rate * channels) {
                        truncated = !(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                        break
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            val limit = minOf(pcm.size.toLong(), maxSeconds.toLong() * rate * channels).toInt()
            val interleaved = pcm.take(limit - limit % channels)
            return Decoded(AudioConvert.toAppFormat(interleaved, channels, rate), rate, channels, truncated)
        } finally {
            codec?.runCatching { stop() }
            codec?.release()
            extractor.release()
        }
    }

    private const val TIMEOUT_US = 10_000L
}
