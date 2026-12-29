package com.example.project_1.enrollment

import com.example.project_1.audio.readWav
import com.example.project_1.audio.writeWav
import com.example.project_1.separation.AudioMath
import com.example.project_1.storage.VoiceProfile
import java.io.File

/** Bản thu đang xem xét: chưa lưu gì vào kho mẫu cho tới khi người dùng xác nhận. */
class EnrollDraft(
    val name: String,
    /** WAV gốc; mọi lần chạy lại đều đọc từ đây, và khi lưu thì chép nguyên byte. */
    val rawFile: File,
    val raw: FloatArray,
    val rawQuality: QualityReport,
    val rawEvalMs: Double,
    /** Mẫu cũ mà bản này lấy WAV gốc từ đó; null khi vừa thu. */
    val basedOn: String?,
    val result: EnrollResult,
    val debug: EnrollDebugState,
) {
    fun with(result: EnrollResult = this.result, debug: EnrollDebugState = this.debug) =
        EnrollDraft(name, rawFile, raw, rawQuality, rawEvalMs, basedOn, result, debug)

    fun toMap(): Map<String, Any?> = mapOf(
        "name" to name,
        "basedOn" to basedOn,
        "rawQuality" to rawQuality.toMap(),
        "rawEvalMs" to rawEvalMs,
        "verdict" to verdictFor(rawQuality, result.quality, result.advice, !result.canSave).toMap(),
        "debug" to debug.toMap(),
    ) + result.toMap()
}

/** Kết quả của một cấu hình trên bản thu. */
class EnrollResult(
    val config: EnrollConfig,
    val file: File,
    val quality: QualityReport,
    val embedding: FloatArray?,
    val blockReason: String?,
    val advice: List<Advice>,
    val stepMs: Map<String, Double>,
    val evalMs: Double,
    val embedMs: Double,
) {
    val canSave get() = blockReason == null && embedding != null

    fun toMap(): Map<String, Any?> = mapOf(
        "config" to config.toMap(),
        "quality" to quality.toMap(),
        "blockReason" to blockReason,
        "canSave" to canSave,
        "advice" to advice.map { it.toMap() },
        "stepMs" to stepMs,
        "evalMs" to evalMs,
        "embedMs" to embedMs,
    )
}

/**
 * Nối xử lý, đánh giá, ECAPA và Debug cho một bản thu đăng ký. Mọi hàm chạy trên cùng luồng xử lý.
 * Không biết gì về giao diện, micro hay kho mẫu.
 */
class Enroller(
    private val cache: File,
    private val processor: EnrollProcessor,
    private val evaluator: EnrollEvaluator,
    private val debugger: EnrollDebugger,
    private val embed: (FloatArray) -> FloatArray,
    /** Các mẫu đã lưu, để cảnh báo giống người khác. */
    private val saved: () -> List<VoiceProfile>,
) {
    @Volatile var draft: EnrollDraft? = null
        private set
    private var serial = 0

    /** Bản vừa thu từ micro. */
    fun record(name: String, samples: FloatArray, config: EnrollConfig): EnrollDraft {
        val file = next("raw")
        writeWav(file, samples)
        return begin(name, file, config, null, EnrollDebugState())
    }

    /** Mở lại WAV gốc của một mẫu đã lưu; tệp của mẫu đó chỉ được đọc. */
    fun open(profile: VoiceProfile, wav: File, config: EnrollConfig, debug: EnrollDebugState?): EnrollDraft {
        val file = next("raw")
        wav.copyTo(file, overwrite = true)
        return begin(profile.name, file, config, profile.id, debug?.afterReprocess() ?: EnrollDebugState())
    }

    /** Chạy cấu hình khác trên đúng WAV gốc. Đáp án và chữ STT gốc được giữ; không tự chạy Debug. */
    fun reprocess(config: EnrollConfig): EnrollDraft {
        val d = checkNotNull(draft) { "Chưa có bản thu nào" }
        val result = compute(d.name, d.raw, d.rawQuality, config)
        val old = d.result.file
        return d.with(result, d.debug.afterReprocess()).also {
            draft = it
            old.delete()
        }
    }

    /** Chỉ gọi khi người dùng bấm nút Debug. Chữ của bản gốc chỉ chép một lần. */
    fun debug(): EnrollDraft {
        val d = checkNotNull(draft) { "Chưa có bản thu nào" }
        val raw = d.debug.raw ?: debugger.run(d.raw)
        val processed = if (!d.result.config.anyOn) raw else debugger.run(readWav(d.result.file.inputStream()))
        val answer = d.debug.answer ?: raw.text.takeIf { it.isNotBlank() }
        return d.with(debug = EnrollDebugState(raw, processed, answer, d.debug.confirmed)).also { draft = it }
    }

    fun setAnswer(text: String): EnrollDraft {
        val d = checkNotNull(draft) { "Chưa có bản thu nào" }
        return d.with(debug = d.debug.withAnswer(text)).also { draft = it }
    }

    /** Bỏ bản nháp và tệp tạm của nó. */
    fun discard() {
        val d = draft ?: return
        draft = null
        d.rawFile.delete()
        d.result.file.delete()
    }

    private fun begin(name: String, file: File, config: EnrollConfig, basedOn: String?, debug: EnrollDebugState): EnrollDraft {
        try {
            // Đọc lại từ WAV để lần này và mọi lần chạy lại sau dùng đúng cùng một dữ liệu.
            val raw = readWav(file.inputStream())
            val started = System.nanoTime()
            val quality = evaluator.evaluate(raw, raw)
            val evalMs = (System.nanoTime() - started) / 1e6
            val next = EnrollDraft(name, file, raw, quality, evalMs, basedOn, compute(name, raw, quality, config), debug)
            discard()
            draft = next
            return next
        } catch (e: Throwable) {
            file.delete() // bản nháp trước (nếu có) vẫn còn nguyên
            throw e
        }
    }

    private fun compute(name: String, raw: FloatArray, rawQuality: QualityReport, config: EnrollConfig): EnrollResult {
        val p = processor.process(raw, config)
        var started = System.nanoTime()
        val quality = if (p.output === raw) rawQuality else evaluator.evaluate(p.filtered, p.output)
        val evalMs = (System.nanoTime() - started) / 1e6
        started = System.nanoTime()
        var problem: String? = null
        val embedding = try {
            embed(p.output).also { VoiceProfile.validate(it, "Mẫu vừa đăng ký") }
        } catch (e: Exception) {
            problem = "Không tạo được embedding hợp lệ: ${e.message}"
            null
        }
        val embedMs = (System.nanoTime() - started) / 1e6
        if (quality.speechSeconds < EnrollLimits.SPEECH_MIN_SECONDS) {
            problem = "Chỉ có %.1f giây lời, cần ít nhất %.0f giây để lưu.".format(java.util.Locale.ROOT, quality.speechSeconds, EnrollLimits.SPEECH_MIN_SECONDS)
        }
        val similar = embedding?.let { e ->
            saved().filter { !it.name.equals(name, ignoreCase = true) }
                .map { "${it.name} (${it.label})" to AudioMath.cosine(it.embedding, e) }
                .maxByOrNull { it.second }
                ?.takeIf { it.second >= EnrollLimits.SIMILAR_OTHER }
        }
        val file = next("processed")
        writeWav(file, p.output)
        return EnrollResult(config, file, quality, embedding, problem, adviceFor(rawQuality, quality, similar), p.stepMs, evalMs, embedMs)
    }

    private fun next(kind: String) = File(cache.apply { mkdirs() }, "enroll_${kind}_${++serial}.wav")
}
