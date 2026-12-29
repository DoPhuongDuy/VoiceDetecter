package com.example.project_1.separation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Bật/tắt các bộ lọc âm thanh (lưu trong cài đặt, ghi vào metadata mỗi phiên). */
class FilterSettings(val highPass: Boolean, val rnnoise: Boolean) {
    fun toMap(): Map<String, Any?> = mapOf("highPass" to highPass, "rnnoise" to rnnoise)

    /** Lọc thông cao cho cả một đoạn (bản đăng ký giọng), nếu đang bật. */
    fun preprocess(x: FloatArray): FloatArray = if (highPass) HighPass().process(x) else x
}

/**
 * Lọc thông cao Butterworth bậc 2 ở [cutoffHz] (mặc định 80 Hz): bỏ tiếng gió, tiếng ù tần số thấp,
 * giữ nguyên giọng nói. Giữ trạng thái giữa các lần gọi nên dùng được cho luồng liên tục.
 */
class HighPass(cutoffHz: Double = 80.0) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    init {
        val w = 2 * PI * cutoffHz / SAMPLE_RATE
        val alpha = sin(w) / (2 * (1 / sqrt(2.0)))
        val a0 = 1 + alpha
        b0 = (1 + cos(w)) / 2 / a0
        b1 = -(1 + cos(w)) / a0
        b2 = (1 + cos(w)) / 2 / a0
        a1 = -2 * cos(w) / a0
        a2 = (1 - alpha) / a0
    }

    fun process(x: FloatArray): FloatArray = FloatArray(x.size) { i ->
        val v = x[i].toDouble()
        val y = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = v
        y2 = y1
        y1 = y
        y.toFloat()
    }
}

/** Bộ lọc FIR có trạng thái; đẩy từng mẫu vào, lấy đầu ra khi cần. */
class Fir(private val taps: FloatArray) {
    // Bộ đệm vòng gấp đôi: đoạn [at, at + n) luôn liền mạch, từ mẫu cũ nhất tới mới nhất.
    private val n = taps.size
    private val history = FloatArray(n * 2)
    private var at = 0

    fun push(v: Float) {
        history[at] = v
        history[at + n] = v
        at = (at + 1) % n
    }

    /** y[t] = Σ h[k]·x[t−k], với x[t] là mẫu vừa đẩy vào. */
    fun output(): Float {
        var acc = 0f
        val newest = at + n - 1
        for (k in 0 until n) acc += taps[k] * history[newest - k]
        return acc
    }

    companion object {
        /** Thông thấp sinc cửa sổ Blackman; [cutoff] tính theo tần số lấy mẫu (0..0,5). Tổng hệ số = 1. */
        fun lowPass(count: Int, cutoff: Double): FloatArray {
            val m = (count - 1) / 2.0
            val h = DoubleArray(count) { i ->
                val t = i - m
                val sinc = if (t == 0.0) 2 * cutoff else sin(2 * PI * cutoff * t) / (PI * t)
                val window = 0.42 - 0.5 * cos(2 * PI * i / (count - 1)) + 0.08 * cos(4 * PI * i / (count - 1))
                sinc * window
            }
            val sum = h.sum()
            return FloatArray(count) { (h[it] / sum).toFloat() }
        }
    }
}

/**
 * RNNoise (xiph, chạy bằng C qua JNI) để dọn tiếng ồn nền còn sót sau khi tách giọng.
 *
 * RNNoise làm việc ở 48 kHz, khung 480 mẫu; app dùng 16 kHz nên đổi lên ×3 rồi đổi xuống ×3
 * bằng FIR 61 tap. Tổng độ trễ = 30 + 960 (RNNoise trễ 2 khung) + 30 mẫu ở 48 kHz = đúng
 * [DELAY] mẫu ở 16 kHz (đã đo trên máy: lệch đúng 160 mẫu nếu chỉ tính 1 khung);
 * độ trễ này được bù (bỏ phần đầu, đệm phần cuối) nên đầu ra luôn khớp thời gian với đầu vào.
 */
class RnNoise : AutoCloseable {
    private var state = nativeCreate()
    private val up = Fir(TAPS_UP)
    private val down = Fir(TAPS_DOWN)
    private val frameIn = FloatArray(FRAME)
    private val frameOut = FloatArray(FRAME)
    private var fill = 0
    private var phase = 0L // số mẫu 48 kHz đã qua bộ đổi xuống
    private var toDrop = DELAY
    private var received = 0L
    private var emitted = 0L

    /** Xác suất có tiếng nói của khung RNNoise gần nhất. */
    var voiceProbability = 0f
        private set

    fun push(x: FloatArray): FloatArray {
        received += x.size
        return run(x).also { emitted += it.size }
    }

    /** Đẩy nốt phần còn lại; tổng số mẫu ra bằng tổng số mẫu vào. */
    fun finish(): FloatArray {
        val tail = run(FloatArray(DELAY + FRAME / 3 + 3))
        val keep = min(tail.size.toLong(), received - emitted).toInt()
        emitted += keep
        return tail.copyOf(keep)
    }

    private var scratch = FloatArray(0)

    private fun run(x: FloatArray): FloatArray {
        if (scratch.size < x.size + FRAME) scratch = FloatArray(x.size + FRAME) // đủ chỗ cho cả một khung xả ra
        val out = scratch
        var count = 0
        for (s in x) {
            for (k in 0 until 3) {
                // Chèn 2 số 0 giữa các mẫu rồi lọc; nhân 3 để giữ nguyên biên độ.
                up.push(if (k == 0) s * 3f else 0f)
                frameIn[fill++] = up.output() * SCALE
                if (fill == FRAME) {
                    voiceProbability = nativeProcess(state, frameIn, frameOut)
                    fill = 0
                    for (y in frameOut) {
                        down.push(y / SCALE)
                        if (phase++ % 3 != 0L) continue
                        val v = down.output()
                        if (toDrop > 0) toDrop-- else out[count++] = v
                    }
                }
            }
        }
        return out.copyOf(count)
    }

    override fun close() {
        if (state != 0L) nativeDestroy(state)
        state = 0L
    }

    companion object {
        init {
            System.loadLibrary("rnnoise_jni")
        }

        private const val FRAME = 480
        private const val TAPS = 61
        private const val SCALE = 32768f

        /** Trễ do RNNoise (2 khung) + 2 bộ lọc FIR, tính ở 16 kHz: (30 + 960 + 30) / 3. */
        const val DELAY = 340

        // Cắt ở 7,6 kHz (dưới 8 kHz Nyquist của 16 kHz) để không bị chồng phổ khi đổi tần số.
        private val TAPS_UP = Fir.lowPass(TAPS, 7600.0 / 48000)
        private val TAPS_DOWN = TAPS_UP

        @JvmStatic private external fun nativeCreate(): Long
        @JvmStatic private external fun nativeDestroy(state: Long)
        @JvmStatic private external fun nativeFrameSize(): Int
        @JvmStatic private external fun nativeProcess(state: Long, input: FloatArray, output: FloatArray): Float
    }
}
