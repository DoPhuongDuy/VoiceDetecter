package com.example.project_1.enrollment

import com.example.project_1.conversation.Segment
import com.example.project_1.conversation.Segmenter
import com.example.project_1.conversation.SileroVad
import com.example.project_1.separation.SAMPLE_RATE

/** Chữ STT và số đo của một nhánh khi chạy Debug. */
class DebugBranch(val text: String, val seconds: Double, val utterances: Int, val vadMs: Double, val sttMs: Double) {
    fun toMap(): Map<String, Any?> =
        mapOf("text" to text, "seconds" to seconds, "utterances" to utterances, "vadMs" to vadMs, "sttMs" to sttMs)

    companion object {
        fun fromMap(m: Map<*, *>?): DebugBranch? {
            val text = m?.get("text") as? String ?: return null
            fun d(key: String) = (m[key] as? Number)?.toDouble() ?: 0.0
            return DebugBranch(text, d("seconds"), d("utterances").toInt(), d("vadMs"), d("sttMs"))
        }
    }
}

/**
 * Debug của phần đăng ký: VAD + STT trên máy. Chỉ chạy khi người dùng bấm nút; không tham gia chấm
 * chất lượng. [transcribe] nạp model STT ở lần gọi đầu, nên không gọi thì STT không được khởi tạo.
 */
class EnrollDebugger(
    private val vad: (FloatArray) -> FloatArray,
    private val transcribe: (FloatArray) -> String,
) {
    fun run(audio: FloatArray): DebugBranch {
        val started = System.nanoTime()
        val ranges = utterances(audio, vad(audio))
        val middle = System.nanoTime()
        val text = ranges.map { transcribe(audio.copyOfRange(it.first, it.last + 1)) }.filter { it.isNotBlank() }.joinToString(" ")
        return DebugBranch(
            text, audio.size.toDouble() / SAMPLE_RATE, ranges.size,
            (middle - started) / 1e6, (System.nanoTime() - middle) / 1e6,
        )
    }

    companion object {
        private const val SILENCE_MS = 700
        private const val TAIL_FRAMES = 6

        /** Chia câu giống chuỗi STT của app: Segmenter, đệm đầu câu, giữ khoảng 200 ms im lặng cuối. */
        fun utterances(audio: FloatArray, probs: FloatArray): List<IntRange> {
            val frame = SileroVad.FRAME
            val segmenter = Segmenter(SILENCE_MS)
            val out = ArrayList<IntRange>()
            var count = 0
            fun handle(s: Segment, index: Int) {
                when (s) {
                    Segment.Start -> count = 0
                    is Segment.Audio -> count++
                    is Segment.End -> if (s.keep) {
                        val end = index + 1
                        val start = maxOf(0, end - count)
                        val last = maxOf(start + 1, end - maxOf(0, s.silentFrames - TAIL_FRAMES))
                        out += start * frame until minOf(audio.size, last * frame)
                    }
                }
            }
            for ((i, p) in probs.withIndex()) segmenter.accept(audio.copyOfRange(i * frame, (i + 1) * frame), p) { handle(it, i) }
            segmenter.reset { handle(it, probs.size - 1) }
            return out
        }
    }
}

/** Phần Debug đi theo bản thu: chữ gốc (chỉ chép một lần), chữ sau xử lý, và đáp án. */
class EnrollDebugState(
    val raw: DebugBranch? = null,
    /** null khi chưa chạy Debug cho cấu hình hiện tại. */
    val processed: DebugBranch? = null,
    val answer: String? = null,
    /** false: đáp án lấy tự động từ chữ STT gốc, người dùng chưa xác nhận. */
    val confirmed: Boolean = false,
) {
    fun toMap(): Map<String, Any?> =
        mapOf("raw" to raw?.toMap(), "processed" to processed?.toMap(), "answer" to answer, "confirmed" to confirmed)

    /** Đổi cấu hình: chữ gốc và đáp án giữ nguyên, chữ sau xử lý không còn đúng nữa. */
    fun afterReprocess() = EnrollDebugState(raw, null, answer, confirmed)

    fun withAnswer(text: String) =
        if (text.isBlank()) EnrollDebugState(raw, processed, raw?.text, false)
        else EnrollDebugState(raw, processed, text.trim(), true)

    companion object {
        fun fromMap(m: Map<*, *>?): EnrollDebugState? {
            if (m == null) return null
            return EnrollDebugState(
                DebugBranch.fromMap(m["raw"] as? Map<*, *>), DebugBranch.fromMap(m["processed"] as? Map<*, *>),
                m["answer"] as? String, m["confirmed"] as? Boolean ?: false,
            )
        }
    }
}
