package com.example.project_1.separation

import com.example.project_1.conversation.LeakGate
import com.example.project_1.enrollment.AnalysisMemo
import com.example.project_1.storage.VoiceProfile
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Debug ECAPA theo đoạn cho tab Tách giọng (chỉ chạy khi bật cả Developer và ô Debug ECAPA theo đoạn).
 * Chạy SAU khi tách, trên bản gốc [raw] và bản đã tách [separated] cùng mốc thời gian (cùng độ dài):
 * cửa sổ [windowSamples] (2 s), bước [stepSamples] (1 s); nếu lưới bước không chạm tới cuối thì thêm một
 * cửa sổ cuối khớp đúng phần cuối bản thu. Mỗi cửa sổ: năng lượng trước/sau, ECAPA trên phần có tiếng,
 * cosine với mẫu đang chọn và các mẫu khác, mẫu gần nhất, và một nhận định THAM KHẢO.
 * Không đổi âm thanh, không đổi kết quả tách hay quyết định giữ/bỏ câu của LeakGate.
 */
class SegmentProbe(
    private val embed: (FloatArray) -> FloatArray,
    private val voiced: (FloatArray) -> FloatArray = AudioMath::keepVoiced,
    private val windowSamples: Int = WINDOW_MS * SAMPLE_RATE / 1000,
    private val stepSamples: Int = STEP_MS * SAMPLE_RATE / 1000,
    private val minVoicedSamples: Int = MIN_VOICED_MS * SAMPLE_RATE / 1000,
) {
    class Match(val profile: VoiceProfile, val similarity: Double) {
        fun toMap(): Map<String, Any?> = mapOf(
            "id" to profile.id, "name" to profile.name, "label" to profile.label, "similarity" to similarity,
        )
    }

    class Segment(
        val index: Int,
        val from: Int,
        val to: Int,
        /** Cửa sổ thêm vào để phủ phần cuối (không nằm trên lưới bước 1 s). */
        val tail: Boolean,
        val rawDb: Double,
        val separatedDb: Double,
        val rawVoicedSamples: Int,
        val separatedVoicedSamples: Int,
        /** Cosine với từng ứng viên (cùng thứ tự [SegmentReport.candidates]); null nếu thiếu tiếng. */
        val rawScores: List<Double>?,
        val separatedScores: List<Double>?,
        val rawNearest: Match?,
        val separatedNearest: Match?,
        /** Mẫu khác (không phải mẫu đang chọn) giống bản đã tách nhất. */
        val bestOther: Match?,
        val missing: String?,
        val advisoryCode: String,
        val advisoryText: String,
    ) {
        val rawSimilarity get() = rawScores?.firstOrNull()
        val separatedSimilarity get() = separatedScores?.firstOrNull()
        val deltaDb get() = separatedDb - rawDb

        fun toMap(): Map<String, Any?> = mapOf(
            "index" to index,
            "from" to from,
            "to" to to,
            "startMs" to from * 1000L / SAMPLE_RATE,
            "endMs" to to * 1000L / SAMPLE_RATE,
            "tail" to tail,
            "rawDb" to rawDb,
            "separatedDb" to separatedDb,
            "deltaDb" to deltaDb,
            "rawVoicedMs" to rawVoicedSamples * 1000L / SAMPLE_RATE,
            "separatedVoicedMs" to separatedVoicedSamples * 1000L / SAMPLE_RATE,
            "rawSimilarity" to rawSimilarity,
            "separatedSimilarity" to separatedSimilarity,
            "rawScores" to rawScores,
            "separatedScores" to separatedScores,
            "rawNearest" to rawNearest?.toMap(),
            "separatedNearest" to separatedNearest?.toMap(),
            "bestOther" to bestOther?.toMap(),
            "missing" to missing,
            "advisory" to mapOf("code" to advisoryCode, "text" to advisoryText),
        )
    }

    class SegmentReport(
        /** Phần tử đầu là mẫu đang chọn, sau đó là các mẫu khác để so. */
        val candidates: List<VoiceProfile>,
        val segments: List<Segment>,
        val elapsedMs: Double,
        val embedCalls: Int,
        val embedReused: Int,
        val windowMs: Int,
        val stepMs: Int,
        val minVoicedMs: Int,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "version" to VERSION,
            "windowMs" to windowMs,
            "stepMs" to stepMs,
            "minVoicedMs" to minVoicedMs,
            "selected" to candidates.first().let { mapOf("id" to it.id, "name" to it.name, "label" to it.label) },
            "candidates" to candidates.map { mapOf("id" to it.id, "name" to it.name, "label" to it.label) },
            "elapsedMs" to elapsedMs,
            "embedCalls" to embedCalls,
            "embedReused" to embedReused,
            "segments" to segments.map { it.toMap() },
        )
    }

    /** Các cửa sổ (from, to, tail) cho [size] mẫu. Bản ngắn hơn một cửa sổ thì chỉ có một cửa sổ cả bản. */
    fun windows(size: Int): List<Triple<Int, Int, Boolean>> {
        if (size <= 0) return emptyList()
        if (size <= windowSamples) return listOf(Triple(0, size, false))
        val out = ArrayList<Triple<Int, Int, Boolean>>()
        var start = 0
        while (start + windowSamples <= size) {
            out += Triple(start, start + windowSamples, false)
            start += stepSamples
        }
        if (out.last().second < size) out += Triple(size - windowSamples, size, true)
        return out
    }

    fun run(raw: FloatArray, separated: FloatArray, selected: VoiceProfile, others: List<VoiceProfile>): SegmentReport {
        val started = System.nanoTime()
        val size = minOf(raw.size, separated.size)
        val candidates = (listOf(selected) + others).distinctBy { it.id }
        // Cùng nội dung (ví dụ cửa sổ cuối trùng cửa sổ trước, hay đoạn im lặng giống hệt) thì không embed lại.
        val memo = AnalysisMemo(capacity = 8)
        var calls = 0
        fun embedOnce(x: FloatArray) = memo.embed(x) { calls++; embed(it) }

        fun scores(voice: FloatArray): List<Double>? =
            if (voice.size < minVoicedSamples) null
            else embedOnce(voice).let { e -> candidates.map { AudioMath.cosine(e, it.embedding) } }

        val segments = windows(size).mapIndexed { index, (from, to, tail) ->
            val rawPart = raw.copyOfRange(from, to)
            val sepPart = separated.copyOfRange(from, to)
            val rawVoice = voiced(rawPart)
            val sepVoice = voiced(sepPart)
            val rawScores = scores(rawVoice)
            val sepScores = scores(sepVoice)
            fun nearest(s: List<Double>?) = s?.withIndex()?.maxByOrNull { it.value }?.let { Match(candidates[it.index], it.value) }
            val bestOther = sepScores?.withIndex()?.drop(1)?.maxByOrNull { it.value }?.let { Match(candidates[it.index], it.value) }
            val missing = when {
                sepScores == null && rawScores == null -> "thiếu dữ liệu: cả hai bản dưới ${MIN_VOICED_MS} ms tiếng"
                sepScores == null -> "thiếu dữ liệu: bản đã tách chỉ có ${sepVoice.size * 1000L / SAMPLE_RATE} ms tiếng"
                rawScores == null -> "thiếu dữ liệu: bản gốc chỉ có ${rawVoice.size * 1000L / SAMPLE_RATE} ms tiếng"
                else -> null
            }
            val rawDb = rmsDb(rawPart)
            val sepDb = rmsDb(sepPart)
            val (code, text) = advise(sepScores, bestOther, rawDb, sepDb, candidates.first())
            Segment(
                index, from, to, tail, rawDb, sepDb, rawVoice.size, sepVoice.size,
                rawScores, sepScores, nearest(rawScores), nearest(sepScores), bestOther, missing, code, text,
            )
        }
        return SegmentReport(
            candidates, segments, (System.nanoTime() - started) / 1e6, calls, memo.hits,
            windowSamples * 1000 / SAMPLE_RATE, stepSamples * 1000 / SAMPLE_RATE, minVoicedSamples * 1000 / SAMPLE_RATE,
        )
    }

    /** Nhận định THAM KHẢO cho người xem bảng; không dùng để giữ/bỏ hay đổi kết quả. */
    private fun advise(sep: List<Double>?, other: Match?, rawDb: Double, sepDb: Double, selected: VoiceProfile): Pair<String, String> {
        val own = sep?.firstOrNull()
        return when {
            own == null && sepDb - rawDb <= DROP_DB -> "removed" to "Tách gần như xóa hết đoạn này (giảm ${"%.0f".format(rawDb - sepDb)} dB): có thể là tiếng người khác hoặc im lặng."
            own == null -> "missing" to "Không đủ tiếng để so giọng."
            other != null && other.similarity - own > SpeakerCheck.MISMATCH_MARGIN ->
                "other" to "Bản đã tách giống ${other.profile.name} · ${other.profile.label} hơn ${selected.name}."
            own < LOW_SIMILARITY -> "low" to "Giống ${selected.name} thấp; có thể lẫn tiếng khác hoặc giọng bị méo."
            else -> "match" to "Giống ${selected.name}."
        }
    }

    companion object {
        const val VERSION = 1
        const val WINDOW_MS = 2000
        const val STEP_MS = 1000
        /** Dưới mức này phần có tiếng thì không chạy ECAPA (dùng cùng mốc với LeakGate). */
        val MIN_VOICED_MS = LeakGate.Config().ecapaMinMs
        /** Ngưỡng tham khảo, không ảnh hưởng quyết định thật. */
        val LOW_SIMILARITY = LeakGate.Config().similarityAccept
        const val DROP_DB = -20.0

        fun rmsDb(x: FloatArray): Double {
            var s = 0.0
            for (v in x) s += v.toDouble() * v
            return 20 * log10(sqrt(s / max(1, x.size)) + 1e-9)
        }
    }
}
