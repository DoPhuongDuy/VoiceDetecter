package com.example.project_1

import com.example.project_1.separation.SAMPLE_RATE
import com.example.project_1.separation.SegmentProbe
import com.example.project_1.storage.VoiceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SegmentProbeTest {
    private fun unit(at: Int) = FloatArray(192) { if (it == at) 1f else 0f }
    private fun profile(id: String, at: Int) = VoiceProfile(id, "Người $id", "enroll_1", 0, 8.0, "mic", unit(at))
    private fun tone(seconds: Double, amp: Double, hz: Double = 300.0) =
        FloatArray((seconds * SAMPLE_RATE).toInt()) { (amp * sin(2 * PI * hz * it / SAMPLE_RATE)).toFloat() }
    private fun ms(samples: Int) = samples * 1000L / SAMPLE_RATE

    private val selected = profile("A", 0)
    private val other = profile("B", 1)

    /** ECAPA giả: âm to (biên độ > 0,4) là giọng B, nhỏ hơn là giọng A. */
    private var calls = 0
    private val fakeEmbed = { x: FloatArray ->
        calls++
        if ((x.maxOrNull() ?: 0f) > 0.4f) unit(1) else unit(0)
    }

    @Test
    fun cuaSo2GiayBuoc1GiayVaPhuPhanCuoi() {
        val probe = SegmentProbe(fakeEmbed)
        val w = probe.windows((5.5 * SAMPLE_RATE).toInt()).map { Triple(ms(it.first), ms(it.second), it.third) }
        assertEquals(
            listOf(Triple(0L, 2000L, false), Triple(1000L, 3000L, false), Triple(2000L, 4000L, false), Triple(3000L, 5000L, false), Triple(3500L, 5500L, true)),
            w,
        )
        assertEquals("vừa khít thì không thêm đoạn cuối", 3, probe.windows(4 * SAMPLE_RATE).size)
        assertEquals(listOf(Triple(0, 19200, false)), probe.windows(19200))
        assertTrue(probe.windows(0).isEmpty())
    }

    @Test
    fun soGiongMauChonVaMauKhacCungMoc() {
        val raw = tone(4.0, 0.5) // giọng B to
        val separated = tone(4.0, 0.3) // sau tách còn giọng A
        val r = SegmentProbe(fakeEmbed).run(raw, separated, selected, listOf(other, selected))
        assertEquals("mẫu chọn đứng đầu, không lặp", listOf("A", "B"), r.candidates.map { it.id })
        val s = r.segments.first()
        assertEquals(0.0, s.rawSimilarity!!, 1e-6)
        assertEquals(1.0, s.separatedSimilarity!!, 1e-6)
        assertEquals("B", s.rawNearest!!.profile.id)
        assertEquals("A", s.separatedNearest!!.profile.id)
        assertEquals("B", s.bestOther!!.profile.id)
        assertEquals(listOf(1.0, 0.0), s.separatedScores!!.map { Math.round(it * 1e6) / 1e6 })
        assertEquals("match", s.advisoryCode)
        assertNull(s.missing)
        assertEquals(20 * kotlin.math.log10(0.3 / 0.5), s.deltaDb, 0.05)
    }

    @Test
    fun tachRaGiongNguoiKhacThiNhanDinhKhac() {
        val r = SegmentProbe(fakeEmbed).run(tone(3.0, 0.5), tone(3.0, 0.5), selected, listOf(other))
        assertTrue(r.segments.all { it.advisoryCode == "other" })
        assertTrue(r.segments.first().advisoryText.contains("Người B"))
    }

    @Test
    fun banTachGanNhuImLangThiGhiThieuDuLieu() {
        val r = SegmentProbe(fakeEmbed).run(tone(3.0, 0.5), FloatArray(3 * SAMPLE_RATE), selected, listOf(other))
        val s = r.segments.first()
        assertNull(s.separatedSimilarity)
        assertNotNull(s.rawSimilarity)
        assertNotNull(s.missing)
        assertTrue(s.missing!!.startsWith("thiếu dữ liệu"))
        assertEquals("removed", s.advisoryCode)
        assertTrue(s.deltaDb < -100)
    }

    @Test
    fun khongEmbedLaiDoanGiongHet() {
        // Âm DC hằng số: mọi cửa sổ (và cả bản gốc lẫn bản tách) có phần có tiếng giống hệt nhau.
        val flat = FloatArray(6 * SAMPLE_RATE) { 0.2f }
        calls = 0
        val r = SegmentProbe(fakeEmbed).run(flat, flat.copyOf(), selected, listOf(other))
        assertEquals(5, r.segments.size)
        assertEquals(1, calls)
        assertEquals(1, r.embedCalls)
        assertEquals(2 * r.segments.size - 1, r.embedReused)
    }

    @Test
    fun lechDoDaiThiChiXetPhanChung() {
        val r = SegmentProbe(fakeEmbed).run(tone(5.0, 0.3), tone(3.0, 0.3), selected, emptyList())
        assertEquals(ms(3 * SAMPLE_RATE), r.segments.last().toMap()["endMs"])
        assertNull("không có mẫu khác thì không có bestOther", r.segments.first().bestOther)
    }

    @Test
    fun schemaCoDuKhoa() {
        val m = SegmentProbe(fakeEmbed).run(tone(2.5, 0.3), tone(2.5, 0.3), selected, listOf(other)).toMap()
        assertEquals(SegmentProbe.VERSION, m["version"])
        assertEquals(2000, m["windowMs"])
        assertEquals(1000, m["stepMs"])
        assertEquals(mapOf("id" to "A", "name" to "Người A", "label" to "enroll_1"), m["selected"])
        @Suppress("UNCHECKED_CAST")
        val seg = (m["segments"] as List<Map<String, Any?>>).first()
        for (key in listOf(
            "from", "to", "startMs", "endMs", "tail", "rawDb", "separatedDb", "deltaDb", "rawVoicedMs", "separatedVoicedMs",
            "rawSimilarity", "separatedSimilarity", "rawScores", "separatedScores", "rawNearest", "separatedNearest", "bestOther",
            "missing", "advisory",
        )) assertTrue("thiếu khóa $key", seg.containsKey(key))
        @Suppress("UNCHECKED_CAST")
        val advisory = seg["advisory"] as Map<String, Any?>
        assertEquals(setOf("code", "text"), advisory.keys)
    }
}
