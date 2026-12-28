package com.example.project_1.separation

import com.example.project_1.models.SpeakerEncoder
import com.example.project_1.storage.VoiceProfile

/** Mức giống nhau giữa một đoạn âm thanh và một mẫu giọng. */
class SpeakerMatch(val profile: VoiceProfile, val similarity: Double) {
    fun toMap(): Map<String, Any?> = profile.toMap() + mapOf("similarity" to similarity)
}

/** Các bước quanh embedding giọng: tạo từ bản đăng ký, và kiểm tra âm thanh giống mẫu nào. */
class SpeakerCheck(private val encoder: SpeakerEncoder) {
    /** Kết quả đăng ký: embedding, số giây có tiếng, và độ giống giữa nửa đầu và nửa sau bản đăng ký. */
    class Enrollment(val embedding: FloatArray, val seconds: Double, val consistency: Double?) {
        operator fun component1() = embedding
        operator fun component2() = seconds

        /** Hai nửa bản đăng ký không giống nhau: nhiều khả năng có người khác nói chen. */
        val mixed get() = consistency != null && consistency < MIXED_BELOW
    }

    /** Embedding từ bản ghi âm đăng ký; chỉ dùng các đoạn có tiếng nói. */
    fun enroll(raw: FloatArray): Enrollment {
        val voiced = AudioMath.keepVoiced(raw)
        check(voiced.size >= MIN_ENROLL_SECONDS * SAMPLE_RATE) {
            "Chưa nghe đủ giọng. Hãy nói liên tục và gần micro hơn."
        }
        val embedding = encoder.embed(voiced)
        VoiceProfile.validate(embedding, "Mẫu vừa đăng ký")
        // Một người nói thì nửa đầu và nửa sau phải cùng một giọng.
        val consistency = if (voiced.size < 2 * HALF_MIN_SECONDS * SAMPLE_RATE) null else {
            val half = voiced.size / 2
            AudioMath.cosine(
                encoder.embed(voiced.copyOfRange(0, half)),
                encoder.embed(voiced.copyOfRange(half, voiced.size)),
            )
        }
        return Enrollment(embedding, voiced.size.toDouble() / SAMPLE_RATE, consistency)
    }

    /**
     * Đoạn [audio] giống từng mẫu trong [profiles] tới đâu (cosine), sắp từ giống nhất.
     * Trả về rỗng nếu đoạn có tiếng nói ngắn hơn 1 giây (không đủ để so).
     */
    fun matches(audio: FloatArray, profiles: List<VoiceProfile>): List<SpeakerMatch> {
        val voiced = AudioMath.keepVoiced(audio)
        if (voiced.size < SAMPLE_RATE || profiles.isEmpty()) return emptyList()
        val embedding = encoder.embed(voiced)
        return profiles.map { SpeakerMatch(it, AudioMath.cosine(embedding, it.embedding)) }
            .sortedByDescending { it.similarity }
    }

    companion object {
        const val MIN_ENROLL_SECONDS = 3

        /** Mỗi nửa cần ít nhất chừng này giây có tiếng để so. */
        const val HALF_MIN_SECONDS = 3

        /** Hai nửa của một người thường giống nhau trên mức này; thấp hơn là đáng ngờ lẫn giọng. */
        const val MIXED_BELOW = 0.5

        /**
         * Hai mẫu của hai người khác nhau mà giống nhau hơn mức này thì model khó phân biệt
         * (hoặc lúc đăng ký đã lẫn giọng người kia).
         */
        const val TOO_SIMILAR = 0.6

        /** Kết quả giống mẫu khác hơn mẫu đang chọn quá mức này thì coi là tách nhầm người. */
        const val MISMATCH_MARGIN = 0.05
    }
}
