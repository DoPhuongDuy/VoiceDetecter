package com.example.project_1.storage

import com.example.project_1.audio.readWav
import com.example.project_1.audio.writeWav
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Một phiên test đã lưu: âm thanh gốc, âm thanh đã tách và metadata. */
class SavedSession(val id: String, val meta: JSONObject, private val folder: File) {
    fun raw(): FloatArray = readWav(File(folder, RAW).inputStream())
    fun separated(): FloatArray = readWav(File(folder, SEPARATED).inputStream())

    internal companion object {
        const val RAW = "raw.wav"
        const val SEPARATED = "separated.wav"
        const val META = "meta.json"
    }
}

/**
 * Lưu từng phiên test vào `sessions/<thời điểm>_<người>/`: raw.wav (micro hoặc đoạn trộn),
 * separated.wav (sau tách) và meta.json (người đăng ký, model, điểm số...).
 */
class SessionStore(root: File) {
    private val dir = File(root, "sessions").apply { mkdirs() }

    fun save(raw: FloatArray, separated: FloatArray, meta: JSONObject): SavedSession {
        val now = System.currentTimeMillis()
        val profile = meta.optJSONObject("profile")
        val who = listOfNotNull(profile?.optString("name"), profile?.optString("label"))
            .joinToString("_").ifEmpty { "khong_ro" }.replace(Regex("[^\\p{L}\\p{N}_-]+"), "_")
        val id = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(now)) + "_" + who
        val folder = File(dir, id).apply { mkdirs() }
        writeWav(File(folder, SavedSession.RAW), raw)
        writeWav(File(folder, SavedSession.SEPARATED), separated)
        meta.put("id", id).put("createdAt", now)
        File(folder, SavedSession.META).writeText(meta.toString(2))
        return SavedSession(id, meta, folder)
    }

    fun list(): List<SavedSession> = dir.listFiles()?.filter { it.isDirectory }?.mapNotNull { folder ->
        runCatching { SavedSession(folder.name, JSONObject(File(folder, SavedSession.META).readText()), folder) }
            .getOrNull()
    }?.sortedByDescending { it.meta.optLong("createdAt") }.orEmpty()

    fun get(id: String): SavedSession? = File(dir, id).takeIf { it.isDirectory }?.let { folder ->
        SavedSession(id, JSONObject(File(folder, SavedSession.META).readText()), folder)
    }

    /** Đáp án của phiên (chữ đúng người dùng đã nói), lưu trong meta.json. Rỗng thì xóa. */
    fun setAnswer(id: String, text: String) {
        val file = File(File(dir, id), SavedSession.META)
        check(file.isFile) { "Không còn phiên $id" }
        val meta = JSONObject(file.readText())
        if (text.isBlank()) meta.remove("answer") else meta.put("answer", text.trim())
        file.writeText(meta.toString(2))
    }

    /** Ghi thêm một mục số liệu vào meta.json của phiên (ví dụ Debug ECAPA theo đoạn); âm thanh giữ nguyên. */
    fun setExtra(id: String, key: String, value: JSONObject) {
        val file = File(File(dir, id), SavedSession.META)
        check(file.isFile) { "Không còn phiên $id" }
        val meta = JSONObject(file.readText())
        meta.put(key, value)
        file.writeText(meta.toString(2))
    }

    /** Đặt tên dễ nhớ cho phiên (lưu trong meta.json; thư mục và tệp giữ nguyên). Tên rỗng thì bỏ tên. */
    fun rename(id: String, name: String) {
        val folder = File(dir, id)
        val file = File(folder, SavedSession.META)
        check(file.isFile) { "Không còn phiên $id" }
        val meta = JSONObject(file.readText())
        if (name.isBlank()) meta.remove("name") else meta.put("name", name.trim())
        file.writeText(meta.toString(2))
    }

    fun delete(id: String) {
        File(dir, id).deleteRecursively()
    }
}
