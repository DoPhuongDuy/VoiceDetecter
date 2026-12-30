package com.example.project_1

import com.example.project_1.separation.AudioConvert
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class AudioConvertTest {
    private fun sine(hz: Double, rate: Int, seconds: Double, amp: Double = 0.5) =
        FloatArray((rate * seconds).toInt()) { (amp * sin(2 * PI * hz * it / rate)).toFloat() }

    /** RMS ở giữa, bỏ hai đầu (bộ lọc có hiệu ứng biên). */
    private fun midRms(x: FloatArray): Double {
        val from = x.size / 4
        val to = x.size * 3 / 4
        var s = 0.0
        for (i in from until to) s += x[i].toDouble() * x[i]
        return sqrt(s / (to - from))
    }

    /** Tần số ước lượng bằng số lần cắt qua 0 ở đoạn giữa. */
    private fun frequency(x: FloatArray, rate: Int): Double {
        val from = x.size / 4
        val to = x.size * 3 / 4
        var crossings = 0
        for (i in from + 1 until to) if ((x[i - 1] < 0f) != (x[i] < 0f)) crossings++
        return crossings / 2.0 / ((to - from).toDouble() / rate)
    }

    @Test
    fun cungTanSoThiGiuNguyen() {
        val x = sine(440.0, 16000, 0.5)
        assertArrayEquals(x, AudioConvert.resample(x, 16000, 16000), 0f)
    }

    @Test
    fun haTanSoGiuDungTanSoVaBienDo() {
        for (rate in listOf(48000, 44100, 22050, 32000)) {
            val x = sine(1000.0, rate, 2.0)
            val y = AudioConvert.resample(x, rate, 16000)
            assertEquals("$rate: độ dài", (x.size.toLong() * 16000 / rate).toInt(), y.size)
            assertEquals("$rate: tần số", 1000.0, frequency(y, 16000), 5.0)
            assertEquals("$rate: biên độ", 0.5 / sqrt(2.0), midRms(y), 0.01)
        }
    }

    @Test
    fun nangTanSoGiuDungTanSoVaBienDo() {
        val y = AudioConvert.resample(sine(1000.0, 8000, 2.0), 8000, 16000)
        assertEquals(32000, y.size)
        assertEquals(1000.0, frequency(y, 16000), 5.0)
        assertEquals(0.5 / sqrt(2.0), midRms(y), 0.01)
    }

    @Test
    fun haTanSoChanTiengTrenNyquistMoi() {
        // 12 kHz không biểu diễn được ở 16 kHz (Nyquist 8 kHz): phải bị lọc, không gập thành 4 kHz.
        val y = AudioConvert.resample(sine(12000.0, 48000, 1.0), 48000, 16000)
        val db = 20 * log10(midRms(y) / (0.5 / sqrt(2.0)))
        assertTrue("còn $db dB", db < -40)
    }

    @Test
    fun tanSoLaVanChayDuocVaDung() {
        // 11025 → 16000 có 640 pha; 7919 (số nguyên tố) vượt bảng pha nên dùng cách tính từng mẫu.
        for (rate in listOf(11025, 7919)) {
            val y = AudioConvert.resample(sine(500.0, rate, 1.5), rate, 16000)
            assertEquals("$rate", 500.0, frequency(y, 16000), 5.0)
            assertEquals("$rate", 0.5 / sqrt(2.0), midRms(y), 0.015)
        }
    }

    @Test
    fun gopKenhBangTrungBinh() {
        val stereo = floatArrayOf(1f, 0f, 0.5f, -0.5f, 0.2f, 0.4f)
        val mono = AudioConvert.toMono(stereo, 2)
        assertArrayEquals(floatArrayOf(0.5f, 0f, 0.3f), mono, 1e-6f)
        assertArrayEquals(stereo, AudioConvert.toMono(stereo, 1), 0f)
        assertEquals(1, AudioConvert.toMono(floatArrayOf(1f, 1f, 1f), 3).size)
    }

    @Test
    fun rongThiRaRong() {
        assertEquals(0, AudioConvert.resample(FloatArray(0), 44100, 16000).size)
        assertTrue(abs(AudioConvert.gcd(44100, 16000) - 100) == 0)
    }
}
