package com.example.project_1.enrollment

import com.example.project_1.conversation.SileroVad
import com.example.project_1.separation.AudioMath
import com.example.project_1.separation.HighPass
import com.example.project_1.separation.InputGain

/**
 * Kết quả xử lý một bản thu. [filtered] là âm thanh sau thông cao / khuếch đại / RNNoise, CHƯA cắt im lặng
 * (để ước lượng SNR); [output] là phần đưa vào ECAPA. Không bật bước nào thì cả hai chính là bản gốc.
 */
class Processed(val filtered: FloatArray, val output: FloatArray, val stepMs: Map<String, Double>)

/** Chỉ xử lý âm thanh, không chấm điểm. [denoise] giữ nguyên độ dài; [vad] trả xác suất mỗi khung 512 mẫu. */
class EnrollProcessor(
    private val denoise: (FloatArray) -> FloatArray,
    private val vad: (FloatArray) -> FloatArray,
) {
    fun process(raw: FloatArray, config: EnrollConfig): Processed {
        val ms = LinkedHashMap<String, Double>()
        fun step(name: String, on: Boolean, x: FloatArray, run: (FloatArray) -> FloatArray): FloatArray {
            if (!on) return x
            val started = System.nanoTime()
            return run(x).also { ms[name] = (System.nanoTime() - started) / 1e6 }
        }
        var x = step("highPass", config.highPass, raw) { HighPass().process(it) }
        // Khuếch đại cố định và/hoặc limiter (giống Tách giọng), không bù lại sau vì mẫu đăng ký không qua REAL-TSE.
        x = step(if (config.gainDb > 0) "gain" else "limiter", config.gainDb > 0 || config.limiter, x) {
            InputGain(config.gainDb, config.limiter).process(it)
        }
        x = step("rnnoise", config.rnnoise, x, denoise)
        val filtered = x
        x = step("vad", config.vad, x) { keepSpeech(it, vad(it)) }
        x = step("rmsGate", config.rmsGate, x) { AudioMath.keepVoiced(it) }
        return Processed(filtered, x, ms)
    }

    companion object {
        /** Giữ thêm mỗi bên chừng này khung (32 ms/khung) để không cụt phụ âm đầu và cuối. */
        const val PAD_FRAMES = 3

        /** Bỏ các khung VAD cho là không có lời (trừ phần đệm quanh lời). */
        fun keepSpeech(x: FloatArray, probs: FloatArray): FloatArray {
            val keep = BooleanArray(probs.size)
            for ((i, p) in probs.withIndex()) {
                if (p < EnrollLimits.SPEECH_PROB) continue
                for (k in maxOf(0, i - PAD_FRAMES)..minOf(probs.size - 1, i + PAD_FRAMES)) keep[k] = true
            }
            return takeFrames(x, keep)
        }

        fun takeFrames(x: FloatArray, keep: BooleanArray): FloatArray {
            val frame = SileroVad.FRAME
            val out = FloatArray(keep.count { it } * frame)
            var at = 0
            for (i in keep.indices) if (keep[i]) {
                x.copyInto(out, at, i * frame, (i + 1) * frame)
                at += frame
            }
            return out
        }
    }
}
