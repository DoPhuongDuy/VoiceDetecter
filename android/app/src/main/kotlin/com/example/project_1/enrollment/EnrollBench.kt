package com.example.project_1.enrollment

import android.content.SharedPreferences
import android.util.Log
import com.example.project_1.audio.readWav
import com.example.project_1.models.ModelStore
import com.example.project_1.models.StreamingSeparator
import com.example.project_1.monitoring.SystemStats
import com.example.project_1.separation.AudioMath
import com.example.project_1.separation.HighPass
import com.example.project_1.separation.SAMPLE_RATE
import com.example.project_1.storage.ProfileStore
import com.example.project_1.storage.SessionStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Bài đo cục bộ cho phần đăng ký, chỉ mở được ở bản debug qua ADB (xem MainActivity). Chỉ ĐỌC mẫu và
 * phiên đã lưu; kết quả ghi vào [out] (thư mục cache), không gửi gì ra ngoài.
 */
class EnrollBench(
    private val out: File,
    private val store: ModelStore,
    private val processor: EnrollProcessor,
    private val evaluator: EnrollEvaluator,
    private val debugger: EnrollDebugger,
    private val embed: (FloatArray) -> FloatArray,
    private val denoise: (FloatArray) -> FloatArray,
    private val profiles: ProfileStore,
    private val sessions: SessionStore,
    private val stats: SystemStats,
) {
    fun run(mode: String, prefs: SharedPreferences) {
        out.mkdirs()
        val cpu = ArrayList<Double>()
        val ram = ArrayList<Double>()
        stats.sample()
        val sampler = Executors.newSingleThreadScheduledExecutor()
        sampler.scheduleWithFixedDelay({
            val s = stats.sample()
            (s["appCpuPercent"] as Double?)?.let { cpu += it }
            ram += s["appRamMb"] as Double
        }, 500, 500, TimeUnit.MILLISECONDS)
        val started = System.nanoTime()
        val rows = try {
            when {
                mode == "configs" -> configs()
                mode == "store" -> storeCheck(prefs)
                mode.startsWith("sessions:") -> replay(mode.substringAfter(':').split(',').map { it.toInt() })
                else -> error("Không có bài đo $mode")
            }
        } finally {
            sampler.shutdownNow()
            sampler.awaitTermination(2, TimeUnit.SECONDS)
        }
        val summary = JSONObject()
            .put("mode", mode).put("seconds", (System.nanoTime() - started) / 1e9)
            .put("cpuAvg", cpu.average().takeIf { it.isFinite() }).put("cpuMax", cpu.maxOrNull())
            .put("ramAvg", ram.average().takeIf { it.isFinite() }).put("ramMax", ram.maxOrNull())
            .put("rows", rows)
        File(out, mode.substringBefore(':') + ".json").writeText(summary.toString(1))
        Log.i(TAG, "XONG $mode: %.1f s, CPU TB %.1f%%, RAM max %.0f MB".format((System.nanoTime() - started) / 1e9, cpu.average(), ram.maxOrNull() ?: 0.0))
    }

    /** 16 cấu hình trên WAV gốc của từng mẫu đã lưu. */
    private fun configs(): JSONArray {
        val rows = JSONArray()
        for (p in profiles.list()) {
            val raw = readWav((profiles.audioFile(p.id) ?: continue).inputStream())
            for (c in EnrollConfig.all()) {
                val row = JSONObject().put("profile", p.id).put("config", c.label)
                val t = System.nanoTime()
                val r = processor.process(raw, c)
                row.put("processMs", (System.nanoTime() - t) / 1e6).put("stepMs", JSONObject(r.stepMs))
                val t2 = System.nanoTime()
                row.put("quality", JSONObject(evaluator.evaluate(r.filtered, r.output).toMap())).put("evalMs", (System.nanoTime() - t2) / 1e6)
                val t3 = System.nanoTime()
                row.put("cosineToSaved", AudioMath.cosine(embed(r.output), p.embedding)).put("embedMs", (System.nanoTime() - t3) / 1e6)
                rows.put(row)
            }
        }
        return rows
    }

    /** Tách lại 9 phiên thu bằng micro đầu tiên bằng mẫu đang chọn, dựng theo từng cấu hình ([masks] theo EnrollConfig.all). */
    private fun replay(masks: List<Int>): JSONArray {
        val profile = checkNotNull(profiles.selected()) { "Chưa chọn mẫu" }
        val enroll = readWav(checkNotNull(profiles.audioFile(profile.id)).inputStream())
        val voices = masks.map { m ->
            val c = EnrollConfig.all()[m]
            c.label to embed(processor.process(enroll, c).output)
        }
        val rows = JSONArray()
        for (s in sessions.list().filter { it.meta.optString("source") == "mic" }.sortedBy { it.id }.take(9)) {
            val raw = s.raw()
            val mix = if (s.meta.optBoolean("highPass")) HighPass().process(raw) else raw
            for ((label, embedding) in voices) {
                val t = System.nanoTime()
                val separator = StreamingSeparator(store, "separator_int8.onnx", embedding)
                val parts = ArrayList<FloatArray>()
                for (at in mix.indices step BLOCK) parts += separator.push(mix.copyOfRange(at, minOf(at + BLOCK, mix.size)))
                parts += separator.finish()
                var voice = FloatArray(parts.sumOf { it.size })
                var at = 0
                for (x in parts) { x.copyInto(voice, at); at += x.size }
                if (s.meta.optBoolean("rnnoise")) voice = denoise(voice)
                val rtf = (System.nanoTime() - t) / 1e9 / (raw.size.toDouble() / SAMPLE_RATE)
                val voiced = AudioMath.keepVoiced(voice)
                val heard = if (voiced.size < SAMPLE_RATE) null else embed(voiced)
                val similarity = heard?.let { AudioMath.cosine(it, profile.embedding) }
                val own = heard?.let { AudioMath.cosine(it, embedding) }
                val text = debugger.run(voice)
                rows.put(
                    JSONObject().put("session", s.id).put("name", s.meta.optString("name")).put("config", label)
                        .put("seconds", raw.size.toDouble() / SAMPLE_RATE).put("rtf", rtf)
                        .put("similarityToSaved", similarity ?: JSONObject.NULL).put("similarityToOwn", own ?: JSONObject.NULL).put("voicedSeconds", voiced.size.toDouble() / SAMPLE_RATE)
                        .put("text", text.text).put("utterances", text.utterances)
                        .put("answer", if (s.meta.isNull("answer")) JSONObject.NULL else s.meta.optString("answer")),
                )
                Log.i(TAG, "${s.id} [$label] rtf=%.2f giống=%s".format(rtf, similarity))
            }
        }
        return rows
    }

    /** Lưu và đọc lại trên kho TẠM: mẫu cũ đọc được, mẫu mới không đè mẫu cũ, WAV gốc giống từng byte. */
    private fun storeCheck(prefs: SharedPreferences): JSONArray {
        val rows = JSONArray()
        fun check(what: String, ok: Boolean) {
            rows.put(JSONObject().put("check", what).put("ok", ok))
            Log.i(TAG, "${if (ok) "ĐẠT" else "HỎNG"}: $what")
        }
        val root = File(out, "store").apply { deleteRecursively() }
        val temp = ProfileStore(root, prefs)
        val real = checkNotNull(profiles.selected())
        val wav = checkNotNull(profiles.audioFile(real.id))
        // Mẫu kiểu cũ: chép nguyên thư mục thật sang kho tạm.
        wav.parentFile!!.copyRecursively(File(root, "profiles/${real.id}"))
        val old = temp.get(real.id)
        check("đọc được mẫu cũ, embedding y nguyên", old != null && old.embedding.contentEquals(real.embedding))
        val before = File(root, "profiles/${real.id}").listFiles()!!.associate { it.name to it.readBytes().contentHashCode() }
        val c = EnrollConfig(true, true, true, true)
        val done = processor.process(readWav(wav.inputStream()), c)
        val processed = File(out, "processed.wav").also { com.example.project_1.audio.writeWav(it, done.output) }
        val e = embed(done.output)
        val debug = EnrollDebugState(DebugBranch("gốc", 1.0, 1, 1.0, 1.0), null, "đáp án", true).toMap()
        val quality = evaluator.evaluate(done.filtered, done.output)
        val added = temp.addEnrollment(real.name, wav, processed, 8.0, e, mapOf("highPass" to true, "enrollConfig" to c.toMap(), "basedOn" to real.id, "quality" to mapOf("processed" to quality.toMap())), debug)
        val again = temp.get(added.id)
        check("mẫu mới đọc lại được, embedding y nguyên", again != null && again.embedding.contentEquals(e) && again.highPass)
        check("mẫu mới không ghi đè: có 2 mẫu, nhãn ${added.label}", temp.list().size == 2 && added.label != real.label)
        check("WAV gốc giống từng byte", temp.audioFile(added.id)!!.readBytes().contentEquals(wav.readBytes()))
        check("có WAV sau xử lý", File(root, "profiles/${added.id}/enroll_processed.wav").length() == processed.length())
        check("cấu hình đọc lại đúng", temp.enrollConfig(added.id)?.let { it.getBoolean("vad") && it.getBoolean("rnnoise") } == true)
        check("đáp án Debug đọc lại đúng", temp.debugInfo(added.id)?.getString("answer") == "đáp án")
        check("mẫu cũ không có cấu hình và Debug", temp.enrollConfig(real.id) == null && temp.debugInfo(real.id) == null)
        check("tệp của mẫu cũ không đổi", File(root, "profiles/${real.id}").listFiles()!!.associate { it.name to it.readBytes().contentHashCode() } == before)
        root.deleteRecursively()
        processed.delete()
        return rows
    }

    private companion object {
        const val TAG = "EnrollBench"
        const val BLOCK = 800
    }
}
