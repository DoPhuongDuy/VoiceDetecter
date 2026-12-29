package com.example.project_1.learning

import android.util.Log
import com.example.project_1.AppDefaults
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lưu Kho học tập xuống một file JSON trên máy (ghi qua file tạm rồi đổi tên, nên không hỏng
 * khi tắt app giữa chừng). Mọi thao tác đi qua [edit] / [read] nên an toàn khi gọi từ nhiều luồng.
 */
class LearningStore(private val file: File, private val onChanged: () -> Unit = {}) {
    private val book: LearningBook = load()

    @Synchronized
    fun <T> read(block: (LearningBook) -> T): T = block(book)

    /** Sửa dữ liệu, lưu xuống file, rồi báo giao diện tải lại. */
    fun <T> edit(block: (LearningBook) -> T): T {
        val result = synchronized(this) {
            val r = block(book)
            save()
            r
        }
        onChanged()
        return result
    }

    /** Toàn bộ dữ liệu cho giao diện. */
    fun snapshot(): Map<String, Any?> = read { b ->
        mapOf(
            "settings" to mapOf("wordsPerReply" to b.settings.wordsPerReply, "usesToLearn" to b.settings.usesToLearn),
            "words" to b.words.map { wordMap(it, b.settings.usesToLearn) },
            "sentences" to b.sentences.map { sentenceMap(it) },
        )
    }

    private fun save() {
        val json = JSONObject()
            .put("version", 1)
            .put("nextId", book.nextId)
            .put("settings", JSONObject().put("wordsPerReply", book.settings.wordsPerReply).put("usesToLearn", book.settings.usesToLearn))
            .put("words", JSONArray(book.words.map { w ->
                JSONObject()
                    .put("id", w.id).put("text", w.text).put("status", w.status.name).put("language", w.language)
                    .put("createdAt", w.createdAt).put("learnedAt", w.learnedAt ?: JSONObject.NULL)
                    .put("countedReplies", JSONArray(w.countedReplies.toList()))
                    .put("meanings", JSONArray(w.meanings.map { m ->
                        JSONObject().put("id", m.id).put("meaning", m.meaning).put("example", m.example)
                            .put("exampleVi", m.exampleVi).put("createdAt", m.createdAt)
                    }))
            }))
            .put("sentences", JSONArray(book.sentences.map { s ->
                JSONObject().put("id", s.id).put("text", s.text).put("translation", s.translation).put("language", s.language)
                    .put("context", s.context).put("createdAt", s.createdAt)
            }))
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        temp.writeText(json.toString())
        check(temp.renameTo(file) || run { file.delete(); temp.renameTo(file) }) { "Không ghi được Kho học tập" }
    }

    private fun load(): LearningBook {
        val b = LearningBook()
        if (!file.exists()) return b
        try {
            val json = JSONObject(file.readText())
            json.optJSONObject("settings")?.let {
                b.settings.wordsPerReply = it.optInt("wordsPerReply", AppDefaults.WORDS_PER_REPLY)
                b.settings.usesToLearn = it.optInt("usesToLearn", AppDefaults.USES_TO_LEARN)
            }
            val words = json.optJSONArray("words") ?: JSONArray()
            for (i in 0 until words.length()) {
                val w = words.getJSONObject(i)
                val meanings = w.optJSONArray("meanings") ?: JSONArray()
                val counted = w.optJSONArray("countedReplies") ?: JSONArray()
                b.words += Word(
                    id = w.getLong("id"),
                    text = w.getString("text"),
                    status = runCatching { WordStatus.valueOf(w.getString("status")) }.getOrDefault(WordStatus.LEARNING),
                    meanings = (0 until meanings.length()).map { j ->
                        val m = meanings.getJSONObject(j)
                        Meaning(m.getLong("id"), m.optString("meaning"), m.optString("example"), m.optString("exampleVi"), m.optLong("createdAt"))
                    }.toMutableList(),
                    countedReplies = LinkedHashSet((0 until counted.length()).map { counted.getString(it) }),
                    createdAt = w.optLong("createdAt"),
                    learnedAt = if (w.isNull("learnedAt")) null else w.optLong("learnedAt"),
                    language = w.optString("language"),
                )
            }
            val sentences = json.optJSONArray("sentences") ?: JSONArray()
            for (i in 0 until sentences.length()) {
                val s = sentences.getJSONObject(i)
                b.sentences += Sentence(
                    s.getLong("id"), s.getString("text"), s.optString("translation"), s.optString("context"),
                    s.optLong("createdAt"), s.optString("language"),
                )
            }
            val maxId = (b.words.flatMap { w -> listOf(w.id) + w.meanings.map { it.id } } + b.sentences.map { it.id }).maxOrNull() ?: 0
            b.nextId = maxOf(json.optLong("nextId", 1), maxId + 1)
        } catch (e: Exception) {
            // File hỏng: giữ bản lỗi để có thể cứu, và bắt đầu kho mới thay vì làm app không mở được.
            Log.e("LearningStore", "Không đọc được Kho học tập: ${e.message}")
            file.renameTo(File(file.path + ".broken-" + System.currentTimeMillis()))
        }
        return b
    }

    companion object {
        fun wordMap(w: Word, target: Int): Map<String, Any?> = mapOf(
            "id" to w.id,
            "text" to w.text,
            "status" to w.status.name.lowercase(),
            "uses" to w.uses,
            "target" to target,
            "createdAt" to w.createdAt,
            "learnedAt" to w.learnedAt,
            "language" to w.language,
            "meanings" to w.meanings.map {
                mapOf("id" to it.id, "meaning" to it.meaning, "example" to it.example, "exampleVi" to it.exampleVi)
            },
        )

        fun sentenceMap(s: Sentence): Map<String, Any?> = mapOf(
            "id" to s.id,
            "text" to s.text,
            "translation" to s.translation,
            "context" to s.context,
            "createdAt" to s.createdAt,
            "language" to s.language,
        )
    }
}
