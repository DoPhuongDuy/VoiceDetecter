package com.example.project_1.enrollment

import com.example.project_1.separation.InputGainSettings

/**
 * Các bộ xử lý của phần Đăng ký mẫu giọng, luôn chạy theo thứ tự:
 * thông cao 80 Hz → khuếch đại [gainDb] / [limiter] → RNNoise → Silero VAD (cắt đoạn không có lời) → RMS Gate (keepVoiced).
 * Khuếch đại giữ số thực, không cắt; [gainDb] = 0 là tắt. Mẫu cũ không ghi khuếch đại thì coi là 0.
 * Cấu hình này riêng cho đăng ký, không đọc và không đổi bộ lọc của Tách giọng / Trò chuyện.
 * Tắt hết thì PCM gốc đi thẳng vào ECAPA.
 */
data class EnrollConfig(
    val highPass: Boolean = false,
    val rnnoise: Boolean = false,
    val vad: Boolean = false,
    val rmsGate: Boolean = true, // giống cách đăng ký trước đây; mẫu cũ không ghi cấu hình được hiểu theo giá trị này
    /** Khuếch đại sau thông cao, trước RNNoise: 0 (tắt) đến 40 dB, mỗi nấc 1 dB. */
    val gainDb: Int = 0,
    /** Limiter chống vỡ tiếng như bên Tách giọng; dùng được cả khi tắt khuếch đại. */
    val limiter: Boolean = false,
) {
    val anyOn get() = highPass || rnnoise || vad || rmsGate || gainDb > 0 || limiter

    val label: String
        get() = listOfNotNull(
            "thông cao 80 Hz".takeIf { highPass },
            "khuếch đại +$gainDb dB".takeIf { gainDb > 0 },
            "limiter".takeIf { limiter },
            "RNNoise".takeIf { rnnoise },
            "Silero VAD".takeIf { vad },
            "RMS Gate".takeIf { rmsGate },
        ).joinToString(" → ").ifEmpty { "không xử lý" }

    fun toMap(): Map<String, Any?> = mapOf("highPass" to highPass, "gainDb" to gainDb, "limiter" to limiter, "rnnoise" to rnnoise, "vad" to vad, "rmsGate" to rmsGate)

    companion object {
        /** Khóa thiếu thì lấy theo [d]. */
        fun fromMap(m: Map<*, *>?, d: EnrollConfig = EnrollConfig()): EnrollConfig {
            return EnrollConfig(
                highPass = m?.get("highPass") as? Boolean ?: d.highPass,
                rnnoise = m?.get("rnnoise") as? Boolean ?: d.rnnoise,
                vad = m?.get("vad") as? Boolean ?: d.vad,
                rmsGate = m?.get("rmsGate") as? Boolean ?: d.rmsGate,
                gainDb = (m?.get("gainDb") as? Number)?.toInt()?.let { InputGainSettings.snap(it) } ?: d.gainDb,
                limiter = m?.get("limiter") as? Boolean ?: d.limiter,
            )
        }

        /** Đủ 16 tổ hợp của bốn ô (không khuếch đại), bắt đầu từ tắt hết. */
        fun all(): List<EnrollConfig> = (0 until 16).map { b ->
            EnrollConfig(b and 1 != 0, b and 2 != 0, b and 4 != 0, b and 8 != 0)
        }
    }
}

enum class Level { GOOD, WARN, BAD, UNKNOWN }

/** Mọi ngưỡng của phần đăng ký nằm ở đây. Đây là ngưỡng THỬ, chưa hiệu chỉnh trên nhiều người. */
object EnrollLimits {
    const val COUNTDOWN_SECONDS = 3

    /** Dưới mức đầu thì chặn lưu, dưới mức sau thì cảnh báo. */
    const val SPEECH_MIN_SECONDS = 3.0
    const val SPEECH_GOOD_SECONDS = 6.0
    const val SNR_BAD_DB = 10.0
    const val SNR_GOOD_DB = 20.0
    const val CONSISTENCY_BAD = 0.5
    const val CONSISTENCY_GOOD = 0.7
    const val CLIPPING_WARN_PERCENT = 0.1
    const val CLIPPING_BAD_PERCENT = 1.0

    // Chưa có trong yêu cầu, chọn tạm: phần trăm khung bị tiếng gió, và mức lời quá nhỏ.
    const val WIND_WARN_PERCENT = 5.0
    const val WIND_BAD_PERCENT = 20.0
    const val QUIET_SPEECH_DBFS = -40.0

    /** Mẫu của hai người giống nhau từ mức này thì cảnh báo (cùng mức với SpeakerCheck.TOO_SIMILAR). */
    const val SIMILAR_OTHER = 0.6

    /** Khung VAD từ mức này là có lời; dưới [NOISE_PROB] mới coi là nền để ước lượng nhiễu. */
    const val SPEECH_PROB = 0.5f
    const val NOISE_PROB = 0.2f

    fun speech(seconds: Double) = higher(seconds, SPEECH_MIN_SECONDS, SPEECH_GOOD_SECONDS)
    fun snr(db: Double?) = higher(db, SNR_BAD_DB, SNR_GOOD_DB)
    fun consistency(v: Double?) = higher(v, CONSISTENCY_BAD, CONSISTENCY_GOOD)
    fun clipping(percent: Double?) = lower(percent, CLIPPING_WARN_PERCENT, CLIPPING_BAD_PERCENT)
    fun wind(percent: Double?) = lower(percent, WIND_WARN_PERCENT, WIND_BAD_PERCENT)

    private fun higher(v: Double?, bad: Double, good: Double) = when {
        v == null -> Level.UNKNOWN
        v < bad -> Level.BAD
        v < good -> Level.WARN
        else -> Level.GOOD
    }

    private fun lower(v: Double?, warn: Double, bad: Double) = when {
        v == null -> Level.UNKNOWN
        v >= bad -> Level.BAD
        v >= warn -> Level.WARN
        else -> Level.GOOD
    }
}
