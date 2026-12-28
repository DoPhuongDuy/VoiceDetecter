package com.example.project_1.audio

import com.example.project_1.separation.SAMPLE_RATE

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.max

/** Thu âm 16 kHz mono. Cần quyền RECORD_AUDIO trước khi gọi [start]. */
class Recorder(private val onBlock: (FloatArray) -> Unit, private val onError: (String) -> Unit) {
    @Volatile private var running = false
    private var worker: Thread? = null

    /** Mã phiên âm thanh của AudioRecord đang chạy, để phân biệt với ứng dụng khác. */
    @Volatile var sessionId: Int? = null
        private set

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
        sessionId = record.audioSessionId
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
        sessionId = null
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

/**
 * Phát từng đoạn ngay khi vừa tách xong.
 *
 * Với [headphonesOnly], tự im khi âm thanh ra loa ngoài để tiếng không dội ngược vào micro.
 */
class LivePlayer(private val headphonesOnly: Boolean) {
    private class Chunk(val samples: FloatArray, val end: Long)

    private val queue = LinkedBlockingQueue<Chunk>()
    @Volatile private var running = true

    /** Vị trí (tính theo mẫu đầu vào) của âm thanh đang ra tai người nghe. */
    @Volatile var heard = 0L
        private set

    @Volatile var audible = false
        private set

    private val worker = thread(name = "live-player") {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val minBytes = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT,
        )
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
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(max(minBytes, SAMPLE_RATE / 10 * 4))
            .build()
        try {
            track.play()
            var written = 0L
            while (running) {
                val chunk = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                // Bị dồn thì bỏ bớt phần nghe trực tiếp; bản lưu trong Kết quả vẫn đủ.
                if (queue.size > MAX_QUEUED) continue
                val speaker = track.routedDevice?.type in SPEAKERS
                audible = !(headphonesOnly && speaker)
                if (!audible) chunk.samples.fill(0f)
                track.write(chunk.samples, 0, chunk.samples.size, AudioTrack.WRITE_BLOCKING)
                written += chunk.samples.size
                val played = track.playbackHeadPosition.toLong() and 0xffffffffL
                heard = chunk.end - (written - played)
            }
        } finally {
            audible = false
            track.release()
        }
    }

    fun play(samples: FloatArray, end: Long) {
        if (samples.isNotEmpty()) queue.put(Chunk(samples.copyOf(), end))
    }

    fun stop() {
        running = false
        worker.join()
    }

    companion object {
        private const val MAX_QUEUED = 3
        private val SPEAKERS = setOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
        )
        private val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )

        fun hasHeadphones(context: Context): Boolean =
            context.getSystemService(AudioManager::class.java)
                .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .any { it.type in HEADPHONES }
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

/** Ghi WAV PCM 16-bit mono 16 kHz (để lưu mẫu đăng ký và phiên test). */
fun writeWav(file: java.io.File, samples: FloatArray) {
    val out = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    out.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVE".toByteArray())
        .put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        .put("data".toByteArray()).putInt(samples.size * 2)
    for (v in samples) out.putShort((v * 32767f).toInt().coerceIn(-32768, 32767).toShort())
    file.parentFile?.mkdirs()
    file.writeBytes(out.array())
}
