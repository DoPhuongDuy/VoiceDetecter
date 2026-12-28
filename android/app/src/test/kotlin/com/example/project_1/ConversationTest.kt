package com.example.project_1

import com.example.project_1.conversation.*
import com.example.project_1.separation.*

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordTest {
    @Test
    fun nhanTenDuy() {
        assertTrue(WakeWord.matches("Duy ơi, nói tiếp đi"))
        assertTrue(WakeWord.matches("ê duy"))
        assertTrue(WakeWord.matches("DUY!"))
        assertTrue(WakeWord.matches("Duy nhất là bạn đó Duy"))
    }

    @Test
    fun boQuaTuGhepVaTenKhac() {
        assertFalse(WakeWord.matches("Đây là cách duy nhất"))
        assertFalse(WakeWord.matches("Tư duy của bạn hay đấy"))
        assertFalse(WakeWord.matches("Cần duy trì thói quen"))
        assertFalse(WakeWord.matches("Duyên ơi"))
        assertFalse(WakeWord.matches("hôm nay trời đẹp"))
    }
}

class SegmenterTest {
    private val frame = FloatArray(SileroVad.FRAME) { 0.1f }

    /** Đưa [probs] vào; trả về từng câu ASR nhận được: (số khung âm thanh, có giữ không). */
    private fun run(segmenter: Segmenter, probs: List<Float>, events: MutableList<Segment> = ArrayList()): List<Pair<Int, Boolean>> {
        probs.forEach { segmenter.accept(frame, it) { e -> events += e } }
        val out = ArrayList<Pair<Int, Boolean>>()
        var count = -1
        for (e in events) when (e) {
            Segment.Start -> count = 0
            is Segment.Audio -> {
                assertTrue("Âm thanh phải nằm giữa Start và End", count >= 0)
                count++
            }
            is Segment.End -> {
                out += count to e.keep
                count = -1
            }
        }
        return out
    }

    @Test
    fun guiDuAmThanhVaDanhDauChoDung() {
        val s = Segmenter(silenceMs = 320) // 10 khung
        val out = run(s, List(5) { 0.05f } + List(20) { 0.9f } + List(12) { 0.05f })
        // 5 khung đệm trước + 20 khung nói + 10 khung im lặng đến lúc chốt; không mất khung nào
        assertEquals(listOf(35 to true), out)
        assertFalse(s.inSpeech)
    }

    @Test
    fun dauChotCauLaKhungCuoiCung() {
        val s = Segmenter(silenceMs = 320)
        val events = ArrayList<Segment>()
        run(s, List(20) { 0.9f } + List(10) { 0.05f }, events)
        assertTrue(events.first() === Segment.Start)
        assertTrue(events.last() is Segment.End)
    }

    @Test
    fun tiengDongQuaNganBiBo() {
        val s = Segmenter(silenceMs = 320)
        val out = run(s, List(3) { 0.9f } + List(15) { 0.05f })
        assertEquals(1, out.size)
        assertFalse(out[0].second)
    }

    @Test
    fun khongBatDauVoiMotKhungLe() {
        val s = Segmenter(silenceMs = 320)
        assertTrue(run(s, listOf(0.9f, 0.1f, 0.9f, 0.1f)).isEmpty())
        assertFalse(s.inSpeech)
    }

    @Test
    fun catCauQuaDai() {
        val s = Segmenter(silenceMs = 320)
        val out = run(s, List(700) { 0.9f })
        assertNotNull(out.firstOrNull())
        assertTrue(out.first().first <= 20 * 1000 / 32)
    }

    @Test
    fun resetChotCauDangDo() {
        val s = Segmenter(silenceMs = 320)
        val events = ArrayList<Segment>()
        run(s, List(10) { 0.9f }, events)
        assertTrue(s.inSpeech)
        s.reset { events += it }
        assertFalse(s.inSpeech)
        assertTrue((events.last() as Segment.End).keep)
        assertNull(run(s, List(12) { 0.05f }).firstOrNull())
    }
}

class LanguageTagTest {
    @Test
    fun tachMaNgonNgu() {
        assertEquals("en" to "Paris is the capital.", splitLanguage("[en] Paris is the capital."))
        assertEquals("vi" to "Thủ đô là Tokyo.", splitLanguage("  [vi]Thủ đô là Tokyo."))
        assertEquals("zh-Hans" to "你好", splitLanguage("[zh-Hans] 你好"))
    }

    @Test
    fun khongCoMaThiMacDinhTiengViet() {
        assertEquals("vi" to "Xin chào", splitLanguage("Xin chào"))
        assertEquals("vi" to "a [en] b", splitLanguage("a [en] b"))
    }
}

class SegmentEndTest {
    @Test
    fun baoSoKhungImLangCuoiCau() {
        val s = Segmenter(silenceMs = 320)
        val frame = FloatArray(SileroVad.FRAME)
        var end: Segment.End? = null
        (List(20) { 0.9f } + List(10) { 0.05f }).forEach { p -> s.accept(frame, p) { if (it is Segment.End) end = it } }
        assertEquals(10, end!!.silentFrames)
    }
}

class SegmentYieldTest {
    @Test
    fun nhuongMicroThiBoCauDangDo() {
        val s = Segmenter(silenceMs = 320)
        val frame = FloatArray(SileroVad.FRAME)
        val events = ArrayList<Segment>()
        List(20) { 0.9f }.forEach { p -> s.accept(frame, p) { events += it } }
        s.reset(discard = true) { events += it }
        assertFalse((events.last() as Segment.End).keep)
        assertFalse(s.inSpeech)
    }
}
