package com.example.project_1

import com.example.project_1.enrollment.EnrollConfig

/**
 * Mọi cài đặt mặc định khi mới cài app, gom về một chỗ. Sửa ở đây là đủ: giao diện Flutter đọc lại từ đây.
 * Chỉ áp dụng cho máy chưa từng lưu cài đặt đó; máy đã dùng app thì giữ cài đặt đã lưu.
 */
object AppDefaults {
    /** Bản release gọn: chỉ ARM64, chỉ model INT8, không có âm thanh mẫu (đặt trong android/app/build.gradle.kts). */
    val RELEASE_LITE = BuildConfig.RELEASE_LITE

    /** Model tách giọng duy nhất có trong bản release gọn. */
    const val RELEASE_SEPARATOR_MODEL = "int8"

    // ---- Chung ----
    /** Chế độ nhà phát triển: hiện số đo, chú thích kỹ thuật, Debug và phiên test đã lưu. */
    const val DEVELOPER = false

    // ---- Tách giọng (một phần dùng chung cho Trò chuyện) ----
    /** "int8" = Nhanh, "fp32" = Gốc. Trò chuyện luôn dùng int8. Không lưu: mỗi lần mở app lại về giá trị này. */
    const val SEPARATOR_MODEL = "int8"
    /** Phát giọng đã tách ra loa trong lúc thu. Không lưu. */
    const val LISTEN_LIVE = true
    const val HIGH_PASS = true
    const val RNNOISE = true
    const val LEAK_GATE = true
    /** Khuếch đại trước REAL-TSE (mức mặc định khi bật) và limiter chống vỡ tiếng; chỉ cho tab Tách giọng. */
    const val INPUT_GAIN = false
    const val INPUT_GAIN_DB = 6
    const val LIMITER = false
    /** Sau REAL-TSE có chia lại mức đã khuếch đại không (mặc định không, giữ mức đã khuếch đại). */
    const val INPUT_GAIN_RESTORE = false

    /** Số luồng ONNX của REAL-TSE (tách giọng) và ECAPA (so giọng). VAD luôn 1, STT 2. */
    const val SEPARATOR_THREADS = 2
    const val ENCODER_THREADS = 2

    // ---- Đăng ký mẫu giọng ----
    /** Bốn bước xử lý trước khi tạo mẫu: thông cao 80 Hz, RNNoise, Silero VAD, RMS Gate. */
    val ENROLL_CONFIG = EnrollConfig(highPass = true, rnnoise = true, vad = true, rmsGate = true)
    const val ENROLL_RECORD_SECONDS = 12
    const val ENROLL_RECORD_MIN_SECONDS = 6
    const val ENROLL_RECORD_MAX_SECONDS = 30

    /** Chạy thử tách giọng từ file (chế độ nhà phát triển): chỉ lấy chừng này giây đầu, bằng giới hạn khi thu. */
    const val FILE_TEST_MAX_SECONDS = 60

    /** Debug ECAPA theo đoạn ở tab Tách giọng (chỉ chạy khi bật cả Developer). */
    const val SEGMENT_PROBE = false

    // ---- Trò chuyện ----
    const val GEMINI_MODEL = "gemini-3.5-flash-lite"
    const val SPEECH_RATE = 1f
    /** false = gửi văn bản, true = gửi giọng nói. Không lưu. */
    const val SEND_AUDIO = false
    /** Chờ im lặng bao lâu thì coi là nói xong câu. Không lưu. */
    const val SILENCE_MS = 700

    // ---- Học tập ----
    const val WORDS_PER_REPLY = 2
    const val USES_TO_LEARN = 3

    /** Phần giao diện Flutter cần biết. */
    fun toMap(): Map<String, Any?> = mapOf(
        "separatorModel" to SEPARATOR_MODEL,
        "listenLive" to LISTEN_LIVE,
        "sendAudio" to SEND_AUDIO,
        "silenceMs" to SILENCE_MS,
        "recordMinSeconds" to ENROLL_RECORD_MIN_SECONDS,
        "recordMaxSeconds" to ENROLL_RECORD_MAX_SECONDS,
        "separatorThreads" to SEPARATOR_THREADS,
        "encoderThreads" to ENCODER_THREADS,
    )
}
