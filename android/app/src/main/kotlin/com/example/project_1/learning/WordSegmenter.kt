package com.example.project_1.learning

import java.text.BreakIterator
import java.util.Locale

/**
 * Tách câu thành từng từ cho mọi thứ tiếng. Trên Android, java.text.BreakIterator dùng ICU có từ điển,
 * nên tách được cả tiếng viết liền không dấu cách (Nhật, Trung, Thái...): "こんにちは、お元気ですか"
 * -> こんにちは, お, 元気, です, か. Tiếng có dấu cách (Anh, Pháp, Việt...) vẫn tách theo từ như thường.
 */
object WordSegmenter {
    fun split(text: String): List<String> {
        val words = ArrayList<String>()
        val iterator = BreakIterator.getWordInstance(Locale.ROOT)
        iterator.setText(text)
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val token = LearningBook.cleanWord(text.substring(start, end))
            // Bỏ khoảng trắng và dấu câu; chỉ giữ đoạn có chữ hoặc số.
            if (token.isNotEmpty() && token.any { it.isLetterOrDigit() }) words += token
            start = end
            end = iterator.next()
        }
        return words
    }
}
