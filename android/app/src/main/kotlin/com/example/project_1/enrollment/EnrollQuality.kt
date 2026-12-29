package com.example.project_1.enrollment

import com.example.project_1.conversation.SileroVad
import com.example.project_1.separation.AudioMath
import com.example.project_1.separation.Fft
import com.example.project_1.separation.SAMPLE_RATE
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sqrt

/** Số đo của một nhánh (gốc hoặc sau xử lý). null = không đủ dữ liệu, lý do nằm ở các trường ...Note. */
class QualityReport(
    /** Độ dài và lời của phần đưa vào ECAPA. */
    val seconds: Double,
    val speechSeconds: Double,
    /** Các số dưới đây đo TRƯỚC khi cắt im lặng. */
    val rmsDb: Double?,
    val speechRmsDb: Double?,
    val peakDb: Double?,
    val clippingPercent: Double?,
    val windPercent: Double?,
    val snrDb: Double?,
    val snrNote: String?,
    /** Trung bình và thấp nhất của độ giống ECAPA giữa mọi cặp đoạn khoảng 3 giây lời. */
    val consistency: Double?,
    val consistencyMin: Double?,
    val consistencyChunks: Int,
    val consistencyNote: String?,
) {
    val speechRatio get() = if (seconds > 0) speechSeconds / seconds else 0.0

    fun toMap(): Map<String, Any?> = mapOf(
        "seconds" to seconds,
        "speechSeconds" to speechSeconds,
        "speechRatio" to speechRatio,
        "speechLevel" to EnrollLimits.speech(speechSeconds).name,
        "rmsDb" to rmsDb,
        "speechRmsDb" to speechRmsDb,
        "peakDb" to peakDb,
        "clippingPercent" to clippingPercent,
        "clippingLevel" to EnrollLimits.clipping(clippingPercent).name,
        "windPercent" to windPercent,
        "windLevel" to EnrollLimits.wind(windPercent).name,
        "snrDb" to snrDb,
        "snrLevel" to EnrollLimits.snr(snrDb).name,
        "snrNote" to snrNote,
        "consistency" to consistency,
        "consistencyMin" to consistencyMin,
        "consistencyChunks" to consistencyChunks,
        "consistencyLevel" to EnrollLimits.consistency(consistency).name,
        "consistencyNote" to consistencyNote,
    )
}

/** Chỉ chấm điểm, không sửa âm thanh và không tự loại đoạn nào. Không dùng STT. */
class EnrollEvaluator(
    private val vad: (FloatArray) -> FloatArray,
    private val embed: (FloatArray) -> FloatArray,
) {
    /** [filtered]: trước khi cắt im lặng; [output]: phần đưa vào ECAPA (có thể là cùng một mảng). */
    fun evaluate(filtered: FloatArray, output: FloatArray): QualityReport {
        val before = vad(filtered)
        val after = if (output === filtered) before else vad(output)
        val speech = BooleanArray(after.size) { after[it] >= EnrollLimits.SPEECH_PROB }
        val speechSeconds = speech.count { it } * FRAME.toDouble() / SAMPLE_RATE

        val power = framePower(filtered)
        val (snr, snrNote) = snr(power, before)
        val spoken = power.filterIndexed { i, _ -> before[i] >= EnrollLimits.SPEECH_PROB }
        val chunks = chunks(EnrollProcessor.takeFrames(output, speech))
        val pairs = if (chunks.size < 2) emptyList() else {
            val e = chunks.map(embed)
            e.indices.flatMap { a -> (a + 1 until e.size).map { b -> AudioMath.cosine(e[a], e[b]) } }
        }
        return QualityReport(
            seconds = output.size.toDouble() / SAMPLE_RATE,
            speechSeconds = speechSeconds,
            rmsDb = filtered.takeIf { it.isNotEmpty() }?.let { db(sqrt(it.sumOf { v -> v.toDouble() * v } / it.size)) },
            speechRmsDb = spoken.takeIf { it.isNotEmpty() }?.let { db(sqrt(it.average())) },
            peakDb = filtered.takeIf { it.isNotEmpty() }?.let { db(it.maxOf { v -> abs(v) }.toDouble()) },
            clippingPercent = filtered.takeIf { it.isNotEmpty() }?.let { 100.0 * it.count { v -> abs(v) >= CLIPPED } / it.size },
            windPercent = wind(filtered),
            snrDb = snr,
            snrNote = snrNote,
            consistency = pairs.takeIf { it.isNotEmpty() }?.average(),
            consistencyMin = pairs.minOrNull(),
            consistencyChunks = chunks.size,
            consistencyNote = if (pairs.isEmpty()) "cần ít nhất ${2 * CHUNK_SECONDS} giây lời để so các đoạn" else null,
        )
    }

    /** SNR ≈ (công suất lúc có lời − nền) / nền. Nền là các khung chắc chắn không có lời và cách lời một quãng. */
    private fun snr(power: DoubleArray, probs: FloatArray): Pair<Double?, String?> {
        val speech = ArrayList<Double>()
        val noise = ArrayList<Double>()
        for (i in probs.indices) {
            if (probs[i] >= EnrollLimits.SPEECH_PROB) speech += power[i]
            val around = maxOf(0, i - GUARD)..minOf(probs.size - 1, i + GUARD)
            if (around.all { probs[it] < EnrollLimits.NOISE_PROB }) noise += power[i]
        }
        if (speech.size < MIN_FRAMES) return null to "không đủ lời để ước lượng"
        if (noise.size < MIN_FRAMES) return null to "không đủ khoảng lặng để ước lượng tiếng nền"
        val n = maxOf(noise.average(), NOISE_FLOOR)
        val s = maxOf(speech.average() - n, 0.0)
        return (10 * log10(s / n + 1e-12)).coerceIn(-20.0, 60.0) to null
    }

    /** Phần trăm khung mà năng lượng dưới ~80 Hz chiếm đa số: dấu hiệu gió thổi vào micro hoặc tiếng ù. */
    private fun wind(x: FloatArray): Double? {
        val frames = x.size / FRAME
        if (frames < MIN_FRAMES) return null
        val re = FloatArray(FRAME)
        val im = FloatArray(FRAME)
        var windy = 0
        for (f in 0 until frames) {
            var mean = 0f
            for (i in 0 until FRAME) mean += x[f * FRAME + i]
            mean /= FRAME
            for (i in 0 until FRAME) re[i] = (x[f * FRAME + i] - mean) * window[i]
            im.fill(0f)
            fft.run(re, im)
            var low = 0.0
            var all = 0.0
            for (b in 1..FRAME / 2) {
                val e = re[b].toDouble() * re[b] + im[b].toDouble() * im[b]
                all += e
                if (b <= WIND_BINS) low += e
            }
            // all ứng với công suất trung bình × FRAME² × 0,375 / 2 (cửa sổ Hann, nửa phổ).
            val level = 10 * log10(all / (FRAME.toDouble() * FRAME * 0.1875) + 1e-12)
            if (level > WIND_MIN_DB && low / all > WIND_SHARE) windy++
        }
        return 100.0 * windy / frames
    }

    private fun framePower(x: FloatArray) = DoubleArray(x.size / FRAME) { f ->
        var e = 0.0
        for (i in f * FRAME until (f + 1) * FRAME) e += x[i].toDouble() * x[i]
        e / FRAME
    }

    /** Chia phần có lời thành các đoạn bằng nhau, mỗi đoạn từ 3 giây. */
    private fun chunks(speech: FloatArray): List<FloatArray> {
        val count = speech.size / (CHUNK_SECONDS * SAMPLE_RATE)
        if (count < 2) return List(count) { speech }
        val size = speech.size / count
        return List(count) { speech.copyOfRange(it * size, (it + 1) * size) }
    }

    companion object {
        private const val FRAME = SileroVad.FRAME
        private const val CHUNK_SECONDS = 3
        private const val GUARD = 3
        private const val MIN_FRAMES = 10 // 0,32 s
        private const val NOISE_FLOOR = 1e-9 // −90 dBFS, khoảng mức lượng tử của 16-bit
        private const val CLIPPED = 0.998f
        private const val WIND_BINS = 2 // 31 và 62 Hz
        private const val WIND_SHARE = 0.6
        private const val WIND_MIN_DB = -55.0
        private val window = FloatArray(FRAME) { (0.5 - 0.5 * cos(2 * PI * it / FRAME)).toFloat() }
        private val fft = Fft(FRAME)

        private fun db(v: Double) = 20 * log10(maxOf(v, 1e-5))
    }
}

/** Một lời khuyên hiện cho người dùng. */
class Advice(val level: Level, val text: String) {
    fun toMap(): Map<String, Any?> = mapOf("level" to level.name, "text" to text)
}

/** Đổi số đo thành lời khuyên. Chỉ cảnh báo; việc chặn lưu nằm ở [EnrollDraft.blockReason]. */
fun adviceFor(raw: QualityReport, processed: QualityReport, similar: Pair<String, Double>?): List<Advice> {
    val out = ArrayList<Advice>()
    fun add(level: Level, text: String) {
        if (level == Level.WARN || level == Level.BAD) out += Advice(level, text)
    }
    val f = { v: Double? -> "%.1f".format(java.util.Locale.ROOT, v) }
    add(EnrollLimits.speech(processed.speechSeconds), "Chỉ có ${f(processed.speechSeconds)} giây lời. Hãy thu lại và nói liên tục gần hết thời gian ghi âm.")
    if (processed.speechSeconds < raw.speechSeconds * 0.7) {
        out += Advice(Level.WARN, "Bộ xử lý làm mất ${f(raw.speechSeconds - processed.speechSeconds)} giây lời so với bản gốc. Thử tắt bớt một bước rồi chạy lại.")
    }
    add(EnrollLimits.snr(raw.snrDb), "Tiếng nền lớn so với giọng. Hãy thu ở chỗ yên hơn hoặc nói gần micro hơn.")
    add(EnrollLimits.clipping(raw.clippingPercent), "Âm thanh bị vỡ. Hãy nói nhỏ hơn hoặc để máy xa miệng hơn.")
    add(EnrollLimits.wind(processed.windPercent), "Có tiếng gió hoặc tiếng ù trầm. Hãy thu ở chỗ không có gió.")
    if (raw.speechRmsDb != null && raw.speechRmsDb < EnrollLimits.QUIET_SPEECH_DBFS) {
        out += Advice(Level.WARN, "Giọng thu được rất nhỏ. Hãy nói gần micro hơn.")
    }
    add(EnrollLimits.consistency(processed.consistency), "Các đoạn trong bản thu không thật giống cùng một giọng. Có thể có người khác nói chen hoặc nhiều tiếng ồn. Hãy thu lại khi chỉ có một mình bạn nói.")
    similar?.let { (who, s) ->
        out += Advice(Level.WARN, "Mẫu này giống mẫu của $who tới ${"%.2f".format(java.util.Locale.ROOT, s)}. Có thể lẫn giọng người đó, hoặc hai giọng khó phân biệt.")
    }
    return out
}

/** Nhận xét chung cho người dùng thường: một kết luận và các ý giải thích, không cần đọc bảng số đo. */
class Verdict(val level: Level, val title: String, val notes: List<Advice>) {
    fun toMap(): Map<String, Any?> = mapOf("level" to level.name, "title" to title, "notes" to notes.map { it.toMap() })
}

/**
 * Kết luận từ số đo gốc và sau xử lý. Mức chung là mức xấu nhất trong [advice] (cùng luật với trang chi tiết).
 * Tiếng nền chấm theo bản GỐC: RNNoise làm nền im đi nhưng không trả lại giọng đã bị ồn che.
 */
fun verdictFor(raw: QualityReport, processed: QualityReport, advice: List<Advice>, blocked: Boolean): Verdict {
    val f = { v: Double? -> "%.1f".format(java.util.Locale.ROOT, v) }
    val notes = ArrayList(advice)
    fun note(level: Level, text: String) { notes += Advice(level, text) }

    if (processed.consistency != null && raw.consistency != null && raw.consistency - processed.consistency > CONSISTENCY_DROP) {
        note(Level.WARN, "Sau xử lý, giọng kém đồng nhất hơn bản gốc. Thử tắt bớt một bước xử lý trong Cài đặt.")
    }
    val worst = notes.map { it.level }

    if (EnrollLimits.speech(processed.speechSeconds) == Level.GOOD && processed.speechSeconds >= raw.speechSeconds * 0.7) {
        note(Level.GOOD, "Đủ lời nói: bản gốc ${f(raw.speechSeconds)} giây, sau xử lý ${f(processed.speechSeconds)} giây.")
    }
    when (EnrollLimits.snr(raw.snrDb)) {
        Level.GOOD -> note(Level.GOOD, "Bản gốc ít tiếng nền.")
        Level.UNKNOWN -> note(Level.UNKNOWN, "Chưa đánh giá được tiếng nền: ${raw.snrNote}.")
        else -> if (processed.snrDb != null && processed.snrDb - raw.snrDb!! >= SNR_GAIN_DB) {
            note(Level.UNKNOWN, "Xử lý đã làm tiếng nền nhỏ đi nhiều, nhưng phần ồn lẫn vào giọng thì vẫn còn ảnh hưởng, nên vẫn chấm theo bản gốc.")
        }
    }
    if (EnrollLimits.wind(processed.windPercent) == Level.GOOD) {
        val before = EnrollLimits.wind(raw.windPercent)
        note(Level.GOOD, if (before == Level.WARN || before == Level.BAD) "Bản gốc có tiếng gió hoặc tiếng ù, xử lý đã lọc gần hết." else "Không có tiếng gió đáng kể.")
    }
    if (EnrollLimits.clipping(raw.clippingPercent) == Level.GOOD) note(Level.GOOD, "Âm thanh không bị vỡ.")
    when (EnrollLimits.consistency(processed.consistency)) {
        Level.GOOD -> note(Level.GOOD, "Cả bản thu nghe như cùng một giọng.")
        Level.UNKNOWN -> note(Level.UNKNOWN, "Chưa kiểm tra được giọng có đồng nhất không: ${processed.consistencyNote}.")
        else -> {}
    }

    val missing = raw.snrDb == null || processed.consistency == null
    val (level, title) = when {
        blocked -> Level.BAD to "Mẫu chưa dùng được"
        Level.BAD in worst -> Level.BAD to "Chất lượng kém, nên thu lại"
        Level.WARN in worst -> Level.WARN to "Dùng được nhưng chưa tốt"
        missing -> Level.WARN to "Chưa đủ dữ liệu để kết luận"
        else -> Level.GOOD to "Mẫu có chất lượng tốt"
    }
    return Verdict(level, title, notes)
}

private const val CONSISTENCY_DROP = 0.05
private const val SNR_GAIN_DB = 6.0
