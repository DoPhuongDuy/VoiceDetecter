package com.example.project_1

import com.example.project_1.learning.AddSentenceOutcome
import com.example.project_1.learning.AddWordOutcome
import com.example.project_1.learning.LearningBook
import com.example.project_1.learning.WordStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LearningBookTest {
    private fun book() = LearningBook(clock = { 1000L })

    @Test
    fun luuCauVaKhongLuuTrung() {
        val b = book()
        val first = b.addSentence("That sounds like a great idea!", "Đó là một ý tưởng tuyệt vời!", "That sounds like a great idea! Let's do it.")
        assertEquals(AddSentenceOutcome.ADDED, first.outcome)
        // Khác hoa thường, dấu câu, khoảng trắng vẫn là cùng một câu.
        val again = b.addSentence("  that sounds like a GREAT idea ")
        assertEquals(AddSentenceOutcome.EXISTS, again.outcome)
        assertEquals(1, b.sentences.size)
        assertEquals("Đó là một ý tưởng tuyệt vời!", b.sentences[0].translation)
    }

    @Test
    fun chonTuTrongCauLuuNghiaVaCauGoc() {
        val b = book()
        val r = b.addWord("That", "Đó (chỉ điều vừa nói)", "That sounds like a great idea!", "Đó là một ý tưởng tuyệt vời!")
        assertEquals(AddWordOutcome.ADDED, r.outcome)
        val w = r.word
        assertEquals("That", w.text)
        assertEquals(WordStatus.LEARNING, w.status)
        assertEquals(0, w.uses)
        assertEquals("That sounds like a great idea!", w.meanings.single().example)
    }

    @Test
    fun khongTaoTuTrungVaGiuBoDem() {
        val b = book()
        b.addWord("idea", "ý tưởng", "great idea")
        b.countReply("r1", "What an idea.")
        val again = b.addWord("Idea!", "ý tưởng")
        assertEquals(AddWordOutcome.EXISTS_LEARNING, again.outcome)
        assertEquals(1, b.words.size)
        assertEquals(1, again.word.uses)
    }

    @Test
    fun tuNhieuNghiaGopVaoMotBanGhi() {
        val b = book()
        b.addWord("right", "bên phải", "Turn right.")
        val r = b.addWord("Right", "đúng", "You are right.")
        assertEquals(AddWordOutcome.NEW_MEANING, r.outcome)
        b.addWord("right", "quyền lợi", "It is your right.")
        assertEquals(1, b.words.size)
        assertEquals(listOf("bên phải", "đúng", "quyền lợi"), b.words[0].meanings.map { it.meaning })
        assertEquals("It is your right.", b.words[0].meanings[2].example)
    }

    @Test
    fun moiCauTraLoiChiTinhMotLanDuTuXuatHienNhieuLan() {
        val b = book()
        b.addWord("there", "đằng ấy")
        b.countReply("r1", "There, there. Hello there!")
        assertEquals(1, b.words[0].uses)
        // Cùng câu trả lời xử lý lại cũng không tính thêm.
        b.countReply("r1", "There, there. Hello there!")
        assertEquals(1, b.words[0].uses)
    }

    @Test
    fun chiTinhKhiTuThucSuXuatHienNguyenTu() {
        val b = book()
        b.addWord("there", "đằng ấy")
        b.countReply("r1", "Therefore we go.") // "there" chỉ là một phần của từ khác
        b.countReply("r2", "")
        assertEquals(0, b.words[0].uses)
    }

    @Test
    fun duBaCauTraLoiThiChuyenSangDaHoc() {
        val b = book()
        b.addWord("idea", "ý tưởng")
        assertTrue(b.countReply("r1", "Good idea.").learned.isEmpty())
        assertTrue(b.countReply("r2", "Another idea!").learned.isEmpty())
        val third = b.countReply("r3", "IDEA time")
        assertEquals(listOf("idea"), third.learned.map { it.text })
        assertEquals(WordStatus.LEARNED, b.words[0].status)
        // Đã học thì không đếm thêm và thêm lại cũng không đưa về đang học.
        b.countReply("r4", "idea")
        assertEquals(3, b.words[0].uses)
        assertEquals(AddWordOutcome.EXISTS_LEARNED, b.addWord("idea", "ý tưởng").outcome)
        assertEquals(WordStatus.LEARNED, b.words[0].status)
    }

    @Test
    fun nguongHocDoiDuocTrongCaiDat() {
        val b = book()
        b.settings.usesToLearn = 1
        b.addWord("hi", "chào")
        assertEquals(1, b.countReply("r1", "hi").learned.size)
    }

    @Test
    fun chonNgauNhienToiDaHaiTuDangHoc() {
        val b = book()
        listOf("a1", "b2", "c3", "d4").forEach { b.addWord(it, "x") }
        b.setStatus(b.findWord("d4")!!.id, WordStatus.LEARNED)
        repeat(20) { seed ->
            val picked = b.pickPractice(Random(seed))
            assertEquals(2, picked.size)
            assertTrue(picked.all { it.status == WordStatus.LEARNING })
            assertEquals(2, picked.map { it.id }.toSet().size)
        }
        b.settings.wordsPerReply = 0
        assertTrue(b.pickPractice().isEmpty())
    }

    @Test
    fun hocLaiThiDuaVeDangHocVaXoaBoDem() {
        val b = book()
        b.settings.usesToLearn = 1
        val w = b.addWord("idea", "ý tưởng").word
        b.countReply("r1", "idea")
        assertEquals(WordStatus.LEARNED, w.status)
        b.setStatus(w.id, WordStatus.LEARNING)
        assertEquals(WordStatus.LEARNING, w.status)
        assertEquals(0, w.uses)
        assertNull(w.learnedAt)
    }

    @Test
    fun suaTuKhongDuocTrungTuKhac() {
        val b = book()
        b.addWord("idea", "ý tưởng")
        val w = b.addWord("plan", "kế hoạch").word
        val error = runCatching { b.updateWord(w.id, "Idea", emptyList()) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertFalse(b.findWord("plan") == null)
    }

    @Test
    fun tachCauVaLamSachTu() {
        assertEquals(listOf("Hello there!", "How are you?", "Fine."), LearningBook.splitSentences("Hello there! How are you? Fine."))
        assertEquals("idea", LearningBook.cleanWord("\"idea!\""))
        assertEquals("don't", LearningBook.cleanWord("don't,"))
        assertTrue(LearningBook.contains("That's great", "that"))
    }
}

class LearningBookLanguageTest {
    @Test
    fun tiengVietLienDemTheoChuoiCon() {
        val b = LearningBook(clock = { 0L })
        b.addWord("こんにちは", "xin chào", "こんにちは、元気ですか。", "Xin chào, bạn khỏe không?", "ja")
        assertEquals("ja", b.words[0].language)
        b.countReply("r1", "[ja] こんにちは！今日はいい天気ですね。")
        assertEquals(1, b.words[0].uses)
        assertTrue(LearningBook.contains("我喜欢学习中文", "学习"))
    }

    @Test
    fun tachCauTiengNhatTrung() {
        assertEquals(listOf("こんにちは。", "元気ですか？", "はい！"), LearningBook.splitSentences("こんにちは。元気ですか？はい！"))
    }

    @Test
    fun ngonNguDuocBoSungKhiTuDaCoMaChuaBiet() {
        val b = LearningBook(clock = { 0L })
        b.addWord("bonjour", "xin chào")
        b.addWord("Bonjour", "xin chào", language = "fr")
        assertEquals("fr", b.words.single().language)
        val s = b.addSentence("Bonjour à tous", "Chào mọi người", language = "fr").sentence
        assertEquals("fr", s.language)
    }
}
