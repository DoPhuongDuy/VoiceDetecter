package com.example.project_1.storage

import android.content.SharedPreferences
import android.util.Log
import com.example.project_1.audio.writeWav
import com.example.project_1.models.SpeakerEncoder
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

/** Một mẫu giọng đã đăng ký: ai (name), lần đăng ký thứ mấy (label), và embedding 192 chiều. */
class VoiceProfile(
    val id: String,
    val name: String,
    val label: String,
    val createdAt: Long,
    val seconds: Double,
    val source: String,
    val embedding: FloatArray,
    /** Lúc đăng ký có lọc thông cao 80 Hz không (mẫu tạo trước khi có bộ lọc là không). */
    val highPass: Boolean = false,
) {
    /** Dấu nhận diện ngắn của embedding để đối chiếu trong log (không phải để bảo mật). */
    val fingerprint: String
        get() {
            var hash = 17
            for (v in embedding) hash = hash * 31 + v.toBits()
            return "norm=%.2f #%08x".format(Locale.ROOT, norm(embedding), hash)
        }

    fun toMap(): Map<String, Any?> = mapOf(
        "id" to id,
        "name" to name,
        "label" to label,
        "createdAt" to createdAt,
        "seconds" to seconds,
        "source" to source,
        "highPass" to highPass,
    )

    companion object {
        fun norm(x: FloatArray): Double {
            var s = 0.0
            for (v in x) s += v.toDouble() * v
            return sqrt(s)
        }

        /** Kiểm tra embedding hợp lệ trước khi dùng: đúng 192 chiều, không NaN, không toàn 0. */
        fun validate(embedding: FloatArray, what: String) {
            check(embedding.size == SpeakerEncoder.DIM) { "$what: embedding sai kích thước ${embedding.size}" }
            check(embedding.all { it.isFinite() }) { "$what: embedding có giá trị lỗi (NaN/Inf)" }
            check(norm(embedding) > 1e-3) { "$what: embedding rỗng" }
        }
    }
}

/**
 * Lưu nhiều mẫu giọng, mỗi mẫu một thư mục riêng nên không ghi đè nhau:
 * `profiles/<id>/profile.json`, `embedding.bin`, `enroll.wav` (bản ghi âm gốc lúc đăng ký),
 * và với mẫu mới: `enroll_processed.wav` (phần đưa vào ECAPA), `debug.json` (nếu đã chạy Debug).
 * Mẫu đang chọn được nhớ trong [prefs].
 */
class ProfileStore(root: File, private val prefs: SharedPreferences) {
    private val dir = File(root, "profiles").apply { mkdirs() }

    fun list(): List<VoiceProfile> =
        dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.mapNotNull { read(it) }?.sortedBy { it.createdAt }.orEmpty()

    fun get(id: String): VoiceProfile? = File(dir, id).takeIf { it.isDirectory }?.let { read(it) }

    var selectedId: String?
        get() = prefs.getString(SELECTED, null)
        set(value) = prefs.edit().putString(SELECTED, value).apply()

    /** Mẫu đang chọn; nếu mẫu đó đã bị xóa thì không có. */
    fun selected(): VoiceProfile? = selectedId?.let { get(it) }

    /** Thêm mẫu mới cho [name]; nhãn tự tăng (enroll_1, enroll_2...) theo số mẫu của người đó. */
    fun add(
        name: String,
        enroll: FloatArray?,
        seconds: Double,
        embedding: FloatArray,
        source: String,
        extra: Map<String, Any?> = emptyMap(),
    ): VoiceProfile {
        VoiceProfile.validate(embedding, "Mẫu mới của $name")
        val profile = newProfile(name, seconds, source, embedding, highPass = extra["highPass"] == true)
        val folder = File(dir, profile.id).apply { mkdirs() }
        writeEmbedding(folder, embedding)
        if (enroll != null) writeWav(File(folder, "enroll.wav"), enroll)
        File(folder, META).writeText(JSONObject(profile.toMap() + extra).toString(2))
        Log.i(TAG, "Đã lưu mẫu ${profile.id} (${profile.name}/${profile.label}) ${profile.fingerprint}")
        return profile
    }

    /**
     * Lưu một bản đăng ký thành mẫu MỚI: [raw] được chép nguyên byte thành enroll.wav, [processed] thành
     * enroll_processed.wav, kèm cấu hình và chất lượng trong profile.json, Debug (nếu có) trong debug.json.
     * Ghi xong hết vào thư mục tạm rồi mới đổi tên, nên không có mẫu dở dang và không đụng mẫu cũ.
     */
    fun addEnrollment(
        name: String,
        raw: File,
        processed: File,
        seconds: Double,
        embedding: FloatArray,
        extra: Map<String, Any?>,
        debug: Map<String, Any?>?,
    ): VoiceProfile {
        VoiceProfile.validate(embedding, "Mẫu mới của $name")
        val profile = newProfile(name, seconds, "mic", embedding, highPass = extra["highPass"] == true)
        val partial = File(dir, ".partial_${profile.id}")
        val folder = File(dir, profile.id)
        try {
            check(partial.mkdirs() && !folder.exists()) { "Không tạo được thư mục cho mẫu mới" }
            writeEmbedding(partial, embedding)
            raw.copyTo(File(partial, "enroll.wav"))
            processed.copyTo(File(partial, "enroll_processed.wav"))
            if (debug != null) File(partial, DEBUG).writeText(JSONObject(debug).toString(2))
            File(partial, META).writeText(JSONObject(profile.toMap() + extra).toString(2))
            check(partial.renameTo(folder)) { "Không lưu được mẫu mới" }
        } catch (e: Exception) {
            partial.deleteRecursively()
            throw e
        }
        Log.i(TAG, "Đã lưu mẫu ${profile.id} (${profile.name}/${profile.label}) ${profile.fingerprint}")
        return profile
    }

    /** Cấu hình đăng ký đã lưu trong mẫu; null với mẫu tạo trước khi có phần này. */
    fun enrollConfig(id: String): JSONObject? = json(id, META)?.optJSONObject("enrollConfig")

    fun debugInfo(id: String): JSONObject? = json(id, DEBUG)

    private fun json(id: String, file: String) = runCatching { JSONObject(File(File(dir, id), file).readText()) }.getOrNull()

    private fun writeEmbedding(folder: File, embedding: FloatArray) {
        val bytes = ByteBuffer.allocate(embedding.size * 4)
        embedding.forEach { bytes.putFloat(it) }
        File(folder, EMBEDDING).writeBytes(bytes.array())
    }

    private fun newProfile(name: String, seconds: Double, source: String, embedding: FloatArray, highPass: Boolean): VoiceProfile {
        val now = System.currentTimeMillis()
        val id = "spk_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(Date(now))
        val count = list().count { it.name.equals(name, ignoreCase = true) }
        return VoiceProfile(id, name, "enroll_${count + 1}", now, seconds, source, embedding, highPass)
    }

    /** Bản ghi âm lúc đăng ký của mẫu [id] (mẫu chuyển từ bản cũ thì không có). */
    fun audioFile(id: String): File? = File(dir, "$id/enroll.wav").takeIf { it.isFile }

    fun delete(id: String) {
        File(dir, id).deleteRecursively()
        if (selectedId == id) selectedId = list().lastOrNull()?.id
    }

    /** Chuyển file giọng cũ (một file duy nhất `my_voice.bin`) thành một mẫu tên "Tôi". */
    fun migrateLegacy(legacy: File) {
        if (!legacy.exists()) return
        try {
            if (legacy.length() == SpeakerEncoder.DIM * 4L) {
                val bytes = ByteBuffer.wrap(legacy.readBytes())
                val embedding = FloatArray(SpeakerEncoder.DIM) { bytes.getFloat() }
                val profile = add("Tôi", null, 0.0, embedding, "legacy")
                if (selectedId == null) selectedId = profile.id
            }
        } catch (e: Exception) {
            Log.w(TAG, "Không chuyển được mẫu cũ: ${e.message}")
        }
        legacy.delete()
    }

    private fun read(folder: File): VoiceProfile? = try {
        val meta = JSONObject(File(folder, META).readText())
        val bytes = ByteBuffer.wrap(File(folder, EMBEDDING).readBytes())
        val embedding = FloatArray(bytes.remaining() / 4) { bytes.getFloat() }
        VoiceProfile(
            id = meta.getString("id"),
            name = meta.getString("name"),
            label = meta.getString("label"),
            createdAt = meta.getLong("createdAt"),
            seconds = meta.optDouble("seconds", 0.0),
            source = meta.optString("source", "mic"),
            embedding = embedding,
            highPass = meta.optBoolean("highPass", false),
        )
    } catch (e: Exception) {
        Log.w(TAG, "Bỏ qua mẫu hỏng ${folder.name}: ${e.message}")
        null
    }

    private companion object {
        const val TAG = "Profiles"
        const val SELECTED = "selected_profile"
        const val META = "profile.json"
        const val EMBEDDING = "embedding.bin"
        const val DEBUG = "debug.json"
    }
}
