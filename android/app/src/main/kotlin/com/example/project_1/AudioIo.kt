package com.example.project_1

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.max

/** Thu âm 16 kHz mono. Cần quyền RECORD_AUDIO trước khi gọi [start]. */
class Recorder(private val onBlock: (FloatArray) -> Unit, private val onError: (String) -> Unit) {
    @Volatile private var running = false
    private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        // VOICE_RECOGNITION hạn chế bộ lọc ồn có sẵn của máy, để kết quả phản ánh đúng model.
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            max(minBytes, SAMPLE_RATE * 2),
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            error("Không mở được micro")
        }
        running = true
        worker = thread(name = "recorder") {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            try {
                record.startRecording()
                val pcm = ShortArray(BLOCK)
                while (running) {
                    val n = record.read(pcm, 0, BLOCK)
                    if (n < 0) {
                        onError("Micro bị ngắt (mã $n)")
                        break
                    }
                    if (n > 0) onBlock(FloatArray(n) { pcm[it] / 32768f })
                }
            } finally {
                record.release()
            }
        }
    }

    /** Dừng và chờ khối âm thanh cuối được giao xong. */
    fun stop() {
        running = false
        worker?.join()
        worker = null
    }

    private companion object {
        const val BLOCK = 800 // 50 ms
    }
}

/** Phát một trong nhiều bản có cùng độ dài, đổi bản ngay khi đang phát để so sánh. */
class Player(private val onPosition: (Double) -> Unit, private val onDone: () -> Unit) {
    @Volatile private var running = false
    @Volatile private var source = FloatArray(0)
    private var worker: Thread? = null

    val isPlaying get() = running

    fun select(samples: FloatArray) {
        source = samples
    }

    fun start(samples: FloatArray) {
        stop()
        source = samples
        running = true
        worker = thread(name = "player") {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build(),
                )
                .setBufferSizeInBytes(SAMPLE_RATE * 4 / 5)
                .build()
            var finished = false
            try {
                track.play()
                val total = source.size
                var at = 0
                while (running && at < total) {
                    val n = minOf(BLOCK, total - at)
                    if (track.write(source, at, n, AudioTrack.WRITE_BLOCKING) < 0) break
                    at += n
                    onPosition(at.toDouble() / total)
                }
                finished = running
                if (finished) track.stop()
            } finally {
                if (finished) Thread.sleep(200)
                track.release()
                if (running) {
                    running = false
                    onDone()
                }
            }
        }
    }

    fun stop() {
        running = false
        worker?.join()
        worker = null
    }

    private companion object {
        const val BLOCK = 1600 // 100 ms
    }
}

/** Đọc WAV PCM 16-bit mono 16 kHz, đúng định dạng của các mẫu trong assets. */
fun readWav(input: InputStream): FloatArray {
    val bytes = ByteBuffer.wrap(input.use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
    var at = 12
    while (at + 8 <= bytes.limit()) {
        val id = String(bytes.array(), at, 4, Charsets.US_ASCII)
        val size = bytes.getInt(at + 4)
        if (id == "fmt ") {
            check(bytes.getShort(at + 10).toInt() == 1 && bytes.getInt(at + 12) == SAMPLE_RATE) {
                "File WAV phải là mono 16 kHz"
            }
        }
        if (id == "data") return FloatArray(size / 2) { bytes.getShort(at + 8 + it * 2) / 32768f }
        at += 8 + size + (size and 1)
    }
    error("File WAV không có dữ liệu")
}
