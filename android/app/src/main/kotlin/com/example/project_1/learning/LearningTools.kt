package com.example.project_1.learning

import org.json.JSONArray
import org.json.JSONObject

/**
 * Các lệnh Kho học tập cho Gemini (tool calling). Gemini chỉ chọn lệnh và đối tượng;
 * việc thêm / sửa / xóa thật sự do các hàm có cấu trúc ở đây làm, rồi trả kết quả cho Gemini báo lại.
 */
class LearningTools(
    private val store: LearningStore,
    /** Xác minh mô tả của người dùng có đúng là từ/câu đó không: (từ hoặc null, câu, mô tả) -> (khớp?, nghĩa thật). */
    private val verifier: ((String?, String, String, String) -> Pair<Boolean, String>)? = null,
    private val onNote: (String) -> Unit,
) {

    fun declarations(): List<JSONObject> = listOf(
        tool(
            ADD_WORD,
            "Thêm MỘT từ (hoặc cụm từ) tiếng Anh vào danh sách từ cần học. Chỉ gọi khi đã biết chắc từ nào: " +
                "lấy đúng nguyên văn từ trong câu đã xuất hiện ở cuộc trò chuyện (ví dụ người dùng nói 'từ có nghĩa đằng ấy' " +
                "trong câu 'Hello there!' thì word là 'there'). Không chắc thì hỏi lại người dùng, không gọi.",
            mapOf(
                "word" to str("Từ tiếng Anh, đúng như trong câu."),
                "meaning_vi" to str("Nghĩa tiếng Việt của từ theo đúng ngữ cảnh câu."),
                "example_sentence" to str("Câu tiếng Anh chứa từ đó (câu gốc trong cuộc trò chuyện)."),
                "example_translation_vi" to str("Nghĩa tiếng Việt của cả câu ví dụ."),
                "user_description" to str(DESCRIPTION_HELP),
            ),
            required = listOf("word", "meaning_vi"),
        ),
        tool(
            ADD_SENTENCE,
            "Thêm MỘT câu vào danh sách câu cần học. Chỉ gọi khi biết chắc câu nào (ví dụ 'câu có nghĩa chào đằng ấy' " +
                "là 'Hello there!'). Lấy đúng nguyên văn câu. Không chắc thì hỏi lại, không gọi.",
            mapOf(
                "sentence" to str("Câu nguyên văn (thường là tiếng Anh)."),
                "translation_vi" to str("Nghĩa tiếng Việt của câu."),
                "user_description" to str(DESCRIPTION_HELP),
            ),
            required = listOf("sentence"),
        ),
        tool(REMOVE_WORD, "Xóa một từ khỏi Kho học tập (cả đang học và đã học).", mapOf("word" to str("Từ cần xóa.")), listOf("word")),
        tool(REMOVE_SENTENCE, "Xóa một câu khỏi danh sách câu cần học.", mapOf("sentence" to str("Câu cần xóa, nguyên văn.")), listOf("sentence")),
        tool(MARK_LEARNED, "Đánh dấu một từ là đã học (chuyển sang danh sách từ đã học).", mapOf("word" to str("Từ.")), listOf("word")),
        tool(RELEARN, "Đưa một từ đã học trở lại danh sách cần học (bộ đếm làm lại từ 0). Chỉ khi người dùng chủ động yêu cầu.", mapOf("word" to str("Từ.")), listOf("word")),
        tool(
            LIST,
            "Lấy danh sách trong Kho học tập để đọc cho người dùng nghe.",
            mapOf("kind" to JSONObject().put("type", "string").put("enum", JSONArray(listOf("learning_words", "learned_words", "sentences")))),
            listOf("kind"),
        ),
        tool(WORD_INFO, "Xem một từ đã lưu: các nghĩa, câu ví dụ, tiến độ.", mapOf("word" to str("Từ.")), listOf("word")),
    )

    /** Hướng dẫn thêm cho lượt trả lời này: các từ đang học được chọn ngẫu nhiên để AI dùng nếu tự nhiên. */
    fun practiceInstruction(words: List<Word>): String? {
        if (words.isEmpty()) return null
        val list = words.joinToString(", ") { "\"${it.text}\"" }
        return "TỪ VỰNG LUYỆN TẬP cho lượt này: $list. Nếu bạn trả lời bằng tiếng Anh và hợp với nội dung, " +
            "hãy dùng tự nhiên một vài từ trong số này. Nếu không hợp thì bỏ qua, tuyệt đối không nhồi ép, không giải thích là đang luyện từ."
    }

    /** Thực thi một lệnh; luôn trả JSON có "ok" để Gemini biết thành công hay cần hỏi lại. */
    fun execute(name: String, args: JSONObject): JSONObject = try {
        when (name) {
            ADD_WORD -> addWord(args)
            ADD_SENTENCE -> addSentence(args)
            REMOVE_WORD -> withWord(args) { w ->
                store.edit { it.removeWord(w.id) }
                note("Đã xóa từ \"${w.text}\" khỏi Kho học tập")
                ok("removed", w)
            }
            REMOVE_SENTENCE -> {
                val text = args.optString("sentence")
                val s = store.read { it.findSentence(text) }
                if (s == null) fail("not_found", "Không có câu này trong kho. Hỏi lại người dùng câu nào.")
                else {
                    store.edit { it.removeSentence(s.id) }
                    note("Đã xóa câu \"${s.text}\"")
                    JSONObject().put("ok", true).put("result", "removed").put("sentence", s.text)
                }
            }
            MARK_LEARNED -> withWord(args) { w ->
                store.edit { it.setStatus(w.id, WordStatus.LEARNED) }
                note("Đã đánh dấu \"${w.text}\" là đã học")
                ok("learned", w)
            }
            RELEARN -> withWord(args) { w ->
                store.edit { it.setStatus(w.id, WordStatus.LEARNING) }
                note("Đã đưa \"${w.text}\" trở lại danh sách cần học")
                ok("learning", w)
            }
            LIST -> list(args.optString("kind"))
            WORD_INFO -> withWord(args) { w -> ok("info", w) }
            else -> fail("unknown_tool", "Không có lệnh $name")
        }
    } catch (e: Exception) {
        fail("error", e.message ?: "Lỗi")
    }

    private fun addWord(args: JSONObject): JSONObject {
        val word = LearningBook.cleanWord(args.optString("word"))
        val example = args.optString("example_sentence").trim()
        if (word.isEmpty()) return fail("unclear", "Chưa rõ từ nào. Hỏi lại người dùng.")
        // Chống lưu nhầm: có câu ví dụ thì từ phải nằm trong câu đó.
        if (example.isNotEmpty() && !LearningBook.contains(example, word)) {
            return fail("word_not_in_sentence", "Từ \"$word\" không có trong câu \"$example\". Hỏi lại người dùng muốn lưu từ nào.")
        }
        var meaning = args.optString("meaning_vi")
        check(args.optString("user_description"), word, example, args.optString("example_translation_vi"))?.let { (ok, actual) ->
            if (!ok) {
                return fail(
                    "meaning_mismatch",
                    "Trong câu \"$example\", \"$word\" nghĩa là \"$actual\", không khớp với điều người dùng nói. Chưa lưu gì. " +
                        "Hãy nói rõ cho người dùng và hỏi lại họ muốn lưu từ nào.",
                )
            }
            if (actual.isNotBlank()) meaning = actual
        }
        val result = store.edit {
            it.addWord(word, meaning, example, args.optString("example_translation_vi"))
        }
        val (code, message) = when (result.outcome) {
            AddWordOutcome.ADDED -> "added" to "Đã lưu từ \"${result.word.text}\" vào Từ cần học"
            AddWordOutcome.NEW_MEANING -> "new_meaning" to "Từ \"${result.word.text}\" đã có, đã thêm nghĩa mới"
            AddWordOutcome.EXISTS_LEARNING -> "already_learning" to "Từ \"${result.word.text}\" đã có trong Từ cần học"
            AddWordOutcome.EXISTS_LEARNED -> "already_learned" to "Từ \"${result.word.text}\" đã nằm trong Từ đã học"
        }
        note(message)
        return ok(code, result.word)
    }

    private fun addSentence(args: JSONObject): JSONObject {
        val text = args.optString("sentence").trim()
        if (LearningBook.sentenceKey(text).isEmpty()) return fail("unclear", "Chưa rõ câu nào. Hỏi lại người dùng.")
        var translation = args.optString("translation_vi")
        check(args.optString("user_description"), null, text, args.optString("translation_vi"))?.let { (ok, actual) ->
            if (!ok) {
                return fail(
                    "meaning_mismatch",
                    "Câu \"$text\" nghĩa là \"$actual\", không khớp với điều người dùng nói. Chưa lưu gì. Hãy hỏi lại người dùng câu nào.",
                )
            }
            if (translation.isBlank()) translation = actual
        }
        val result = store.edit { it.addSentence(text, translation) }
        val added = result.outcome == AddSentenceOutcome.ADDED
        note(if (added) "Đã lưu câu \"${result.sentence.text}\" vào Câu cần học" else "Câu \"${result.sentence.text}\" đã có trong kho")
        return JSONObject().put("ok", true).put("result", if (added) "added" else "already_saved")
            .put("sentence", result.sentence.text).put("translation_vi", result.sentence.translation)
    }

    /**
     * Khi người dùng mô tả bằng nghĩa (không nói thẳng từ/câu), hỏi lại Gemini để xác minh trước khi lưu.
     * Trả null nếu không cần xác minh. Lỗi mạng thì coi như không khớp (không lưu bừa).
     */
    private fun check(description: String, word: String?, sentence: String, translation: String): Pair<Boolean, String>? {
        val verify = verifier ?: return null
        val d = description.trim()
        if (d.isEmpty()) return null
        val named = word ?: sentence
        if (LearningBook.sentenceKey(d) == LearningBook.sentenceKey(named)) return null
        if (word != null && sentence.isBlank()) return false to ""
        return runCatching { verify(word, sentence, d, translation) }.getOrElse { false to "" }
    }

    private fun list(kind: String): JSONObject = store.read { b ->
        val items = when (kind) {
            "learned_words" -> b.words.filter { it.status == WordStatus.LEARNED }.map { it.text }
            "sentences" -> b.sentences.map { it.text }
            else -> b.words.filter { it.status == WordStatus.LEARNING }
                .map { "${it.text} (${it.uses}/${b.settings.usesToLearn})" }
        }
        JSONObject().put("ok", true).put("kind", kind).put("count", items.size).put("items", JSONArray(items.take(30)))
    }

    private fun withWord(args: JSONObject, action: (Word) -> JSONObject): JSONObject {
        val text = args.optString("word")
        val word = store.read { it.findWord(text) }
            ?: return fail("not_found", "Không có từ \"$text\" trong kho. Hỏi lại người dùng từ nào.")
        return action(word)
    }

    private fun ok(result: String, w: Word): JSONObject {
        val target = store.read { it.settings.usesToLearn }
        return JSONObject().put("ok", true).put("result", result).put("word", w.text)
            .put("status", w.status.name.lowercase()).put("progress", "${w.uses}/$target")
            .put("meanings", JSONArray(w.meanings.map { "${it.meaning}${if (it.example.isNotBlank()) " — ${it.example}" else ""}" }))
    }

    private fun fail(code: String, message: String) =
        JSONObject().put("ok", false).put("error", code).put("message", message)

    private fun note(message: String) = onNote(message)

    companion object {
        const val ADD_WORD = "add_word_to_learn"
        const val ADD_SENTENCE = "add_sentence_to_learn"
        const val REMOVE_WORD = "remove_word_from_learn"
        const val REMOVE_SENTENCE = "remove_sentence_from_learn"
        const val MARK_LEARNED = "mark_word_learned"
        const val RELEARN = "relearn_word"
        const val LIST = "list_learning_items"
        const val WORD_INFO = "get_word_info"

        private const val DESCRIPTION_HELP =
            "Nguyên văn cách người dùng nhắc tới mục này, ví dụ 'từ có nghĩa đằng ấy', 'câu vừa rồi', 'từ này'. " +
                "Nếu người dùng nói thẳng từ/câu thì ghi chính nó."

        /** Phần hướng dẫn thêm vào System Instruction để Gemini biết cách dùng Kho học tập. */
        const val SYSTEM_GUIDE =
            "KHO HỌC TẬP: người dùng đang học tiếng Anh. Họ có thể nhờ lưu từ, lưu câu, xóa, đánh dấu đã học, " +
                "xem danh sách, hỏi nghĩa, nói tự nhiên không theo mẫu cố định. Dùng các tool *_learn, mark_word_learned, " +
                "relearn_word, list_learning_items, get_word_info để thao tác; KHÔNG được nói là đã lưu/xóa nếu chưa gọi tool " +
                "hoặc tool trả ok=false. Xác định đúng từ/câu từ ngữ cảnh hội thoại (người dùng có thể mô tả bằng nghĩa tiếng Việt, " +
                "ví dụ 'từ có nghĩa đằng ấy', 'câu vừa rồi', 'từ này'). Nếu có nhiều khả năng hoặc chưa rõ, hãy hỏi lại ngắn gọn " +
                "trước, tuyệt đối không đoán. Luôn điền user_description. Nếu tool trả ok=false (ví dụ meaning_mismatch) thì nói rõ lý do và hỏi lại, không gọi lại với từ khác khi chưa hỏi. Sau khi tool chạy, báo kết quả cho người dùng thật ngắn bằng ngôn ngữ họ đang dùng."

        private fun str(description: String) = JSONObject().put("type", "string").put("description", description)

        private fun tool(name: String, description: String, properties: Map<String, JSONObject>, required: List<String>) =
            JSONObject().put("name", name).put("description", description).put(
                "parameters",
                JSONObject().put("type", "object").put("properties", JSONObject(properties as Map<*, *>))
                    .put("required", JSONArray(required)),
            )
    }
}
