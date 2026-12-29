package com.example.project_1.learning

import com.example.project_1.AppDefaults
import java.util.Locale
import kotlin.random.Random

/** Trạng thái một từ: đang học hoặc đã học. */
enum class WordStatus { LEARNING, LEARNED }

/** Một nghĩa của từ, kèm câu ví dụ (ngữ cảnh) mà nghĩa đó xuất hiện. */
class Meaning(
    val id: Long,
    var meaning: String,
    var example: String,
    var exampleVi: String,
    val createdAt: Long,
)

/**
 * Một từ trong Kho học tập. Mỗi từ chỉ có một bản ghi dù có nhiều nghĩa.
 * [countedReplies] là mã các câu trả lời AI đã chứa từ này (mỗi câu trả lời tính 1 lần).
 */
class Word(
    val id: Long,
    var text: String,
    var status: WordStatus,
    val meanings: MutableList<Meaning>,
    val countedReplies: LinkedHashSet<String>,
    val createdAt: Long,
    var learnedAt: Long? = null,
    /** Mã ngôn ngữ BCP-47 của từ (en, ja, fr...), dùng để phát âm đúng. Rỗng nếu chưa biết. */
    var language: String = "",
) {
    val key get() = LearningBook.wordKey(text)
    val uses get() = countedReplies.size
}

/** Một câu cần học, kèm bản dịch và ngữ cảnh (câu trả lời đầy đủ của AI). */
class Sentence(
    val id: Long,
    var text: String,
    var translation: String,
    var context: String,
    val createdAt: Long,
    /** Mã ngôn ngữ BCP-47 của câu. */
    var language: String = "",
) {
    val key get() = LearningBook.sentenceKey(text)
}

class LearningSettings(
    /** Số từ đang học được chọn ngẫu nhiên đưa vào mỗi lượt trả lời. */
    var wordsPerReply: Int = AppDefaults.WORDS_PER_REPLY,
    /** Số câu trả lời AI khác nhau có chứa từ để coi là đã học. */
    var usesToLearn: Int = AppDefaults.USES_TO_LEARN,
)

enum class AddWordOutcome { ADDED, NEW_MEANING, EXISTS_LEARNING, EXISTS_LEARNED }
enum class AddSentenceOutcome { ADDED, EXISTS }

class AddWordResult(val outcome: AddWordOutcome, val word: Word)
class AddSentenceResult(val outcome: AddSentenceOutcome, val sentence: Sentence)

/** Kết quả đếm một câu trả lời: các từ được cộng 1, và các từ vừa đủ ngưỡng chuyển sang đã học. */
class CountResult(val counted: List<Word>, val learned: List<Word>)

/**
 * Logic của Kho học tập, không phụ thuộc Android (test được trên JVM).
 * Không tự khóa luồng: nơi dùng (LearningStore) phải gọi tuần tự.
 */
class LearningBook(
    val settings: LearningSettings = LearningSettings(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val words = ArrayList<Word>()
    val sentences = ArrayList<Sentence>()
    var nextId = 1L

    private fun newId() = nextId++

    fun findWord(text: String): Word? = wordKey(text).takeIf { it.isNotEmpty() }?.let { k -> words.firstOrNull { it.key == k } }
    fun word(id: Long): Word? = words.firstOrNull { it.id == id }
    fun findSentence(text: String): Sentence? = sentenceKey(text).let { k -> sentences.firstOrNull { it.key == k } }
    fun sentence(id: Long): Sentence? = sentences.firstOrNull { it.id == id }

    /**
     * Thêm từ. Chưa có: tạo mới (đang học). Đã có: không tạo bản ghi trùng, không đổi trạng thái
     * hay bộ đếm; nếu là nghĩa mới thì thêm nghĩa và ngữ cảnh vào bản ghi hiện có.
     */
    fun addWord(
        text: String,
        meaning: String,
        example: String = "",
        exampleVi: String = "",
        language: String = "",
    ): AddWordResult {
        val clean = cleanWord(text)
        require(clean.isNotEmpty()) { "Từ rỗng" }
        val now = clock()
        val existing = findWord(clean)
        if (existing == null) {
            val word = Word(newId(), clean, WordStatus.LEARNING, ArrayList(), LinkedHashSet(), now, language = language.trim())
            if (meaning.isNotBlank() || example.isNotBlank()) {
                word.meanings += Meaning(newId(), meaning.trim(), example.trim(), exampleVi.trim(), now)
            }
            words += word
            return AddWordResult(AddWordOutcome.ADDED, word)
        }
        if (existing.language.isBlank() && language.isNotBlank()) existing.language = language.trim()
        val sameMeaning = existing.meanings.firstOrNull { meaningKey(it.meaning) == meaningKey(meaning) }
        if (meaning.isNotBlank() && sameMeaning == null) {
            existing.meanings += Meaning(newId(), meaning.trim(), example.trim(), exampleVi.trim(), now)
            return AddWordResult(AddWordOutcome.NEW_MEANING, existing)
        }
        // Cùng nghĩa nhưng câu ví dụ trước đó còn trống thì bổ sung, không tính là thêm mới.
        if (sameMeaning != null && sameMeaning.example.isBlank() && example.isNotBlank()) {
            sameMeaning.example = example.trim()
            sameMeaning.exampleVi = exampleVi.trim()
        }
        val outcome = if (existing.status == WordStatus.LEARNED) AddWordOutcome.EXISTS_LEARNED else AddWordOutcome.EXISTS_LEARNING
        return AddWordResult(outcome, existing)
    }

    /** Thêm câu cần học; câu đã có (không phân biệt hoa thường, dấu câu, khoảng trắng) thì không thêm. */
    fun addSentence(text: String, translation: String = "", context: String = "", language: String = ""): AddSentenceResult {
        val clean = text.trim()
        require(sentenceKey(clean).isNotEmpty()) { "Câu rỗng" }
        findSentence(clean)?.let { existing ->
            if (existing.translation.isBlank() && translation.isNotBlank()) existing.translation = translation.trim()
            if (existing.language.isBlank() && language.isNotBlank()) existing.language = language.trim()
            return AddSentenceResult(AddSentenceOutcome.EXISTS, existing)
        }
        val sentence = Sentence(newId(), clean, translation.trim(), context.trim(), clock(), language.trim())
        sentences += sentence
        return AddSentenceResult(AddSentenceOutcome.ADDED, sentence)
    }

    /**
     * Đếm một câu trả lời AI đã gửi thành công. Chỉ từ đang học thực sự xuất hiện trong [replyText]
     * mới được cộng, mỗi câu trả lời tối đa 1 lần cho mỗi từ ([replyId] đã đếm thì bỏ qua).
     * Đủ [LearningSettings.usesToLearn] câu trả lời khác nhau thì chuyển sang đã học.
     */
    fun countReply(replyId: String, replyText: String): CountResult {
        val counted = ArrayList<Word>()
        val learned = ArrayList<Word>()
        if (replyId.isBlank() || replyText.isBlank()) return CountResult(counted, learned)
        for (word in words) {
            if (word.status != WordStatus.LEARNING || replyId in word.countedReplies) continue
            if (!contains(replyText, word.text)) continue
            word.countedReplies += replyId
            counted += word
            if (word.uses >= settings.usesToLearn) {
                word.status = WordStatus.LEARNED
                word.learnedAt = clock()
                learned += word
            }
        }
        return CountResult(counted, learned)
    }

    /** Chọn ngẫu nhiên tối đa [LearningSettings.wordsPerReply] từ đang học cho lượt trả lời này. */
    fun pickPractice(random: Random = Random.Default): List<Word> =
        words.filter { it.status == WordStatus.LEARNING }.shuffled(random).take(settings.wordsPerReply.coerceAtLeast(0))

    fun removeWord(id: Long) = words.removeAll { it.id == id }
    fun removeSentence(id: Long) = sentences.removeAll { it.id == id }

    /** Đổi trạng thái theo yêu cầu người dùng. Học lại thì xóa bộ đếm để bắt đầu lại từ 0. */
    fun setStatus(id: Long, status: WordStatus): Word? {
        val word = word(id) ?: return null
        if (word.status == status) return word
        word.status = status
        if (status == WordStatus.LEARNED) {
            word.learnedAt = clock()
        } else {
            word.learnedAt = null
            word.countedReplies.clear()
        }
        return word
    }

    /** Sửa một từ; đổi chữ thành một từ đã có khác thì từ chối để không tạo bản ghi trùng. */
    fun updateWord(id: Long, text: String, meanings: List<Triple<String, String, String>>): Word {
        val word = checkNotNull(word(id)) { "Không còn từ này" }
        val clean = cleanWord(text)
        require(clean.isNotEmpty()) { "Từ rỗng" }
        val other = findWord(clean)
        require(other == null || other.id == id) { "Từ \"$clean\" đã có trong kho" }
        word.text = clean
        val now = clock()
        word.meanings.clear()
        meanings.filter { it.first.isNotBlank() || it.second.isNotBlank() }.forEach { (m, ex, exVi) ->
            word.meanings += Meaning(newId(), m.trim(), ex.trim(), exVi.trim(), now)
        }
        return word
    }

    fun updateSentence(id: Long, text: String, translation: String): Sentence {
        val sentence = checkNotNull(sentence(id)) { "Không còn câu này" }
        val other = findSentence(text)
        require(other == null || other.id == id) { "Câu này đã có trong kho" }
        sentence.text = text.trim()
        sentence.translation = translation.trim()
        return sentence
    }

    companion object {
        private val edge = Regex("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$")

        /** Bỏ dấu câu ở hai đầu ("idea!" -> "idea"), giữ dấu nháy/gạch nối bên trong ("don't", "well-known"). */
        fun cleanWord(text: String): String = text.trim().replace(edge, "").replace(Regex("\\s+"), " ")

        fun wordKey(text: String) = cleanWord(text).lowercase(Locale.ROOT)

        fun sentenceKey(text: String): String =
            text.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        private fun meaningKey(text: String) = text.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        /** Chữ của các thứ tiếng viết liền không có dấu cách (Hán, Nhật, Thái, Lào, Khmer, Myanmar). */
        private val noSpaceScript = Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsThai}\\p{IsLao}\\p{IsKhmer}\\p{IsMyanmar}]")

        /**
         * [text] có chứa nguyên từ [word] không (không phân biệt hoa thường). Với thứ tiếng có dấu cách,
         * không tính khi chỉ là một phần của từ khác; với tiếng viết liền (Nhật, Trung, Thái...) thì so chuỗi con.
         */
        fun contains(text: String, word: String): Boolean {
            val w = cleanWord(word)
            if (w.isEmpty()) return false
            if (noSpaceScript.containsMatchIn(w)) return text.contains(w, ignoreCase = true)
            val pattern = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
            return pattern.containsMatchIn(text)
        }

        /** Tách câu trả lời thành từng câu (theo . ! ? … và 。！？ của tiếng Nhật/Trung). */
        fun splitSentences(text: String): List<String> =
            text.split(Regex("(?<=[.!?…])\\s+|(?<=[。！？])\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
    }
}
