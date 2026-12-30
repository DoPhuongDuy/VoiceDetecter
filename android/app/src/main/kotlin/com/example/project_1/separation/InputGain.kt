package com.example.project_1.separation

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * Cấu hình khuếch đại trước REAL-TSE và limiter chống vỡ tiếng của tab Tách giọng (hai ô độc lập).
 * Chỉ dùng cho Tách giọng (thu, file, chạy lại); không áp dụng cho đăng ký hay Trò chuyện.
 */
data class InputGainSettings(
    val gainOn: Boolean = false,
    val gainDb: Int = DEFAULT_DB,
    val limiter: Boolean = false,
    /** Sau REAL-TSE chia lại đúng mức đã khuếch đại để bản đã tách to bằng bản gốc. Mặc định tắt: giữ mức đã khuếch đại. */
    val restore: Boolean = false,
) {
    /** Mức khuếch đại thật sự dùng (0 dB khi tắt ô khuếch đại). */
    val effectiveDb get() = if (gainOn) snap(gainDb) else 0

    /** Không bật gì thì không xử lý (đầu vào REAL-TSE giữ y như trước). */
    fun create(): InputGain? = if (effectiveDb == 0 && !limiter) null else InputGain(effectiveDb, limiter, restore)

    fun toMap(): Map<String, Any?> = mapOf("on" to gainOn, "db" to snap(gainDb), "limiter" to limiter, "restore" to restore)

    companion object {
        /** Khoảng chỉnh trên thanh trượt, mỗi nấc 1 dB. */
        const val MIN_DB = 0
        const val MAX_DB = 40
        const val DEFAULT_DB = 6

        /** Giữ trong khoảng [MIN_DB]..[MAX_DB]. */
        fun snap(db: Int) = db.coerceIn(MIN_DB, MAX_DB)
    }
}

/**
 * Khuếch đại cố định [gainDb] rồi (nếu bật [limiter]) giới hạn đỉnh. Đặt sau thông cao, trước REAL-TSE.
 * - Tắt limiter: chỉ nhân hệ số, giữ số thực, KHÔNG cắt (mẫu có thể vượt 1.0; REAL-TSE nhận float).
 * - Bật limiter: giảm gain tức thì khi một mẫu sắp vượt [ceiling] (không trễ, không cắt đỉnh),
 *   rồi trả gain về dần theo [releaseMs] để không nghe thấy bước nhảy.
 * Sau REAL-TSE gọi [compensate]: nếu bật [restore] thì chia lại đúng hệ số cố định (không tính phần limiter đã giảm)
 * để bản đã tách to bằng bản gốc; tắt thì giữ nguyên mức đã khuếch đại.
 * Phần phân tích LeakGate luôn dùng [toOriginalScale] để so năng lượng trước/sau trên cùng thang.
 * Giữ trạng thái giữa các khối nên dùng được theo dòng; mỗi phiên tạo một đối tượng mới.
 */
class InputGain(
    val gainDb: Int,
    val limiter: Boolean,
    /** Chia lại hệ số khuếch đại sau REAL-TSE. */
    val restore: Boolean = true,
    private val ceiling: Float = CEILING,
    releaseMs: Double = RELEASE_MS,
) {
    val linear = 10.0.pow(gainDb / 20.0).toFloat()
    private val release = 1f - exp(-1.0 / (releaseMs * SAMPLE_RATE / 1000.0)).toFloat()
    private var envelope = 1f

    /** Số mẫu đã qua và số mẫu limiter phải giảm gain; mức giảm sâu nhất. */
    var samples = 0L
        private set
    var limited = 0L
        private set
    var minGain = 1f
        private set

    fun process(x: FloatArray): FloatArray {
        samples += x.size
        if (!limiter) return if (linear == 1f) x.copyOf() else FloatArray(x.size) { x[it] * linear }
        val out = FloatArray(x.size)
        for (i in x.indices) {
            val y = x[i] * linear
            val level = kotlin.math.abs(y)
            val need = if (level > ceiling) ceiling / level else 1f
            envelope += (1f - envelope) * release
            if (envelope > need) envelope = need
            if (envelope < 1f) limited++
            if (envelope < minGain) minGain = envelope
            out[i] = y * envelope
        }
        return out
    }

    /** Sau REAL-TSE, trước RNNoise: chia lại hệ số cố định nếu bật [restore], không thì giữ nguyên. */
    fun compensate(x: FloatArray): FloatArray = if (restore) toOriginalScale(x) else x

    /** Đưa về thang của bản gốc (chia hệ số cố định), không phụ thuộc [restore]. */
    fun toOriginalScale(x: FloatArray): FloatArray = if (linear == 1f) x else FloatArray(x.size) { x[it] / linear }

    fun stats(): Map<String, Any?> = mapOf(
        "limitedPercent" to if (samples == 0L) 0.0 else 100.0 * limited / samples,
        // Viết dạng 20·log10(1/g) để không giảm thì ra 0.0 (không phải -0.0).
        "maxReductionDb" to 20 * log10(1.0 / minGain.toDouble().coerceAtLeast(1e-9)),
    )

    companion object {
        /** Đỉnh tối đa sau limiter, khoảng −0,2 dBFS. */
        const val CEILING = 0.977f
        const val RELEASE_MS = 80.0
    }
}
