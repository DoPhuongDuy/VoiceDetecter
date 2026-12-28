package com.example.project_1.separation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

const val SAMPLE_RATE = 16000

/** FFT phức cơ số 2, tính tại chỗ. */
class Fft(private val n: Int) {
    private val cosT = FloatArray(n / 2) { cos(2 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { sin(2 * PI * it / n).toFloat() }

    fun run(re: FloatArray, im: FloatArray, inverse: Boolean = false) {
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val r = re[i]; re[i] = re[j]; re[j] = r
                val m = im[i]; im[i] = im[j]; im[j] = m
            }
        }
        val sign = if (inverse) 1f else -1f
        var len = 2
        while (len <= n) {
            val half = len / 2
            val step = n / len
            for (start in 0 until n step len) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]
                    val wi = sign * sinT[k * step]
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
            }
            len *= 2
        }
        if (inverse) {
            for (i in 0 until n) {
                re[i] /= n
                im[i] /= n
            }
        }
    }
}

/** Fbank 80 chiều khớp với `torchaudio.compliance.kaldi.fbank` (cửa sổ Hamming, không dither). */
object Fbank {
    const val MELS = 80
    private const val FRAME = 400
    private const val SHIFT = 160
    private const val N_FFT = 512
    private const val EPS = 1.1920929e-7f

    private val window = FloatArray(FRAME) { (0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1))).toFloat() }
    private val fft = Fft(N_FFT)
    private val filters: Array<FloatArray> = run {
        fun mel(hz: Double) = 1127.0 * ln(1.0 + hz / 700.0)
        val low = mel(20.0)
        val delta = (mel(SAMPLE_RATE / 2.0) - low) / (MELS + 1)
        Array(MELS) { m ->
            val left = low + m * delta
            FloatArray(N_FFT / 2) { bin ->
                val x = mel(bin * SAMPLE_RATE.toDouble() / N_FFT)
                max(0.0, min((x - left) / delta, (left + 2 * delta - x) / delta)).toFloat()
            }
        }
    }

    /** Trả về ma trận [khung, 80] đã trừ trung bình theo thời gian. */
    fun compute(samples: FloatArray): Array<FloatArray> {
        val frames = if (samples.size < FRAME) 0 else 1 + (samples.size - FRAME) / SHIFT
        val re = FloatArray(N_FFT)
        val im = FloatArray(N_FFT)
        val out = Array(frames) { t ->
            re.fill(0f)
            im.fill(0f)
            var mean = 0f
            for (i in 0 until FRAME) {
                re[i] = samples[t * SHIFT + i] * 32768f
                mean += re[i]
            }
            mean /= FRAME
            for (i in 0 until FRAME) re[i] -= mean
            for (i in FRAME - 1 downTo 1) re[i] -= 0.97f * re[i - 1]
            re[0] -= 0.97f * re[0]
            for (i in 0 until FRAME) re[i] *= window[i]
            fft.run(re, im)
            FloatArray(MELS) { m ->
                var energy = 0f
                val f = filters[m]
                for (b in f.indices) energy += f[b] * (re[b] * re[b] + im[b] * im[b])
                ln(max(energy, EPS))
            }
        }
        for (m in 0 until MELS) {
            var mean = 0f
            for (row in out) mean += row[m]
            mean /= max(1, frames)
            for (row in out) row[m] -= mean
        }
        return out
    }
}

object AudioMath {
    private const val BLOCK = 480 // 30 ms

    /** Bỏ các đoạn im lặng, để embedding chỉ dựa trên phần có tiếng nói. */
    fun keepVoiced(x: FloatArray): FloatArray {
        val blocks = x.size / BLOCK
        if (blocks == 0) return FloatArray(0)
        val rms = FloatArray(blocks) { b ->
            var e = 0f
            for (i in 0 until BLOCK) e += x[b * BLOCK + i] * x[b * BLOCK + i]
            sqrt(e / BLOCK)
        }
        val loud = rms.sortedArray()[(blocks * 0.95f).toInt().coerceAtMost(blocks - 1)]
        val threshold = max(loud * 0.05f, 0.0015f)
        val keep = (0 until blocks).filter { rms[it] > threshold }
        val out = FloatArray(keep.size * BLOCK)
        keep.forEachIndexed { i, b -> x.copyInto(out, i * BLOCK, b * BLOCK, (b + 1) * BLOCK) }
        return out
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        return dot / sqrt(na * nb + 1e-12)
    }

    /** SI-SDR (dB): càng cao thì [estimate] càng giống [reference]. */
    fun siSdr(estimate: FloatArray, reference: FloatArray): Double {
        val n = min(estimate.size, reference.size)
        var dot = 0.0
        var power = 0.0
        for (i in 0 until n) {
            dot += estimate[i] * reference[i].toDouble()
            power += reference[i] * reference[i].toDouble()
        }
        val scale = dot / (power + 1e-12)
        var signal = 0.0
        var noise = 0.0
        for (i in 0 until n) {
            val s = scale * reference[i]
            signal += s * s
            noise += (estimate[i] - s) * (estimate[i] - s)
        }
        return 10 * kotlin.math.log10((signal + 1e-12) / (noise + 1e-12))
    }

    /** Biên độ đỉnh theo từng đoạn, dùng để vẽ dạng sóng. */
    fun envelope(x: FloatArray, points: Int): DoubleArray = DoubleArray(points) { p ->
        val from = (p.toLong() * x.size / points).toInt()
        val to = ((p + 1L) * x.size / points).toInt()
        var peak = 0f
        for (i in from until to) peak = max(peak, kotlin.math.abs(x[i]))
        peak.toDouble()
    }
}
