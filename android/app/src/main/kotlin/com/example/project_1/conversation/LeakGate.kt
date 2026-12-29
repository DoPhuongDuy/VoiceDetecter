package com.example.project_1.conversation

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Giữ các mẫu TRƯỚC REAL-TSE để lấy ra đúng đoạn khớp với mẫu SAU REAL-TSE.
 * REAL-TSE (và RNNoise) đã bù trễ: mẫu ra thứ n ứng với mẫu vào thứ n, chỉ là ra muộn hơn.
 * Vì vậy lấy lần lượt theo đúng số mẫu đã ra là khớp. Bộ đệm có giới hạn [capacity] mẫu.
 */
class AlignedTap(private val capacity: Int) {
    private val buffer = FloatArray(capacity)
    private var head = 0 // vị trí mẫu cũ nhất
    private var size = 0

    /** Số mẫu bị bỏ vì đầy (lẽ ra không xảy ra; nếu có thì đoạn khớp sẽ lệch). */
    var dropped = 0L
        private set

    /** Số lần lấy mà chưa đủ mẫu (đã đệm 0). */
    var underflows = 0L
        private set

    fun push(samples: FloatArray) {
        for (v in samples) {
            if (size == capacity) {
                head = (head + 1) % capacity
                size--
                dropped++
            }
            buffer[(head + size) % capacity] = v
            size++
        }
    }

    /** Lấy [n] mẫu cũ nhất (khớp với [n] mẫu sau REAL-TSE vừa dùng). */
    fun take(n: Int): FloatArray {
        val out = FloatArray(n)
        val available = minOf(n, size)
        for (i in 0 until available) out[i] = buffer[(head + i) % capacity]
        head = (head + available) % capacity
        size -= available
        if (available < n) underflows++
        return out
    }

    /** Như [take] rồi tính RMS (dBFS), nhưng không cấp phát mảng; thiếu mẫu thì coi phần thiếu là 0. */
    fun takeRmsDb(n: Int): Double {
        val available = minOf(n, size)
        var s = 0.0
        for (i in 0 until available) {
            val v = buffer[(head + i) % capacity]
            s += v.toDouble() * v
        }
        head = (head + available) % capacity
        size -= available
        if (available < n) underflows++
        return FrameStats.fromSumSquares(s, n)
    }

    fun reset() {
        head = 0
        size = 0
    }

    val buffered get() = size
}

/** Số liệu một khung VAD (32 ms): xác suất có tiếng, mức RMS sau và trước REAL-TSE (dBFS). */
class FrameStats(val prob: Float, val postDb: Double, val preDb: Double) {
    /** Sau trừ trước: giọng đích giữ được năng lượng (gần 0 dB), tiếng lọt bị giảm mạnh (rất âm). */
    val ratioDb get() = postDb - preDb

    companion object {
        fun rmsDb(x: FloatArray): Double = rmsDb(x, 0, x.size)

        /** RMS của x[from, to) mà không chép ra mảng mới. */
        fun rmsDb(x: FloatArray, from: Int, to: Int): Double {
            var s = 0.0
            for (i in from until to) s += x[i].toDouble() * x[i]
            return fromSumSquares(s, to - from)
        }

        fun fromSumSquares(sum: Double, n: Int) = 20 * log10(sqrt(sum / max(1, n)) + 1e-9)
    }
}

/** Kết luận cho một câu: giữ hay bỏ, vì sao, kèm số liệu để ghi log và hiệu chỉnh. */
class LeakVerdict(
    val accept: Boolean,
    val reason: String,
    val medianRatioDb: Double,
    val voicedMs: Int,
    val longestRunMs: Int,
    val peakPostDb: Double,
    val medianPreDb: Double,
    val similarity: Double? = null,
    val ecapaMs: Long? = null,
) {
    override fun toString() =
        "${if (accept) "GIỮ" else "BỎ"} ($reason) tỉ lệ=%.1f dB, có tiếng=%d ms, liền nhất=%d ms, đỉnh sau=%.1f dBFS, trước=%.1f dBFS%s"
            .format(
                medianRatioDb, voicedMs, longestRunMs, peakPostDb, medianPreDb,
                similarity?.let { ", ECAPA=%.2f (%d ms)".format(it, ecapaMs ?: 0) } ?: "",
            )
}

/**
 * Lọc tiếng người khác lọt qua REAL-TSE, theo từng câu (sau khi VAD chốt câu, trước khi gửi STT).
 *
 * Không dùng ngưỡng âm lượng tuyệt đối (giọng đích nói nhỏ hoặc cầm xa sẽ bị bỏ sót), mà dùng tỉ lệ
 * năng lượng sau/trước REAL-TSE trên các khung VAD có tiếng: giọng đích giữ được phần lớn năng lượng,
 * tiếng lọt bị REAL-TSE giảm mạnh. Chỉ khi nghi ngờ (tỉ lệ thấp, thường do chồng tiếng) và câu đủ dài
 * mới gọi ECAPA để so với mẫu giọng. Câu ngắn thì ưu tiên giữ, chỉ bỏ khi bị giảm cực mạnh.
 */
class LeakGate(private val config: Config = Config()) {
    class Config(
        /** Xác suất VAD từ mức này là khung có tiếng. */
        val voicedProb: Float = 0.5f,
        /** Trung vị tỉ lệ từ mức này trở lên: chắc chắn giọng đích, giữ ngay (không cần ECAPA). */
        val acceptRatioDb: Double = -8.0,
        /** Trung vị tỉ lệ thấp hơn mức này: REAL-TSE đã gần như xóa hết, coi là tiếng lọt. */
        val hardRejectDb: Double = -24.0,
        /**
         * Câu ngắn (không đủ cho ECAPA) có trung vị tỉ lệ từ mức này trở xuống thì bỏ. Đo trên máy: mẩu tiếng lọt
         * ngắn còn lại sau REAL-TSE ở khoảng -15 đến -18 dB; giọng đích -2 đến +1 dB khi nói một mình, khoảng -10 dB khi chồng tiếng.
         */
        val shortRejectDb: Double = -13.0,
        /** Đoạn có tiếng ít nhất chừng này mới đủ để ECAPA so giọng tin cậy. */
        val ecapaMinMs: Int = 1000,
        /** ECAPA giống mẫu giọng từ mức này thì giữ. */
        val similarityAccept: Double = 0.35,
        /** Số khung giữ lại trước khi VAD báo bắt đầu (khớp với 320 ms đệm của Segmenter). */
        val preRollFrames: Int = 10,
    )

    private val preRoll = ArrayDeque<Pair<FrameStats, FloatArray>>()
    private val utterance = ArrayList<Pair<FrameStats, FloatArray>>()
    private var active = false

    /** Gọi cho MỌI khung, trước khi đưa khung đó vào Segmenter. */
    fun observe(stats: FrameStats, audio: FloatArray) {
        if (active) {
            utterance += stats to audio
        } else {
            preRoll.addLast(stats to audio)
            if (preRoll.size > config.preRollFrames) preRoll.removeFirst()
        }
    }

    /** Segmenter vừa báo bắt đầu câu: lấy cả các khung đệm trước đó. */
    fun begin() {
        utterance.clear()
        utterance.addAll(preRoll)
        preRoll.clear()
        active = true
    }

    fun reset() {
        utterance.clear()
        preRoll.clear()
        active = false
    }

    /**
     * Quyết định giữ hay bỏ câu vừa chốt. [verify] tính độ giống mẫu giọng (ECAPA) từ âm thanh sau
     * REAL-TSE, trả null nếu không đủ tiếng; truyền null để chỉ đo số liệu, không gọi ECAPA.
     */
    fun decide(verify: ((FloatArray) -> Double?)?): LeakVerdict {
        val frames = utterance.toList()
        val voiced = frames.filter { it.first.prob >= config.voicedProb }.ifEmpty { frames }
        val ratios = voiced.map { it.first.ratioDb }.sorted()
        val median = ratios.getOrElse(ratios.size / 2) { 0.0 }
        val frameMs = FRAME_MS
        var run = 0
        var longest = 0
        for ((s, _) in frames) {
            run = if (s.prob >= config.voicedProb) run + 1 else 0
            longest = max(longest, run)
        }
        val voicedMs = voiced.size * frameMs
        val peakPost = voiced.maxOfOrNull { it.first.postDb } ?: -120.0
        val pre = voiced.map { it.first.preDb }.sorted()
        val medianPre = pre.getOrElse(pre.size / 2) { -120.0 }
        fun verdict(accept: Boolean, reason: String, sim: Double? = null, ms: Long? = null) =
            LeakVerdict(accept, reason, median, voicedMs, longest * frameMs, peakPost, medianPre, sim, ms)

        if (median >= config.acceptRatioDb) return verdict(true, "giữ năng lượng")
        val long = longest * frameMs >= config.ecapaMinMs
        if (!long || verify == null) {
            // Câu ngắn (hoặc không được dùng ECAPA): ưu tiên giữ để không mất lời nhỏ/ngắn của người dùng.
            if (median <= config.hardRejectDb) return verdict(false, "bị giảm cực mạnh")
            if (!long && median <= config.shortRejectDb) return verdict(false, "câu ngắn bị giảm mạnh")
            return verdict(true, if (long) "nghi ngờ, không kiểm ECAPA" else "câu ngắn, ưu tiên giữ")
        }
        val audio = joinAudio(frames.map { it.second })
        val started = System.nanoTime()
        val sim = verify(audio)
        val ms = (System.nanoTime() - started) / 1_000_000
        if (sim == null) {
            return if (median <= config.hardRejectDb) verdict(false, "bị giảm cực mạnh, không đủ tiếng cho ECAPA", null, ms)
            else verdict(true, "không đủ tiếng cho ECAPA, ưu tiên giữ", null, ms)
        }
        return if (sim >= config.similarityAccept) verdict(true, "ECAPA khớp", sim, ms)
        else verdict(false, "ECAPA không khớp", sim, ms)
    }

    companion object {
        const val FRAME_MS = 32

        private fun joinAudio(parts: List<FloatArray>): FloatArray {
            val out = FloatArray(parts.sumOf { it.size })
            var at = 0
            for (p in parts) {
                p.copyInto(out, at)
                at += p.size
            }
            return out
        }
    }
}
