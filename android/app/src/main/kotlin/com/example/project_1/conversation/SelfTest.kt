package com.example.project_1.conversation

import com.example.project_1.MainActivity
import com.example.project_1.R
import com.example.project_1.VoiceEngine
import com.example.project_1.audio.readWav
import com.example.project_1.models.ModelStore
import com.example.project_1.separation.SAMPLE_RATE

import android.content.Context
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.BlockingQueue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Đọc WAV PCM 16-bit với tần số bất kỳ, trộn về mono và đổi sang 16 kHz. */
fun readAnyWav(data: ByteArray): FloatArray {
    val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    var rate = SAMPLE_RATE
    var channels = 1
    var at = 12
    while (at + 8 <= bytes.limit()) {
        val id = String(data, at, 4, Charsets.US_ASCII)
        val size = bytes.getInt(at + 4)
        if (id == "fmt ") {
            channels = bytes.getShort(at + 10).toInt()
            rate = bytes.getInt(at + 12)
            check(bytes.getShort(at + 22).toInt() == 16) { "Chỉ hỗ trợ WAV 16-bit" }
        }
        if (id == "data") {
            val n = min(size, data.size - at - 8) / 2 / channels
            val mono = FloatArray(n) { i ->
                var sum = 0f
                for (c in 0 until channels) sum += bytes.getShort(at + 8 + (i * channels + c) * 2)
                sum / channels / 32768f
            }
            return resample(mono, rate, SAMPLE_RATE)
        }
        at += 8 + size + (size and 1)
    }
    error("File WAV không có dữ liệu")
}

/** Đổi tần số lấy mẫu bằng sinc có cửa sổ Hann (đủ tốt cho giọng nói). */
fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
    if (from == to) return x
    val ratio = to.toDouble() / from
    val cutoff = min(1.0, ratio) * 0.92
    val half = 16
    val out = FloatArray((x.size * ratio).toInt())
    for (i in out.indices) {
        val t = i / ratio
        val center = floor(t).toInt()
        var acc = 0.0
        for (k in center - half + 1..center + half) {
            if (k < 0 || k >= x.size) continue
            val d = t - k
            val sinc = if (d == 0.0) 1.0 else sin(PI * cutoff * d) / (PI * cutoff * d)
            val window = 0.5 + 0.5 * cos(PI * d / half)
            acc += x[k] * cutoff * sinc * window
        }
        out[i] = acc.toFloat()
    }
    return out
}

/**
 * Tự kiểm tra trò chuyện mà không cần micro: máy tự đọc các câu tiếng Việt,
 * trộn với tiếng một người khác, rồi đưa vào đúng đường xử lý trò chuyện theo thời gian thực.
 */
class SelfTest(private val context: Context, private val script: List<String> = SCRIPT) {
    private val others = readWav(context.assets.open("demo/others.wav"))
    private var noiseAt = 0
    private var started = 0L
    private var fed = 0L

    @Volatile var cancelled = false

    lateinit var lines: List<FloatArray>
        private set
    lateinit var enrollment: FloatArray
        private set

    val lineCount get() = script.size

    /** Tổng hợp giọng đọc mẫu và các câu thử. */
    fun prepare(onWarning: (String) -> Unit) {
        val dir = File(context.cacheDir, "selftest").apply { mkdirs() }
        val speaker = Speaker(context, onWarning)
        try {
            val file = File(dir, "line.wav")
            enrollment = normalize(speaker.synthesize(ENROLL_TEXT, file))
            lines = script.map { normalize(speaker.synthesize(it, file)) }
        } finally {
            speaker.shutdown()
            dir.deleteRecursively()
        }
    }

    private fun normalize(x: FloatArray): FloatArray {
        val peak = max(x.maxOfOrNull { kotlin.math.abs(it) } ?: 0f, 1e-4f)
        return FloatArray(x.size) { x[it] * 0.6f / peak }
    }

    /** Đưa một khối vào hàng đợi đúng nhịp thời gian thực, luôn có tiếng người khác nói. */
    private var listening: () -> Boolean = { true }

    /** Dời mốc thời gian khi micro tắt, để lúc bật lại không dồn âm thanh. */
    private fun idle() {
        val t = System.nanoTime()
        Thread.sleep(20)
        started += System.nanoTime() - t
    }

    private fun push(blocks: BlockingQueue<FloatArray>, speech: FloatArray?, from: Int) {
        if (!listening()) {
            // Micro đang tắt: âm thanh lúc này không được ghi (giống app thật).
            fed += BLOCK
            val due = started + fed * 1_000_000_000L / SAMPLE_RATE
            Thread.sleep(max(0L, (due - System.nanoTime()) / 1_000_000))
            return
        }
        val block = FloatArray(BLOCK) { i ->
            val noise = others[(noiseAt + i) % others.size] * NOISE_GAIN
            val voice = if (speech != null && from + i < speech.size) speech[from + i] else 0f
            voice + noise
        }
        noiseAt = (noiseAt + BLOCK) % others.size
        fed += BLOCK
        val due = started + fed * 1_000_000_000L / SAMPLE_RATE
        Thread.sleep(max(0L, (due - System.nanoTime()) / 1_000_000))
        blocks.put(block)
    }

    private fun noise(blocks: BlockingQueue<FloatArray>, ms: Int) {
        repeat(ms * SAMPLE_RATE / 1000 / BLOCK) { if (!cancelled) push(blocks, null, 0) }
    }

    /** Chờ app xử lý xong câu trước (chép lời, trả lời, đọc) rồi mới nói câu tiếp. */
    private fun waitIdle(blocks: BlockingQueue<FloatArray>, helper: Assistant) {
        val limit = System.nanoTime() + 120_000_000_000L
        while (!cancelled && System.nanoTime() < limit &&
            (helper.working || helper.speaking || !listening())
        ) {
            if (!listening()) idle() else push(blocks, null, 0)
        }
        noise(blocks, 600)
    }

    fun feed(blocks: BlockingQueue<FloatArray>, helper: Assistant, end: FloatArray, listening: () -> Boolean) {
        this.listening = listening
        started = System.nanoTime()
        fed = 0
        noise(blocks, 1500)
        for ((i, line) in lines.withIndex()) {
            waitIdle(blocks, helper)
            if (cancelled) break
            val before = helper.received
            Log.i(TAG, "Phát câu thử ${i + 1}")
            var at = 0
            while (at < line.size && !cancelled) {
                push(blocks, line, at)
                at += BLOCK
            }
            // Chờ app thật sự chốt câu (luồng xử lý có thể chậm hơn đồng hồ một chút).
            val limit = System.nanoTime() + 10_000_000_000L
            while (!cancelled && helper.received == before && System.nanoTime() < limit) push(blocks, null, 0)
            if (helper.received == before) Log.w(TAG, "Câu thử ${i + 1} không được chốt")
        }
        waitIdle(blocks, helper)
        blocks.put(end)
    }

    companion object {
        private const val BLOCK = 800
        private const val TAG = "SelfTest"
        private const val NOISE_GAIN = 0.6f

        /** Kịch bản thử Kho học tập: lệnh giọng nói thêm từ / câu theo nghĩa tiếng Việt, và một lệnh mơ hồ. */
        val LEARNING_SCRIPT = listOf(
            "Hãy chào mình bằng một câu tiếng Anh thật ngắn có nghĩa là chào đằng ấy.",
            "Câu đó có nghĩa là gì?",
            "Thêm từ có nghĩa đằng ấy vào danh sách từ cần học giúp tui.",
            "Thêm cả câu có nghĩa chào đằng ấy vào câu cần học giúp tui nhé.",
            "Thêm từ có nghĩa quả táo trong câu đó vào danh sách cần học.",
            "Cho tui xem danh sách từ đang học.",
        )

        val SCRIPT = listOf(
            "Xin chào, bạn có thể giới thiệu ngắn gọn về bản thân không?",
            "Thủ đô của Nhật Bản là thành phố nào?",
            "What is the capital city of France?",
            "Thôi tạm dừng nhé, mình nghỉ một chút.",
            "Hôm nay mình đi chợ mua rau với cá.",
            "Duy ơi, mình nói chuyện tiếp nhé. Một cộng một bằng mấy?",
        )
        const val ENROLL_TEXT =
            "Xin chào, đây là đoạn giọng mẫu để máy làm quen với giọng nói của tôi. " +
                "Tôi thường nói chuyện với trợ lý vào buổi sáng, hỏi về thời tiết, tin tức và lịch làm việc. " +
                "Hôm nay trời khá đẹp, tôi định đi dạo công viên rồi ghé quán cà phê gần nhà."
    }
}
