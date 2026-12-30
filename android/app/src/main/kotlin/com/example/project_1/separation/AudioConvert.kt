package com.example.project_1.separation

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Đổi âm thanh đọc từ file về dạng app dùng: một kênh, [SAMPLE_RATE] Hz. Thuần Kotlin để test trên JVM. */
object AudioConvert {
    /** Gộp các kênh xen kẽ (L R L R...) thành một kênh bằng trung bình cộng. */
    fun toMono(interleaved: FloatArray, channels: Int): FloatArray {
        require(channels >= 1) { "Số kênh không hợp lệ: $channels" }
        if (channels == 1) return interleaved
        val frames = interleaved.size / channels
        return FloatArray(frames) { f ->
            var s = 0f
            for (c in 0 until channels) s += interleaved[f * channels + c]
            s / channels
        }
    }

    /**
     * Đổi tần số lấy mẫu bằng bộ lọc sinc có cửa sổ Hann, dạng đa pha (bảng hệ số tính một lần cho mỗi pha).
     * Khi hạ tần số, bộ lọc cắt ở 95% tần số Nyquist mới để không bị chồng phổ.
     */
    fun resample(x: FloatArray, from: Int, to: Int = SAMPLE_RATE): FloatArray {
        require(from > 0 && to > 0) { "Tần số lấy mẫu không hợp lệ" }
        if (from == to || x.isEmpty()) return x.copyOf()
        val g = gcd(from, to)
        val up = to / g // số pha
        val down = from / g
        val ratio = to.toDouble() / from
        val cutoff = min(1.0, ratio) * CUTOFF
        val half = ceil(ZEROS / cutoff).toInt()
        val outSize = (x.size.toLong() * to / from).toInt()
        val out = FloatArray(outSize)
        if (up > MAX_PHASES) {
            for (i in 0 until outSize) out[i] = sample(x, i.toDouble() / ratio, cutoff, half)
            return out
        }
        // Bảng hệ số: pha p ứng với vị trí lệch p/up mẫu so với mẫu vào gần nhất phía trước.
        val taps = 2 * half
        val table = Array(up) { p ->
            val frac = p.toDouble() / up
            val w = DoubleArray(taps) { k -> weight(frac - (k - half + 1), cutoff, half) }
            val sum = w.sum()
            FloatArray(taps) { (w[it] / sum).toFloat() }
        }
        for (i in 0 until outSize) {
            val pos = i.toLong() * down
            val base = (pos / up).toInt()
            val w = table[(pos % up).toInt()]
            var s = 0f
            val first = base - half + 1
            val from0 = maxOf(0, -first)
            val to0 = minOf(taps, x.size - first)
            for (k in from0 until to0) s += x[first + k] * w[k]
            out[i] = s
        }
        return out
    }

    /** Đọc file xong: gộp kênh rồi đổi về [SAMPLE_RATE]. */
    fun toAppFormat(interleaved: FloatArray, channels: Int, rate: Int) = resample(toMono(interleaved, channels), rate)

    private fun sample(x: FloatArray, t: Double, cutoff: Double, half: Int): Float {
        val base = kotlin.math.floor(t).toInt()
        var s = 0.0
        var sum = 0.0
        for (j in base - half + 1..base + half) {
            val w = weight(t - j, cutoff, half)
            sum += w
            if (j in x.indices) s += x[j] * w
        }
        return (s / sum).toFloat()
    }

    private fun weight(d: Double, cutoff: Double, half: Int): Double {
        if (kotlin.math.abs(d) >= half) return 0.0
        val a = PI * cutoff * d
        val sinc = if (d == 0.0) 1.0 else sin(a) / a
        return cutoff * sinc * (0.5 + 0.5 * cos(PI * d / half))
    }

    fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    private const val ZEROS = 16
    private const val CUTOFF = 0.95
    private const val MAX_PHASES = 4096
}
