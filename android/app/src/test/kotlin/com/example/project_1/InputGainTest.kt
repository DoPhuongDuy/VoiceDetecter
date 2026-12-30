package com.example.project_1

import com.example.project_1.separation.InputGain
import com.example.project_1.separation.InputGainSettings
import com.example.project_1.separation.SAMPLE_RATE
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/** Chỉ dùng tín hiệu tổng hợp (sóng sin), không dùng giọng nói hay dữ liệu người dùng. */
class InputGainTest {
    private fun sine(seconds: Double, amp: Double, hz: Double = 440.0) =
        FloatArray((seconds * SAMPLE_RATE).toInt()) { (amp * sin(2 * PI * hz * it / SAMPLE_RATE)).toFloat() }

    private fun peak(x: FloatArray) = x.maxOf { abs(it) }

    @Test
    fun tatCaHaiThiKhongXuLy() {
        assertNull(InputGainSettings(gainOn = false, gainDb = 18, limiter = false).create())
        assertNull("bật khuếch đại 0 dB, tắt limiter cũng không xử lý", InputGainSettings(true, 0, false).create())
    }

    @Test
    fun chiKhuechDaiThiNhanDungVaKhongCat() {
        val x = sine(0.5, 0.4)
        val g = InputGainSettings(true, 12, false, restore = true).create()!!
        val y = g.process(x)
        val k = 10.0.pow(12 / 20.0).toFloat()
        for (i in x.indices) assertEquals(x[i] * k, y[i], 1e-6f)
        assertTrue("số thực vượt 1.0 vẫn giữ nguyên, không cắt", peak(y) > 1.5f)
        assertArrayEquals("bù lại đúng hệ số cố định", x, g.compensate(y), 1e-6f)
        assertEquals(0.0, g.stats()["limitedPercent"] as Double, 0.0)
    }

    @Test
    fun chiLimiterThiTinHieuNhoGiuNguyenTinHieuToKhongVuotDinh() {
        val quiet = sine(0.5, 0.5)
        val g = InputGainSettings(false, 18, true).create()!!
        assertEquals("tắt khuếch đại thì không nhân", 1f, g.linear)
        assertArrayEquals(quiet, g.process(quiet), 0f)
        val none = g.stats()["maxReductionDb"] as Double
        assertEquals(0.0, none, 0.0)
        assertTrue("không giảm thì ghi 0 dB, không phải -0 dB", 1.0 / none > 0)
        val loud = sine(0.5, 1.6)
        val y = g.process(loud)
        assertTrue("đỉnh ${peak(y)}", peak(y) <= InputGain.CEILING + 1e-6f)
        assertArrayEquals("không có hệ số cố định thì không bù", y, g.compensate(y), 0f)
        assertTrue(g.stats()["limitedPercent"] as Double > 0.0)
    }

    @Test
    fun khuechDaiCongLimiterKhongVuotDinhVaBuTheoHeSoCoDinh() {
        val x = sine(1.0, 0.5)
        val g = InputGainSettings(true, 18, true, restore = true).create()!!
        val y = g.process(x)
        assertTrue(peak(y) <= InputGain.CEILING + 1e-6f)
        val back = g.compensate(y)
        val k = 10.0.pow(18 / 20.0).toFloat()
        assertEquals(y[1234] / k, back[1234], 1e-7f)
        assertTrue("giảm tối đa phải > 0 dB", g.stats()["maxReductionDb"] as Double > 5.0)
    }

    @Test
    fun macDinhKhongTraVeMucGoc() {
        val x = sine(0.5, 0.1)
        val g = InputGainSettings(true, 20, false).create()!!
        assertTrue("mặc định không trả về", !g.restore)
        val y = g.process(x)
        assertTrue("bỏ tích thì giữ mức đã khuếch đại", g.compensate(y) === y)
        assertArrayEquals("phân tích vẫn đưa về thang gốc được", x, g.toOriginalScale(y), 1e-6f)
        val on = InputGainSettings(true, 20, false, restore = true).create()!!
        assertArrayEquals("tích thì trả về mức gốc", x, on.compensate(on.process(x)), 1e-6f)
    }

    @Test
    fun releaseTraGainVeTuTuKhongNhay() {
        val g = InputGain(gainDb = 0, limiter = true)
        g.process(sine(0.2, 2.0)) // đỉnh lớn làm limiter giảm mạnh
        val after = g.process(FloatArray(SAMPLE_RATE / 2) { 0.1f }) // sau đó tín hiệu nhỏ, hằng số
        // Gain hồi phục đơn điệu và không nhảy bậc lớn giữa hai mẫu liền nhau.
        for (i in 1 until after.size) {
            assertTrue("mẫu $i giảm", after[i] >= after[i - 1] - 1e-7f)
            assertTrue("mẫu $i nhảy", after[i] - after[i - 1] < 0.01f)
        }
        assertTrue("đầu đoạn còn đang giảm gain", after[0] < 0.09f)
        assertEquals("cuối đoạn đã hồi gần đủ", 0.1f, after.last(), 0.002f)
    }

    @Test
    fun xuLyTheoKhoiGiongXuLyCaDoan() {
        val x = sine(1.0, 0.9) + sine(0.5, 0.3)
        val whole = InputGain(12, true).process(x)
        val g = InputGain(12, true)
        val parts = listOf(0 until 800, 800 until 5000, 5000 until x.size).map { g.process(x.copyOfRange(it.first, it.last + 1)) }
        assertArrayEquals(whole, parts.reduce { a, b -> a + b }, 0f)
    }

    @Test
    fun khuechDai40DbCoLimiterVanKhongVuotDinh() {
        val g = InputGainSettings(true, 40, true).create()!!
        val y = g.process(sine(1.0, 0.5))
        assertTrue(y.maxOf { abs(it) } <= InputGain.CEILING + 1e-6f)
        val raw = InputGainSettings(true, 40, false).create()!!.process(sine(0.1, 0.005))
        assertEquals("40 dB không limiter: nhân đúng 100 lần, không cắt", 0.5f, raw.maxOf { abs(it) }, 0.01f)
    }

    @Test
    fun cacMucDbVaLamTron() {
        val expected = mapOf(0 to 1.0, 1 to 1.122, 6 to 1.995, 12 to 3.981, 18 to 7.943, 27 to 22.387, 40 to 100.0)
        for ((db, k) in expected) assertEquals("$db dB", k, InputGain(db, false).linear.toDouble(), 0.002)
        assertEquals("mỗi nấc 1 dB, không làm tròn", 7, InputGainSettings.snap(7))
        assertEquals(40, InputGainSettings.snap(40))
        assertEquals("quá 40 thì giữ 40", 40, InputGainSettings.snap(55))
        assertEquals(0, InputGainSettings.snap(-5))
        assertEquals(13, InputGainSettings(true, 13, false).effectiveDb)
        assertEquals(0, InputGainSettings(false, 12, true).effectiveDb)
    }

    @Test
    fun cauHinhGhiVaDocLaiQuaMap() {
        for (on in listOf(false, true)) for (lim in listOf(false, true)) for (r in listOf(false, true)) for (db in InputGainSettings.MIN_DB..InputGainSettings.MAX_DB) {
            val s = InputGainSettings(on, db, lim, r)
            val m = s.toMap()
            val back = InputGainSettings(m["on"] as Boolean, m["db"] as Int, m["limiter"] as Boolean, m["restore"] as Boolean)
            assertEquals(s, back)
        }
        assertNotNull(InputGainSettings(false, 0, true).create())
        assertEquals(mapOf("on" to false, "db" to 6, "limiter" to false, "restore" to false), InputGainSettings().toMap())
    }
}
