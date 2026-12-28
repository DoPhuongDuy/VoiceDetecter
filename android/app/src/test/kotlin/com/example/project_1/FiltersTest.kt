package com.example.project_1

import com.example.project_1.separation.Fir
import com.example.project_1.separation.HighPass
import com.example.project_1.separation.SAMPLE_RATE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class FiltersTest {
    private fun tone(hz: Double, seconds: Double = 1.0) =
        FloatArray((SAMPLE_RATE * seconds).toInt()) { (0.5 * sin(2 * PI * hz * it / SAMPLE_RATE)).toFloat() }

    /** RMS của nửa sau (bỏ phần đầu lúc bộ lọc còn đang ổn định). */
    private fun rms(x: FloatArray): Double {
        val tail = x.copyOfRange(x.size / 2, x.size)
        return sqrt(tail.sumOf { it.toDouble() * it } / tail.size)
    }

    @Test
    fun thongCaoCatTiengUVaGiuGiongNoi() {
        val low = tone(20.0)
        val voice = tone(1000.0)
        val lowRatio = rms(HighPass().process(low)) / rms(low)
        val voiceRatio = rms(HighPass().process(voice)) / rms(voice)
        assertTrue("20 Hz phải giảm mạnh, còn $lowRatio", lowRatio < 0.08)
        assertTrue("1 kHz phải giữ nguyên, còn $voiceRatio", voiceRatio > 0.98)
    }

    @Test
    fun thongCaoGiuTrangThaiGiuaCacKhoi() {
        val x = tone(300.0)
        val whole = HighPass().process(x)
        val hp = HighPass()
        val parts = hp.process(x.copyOfRange(0, 1000)) + hp.process(x.copyOfRange(1000, x.size))
        for (i in x.indices) assertEquals(whole[i], parts[i], 1e-6f)
    }

    @Test
    fun firDoiXungVaTreDungMotNuaSoHeSo() {
        // Phần bù trễ của RnNoise dựa vào: FIR 61 hệ số đối xứng, trễ 30 mẫu.
        val taps = Fir.lowPass(61, 7600.0 / 48000)
        assertEquals(1.0, taps.sum().toDouble(), 1e-5)
        for (i in 0 until 30) assertEquals(taps[i], taps[60 - i], 1e-7f)
        val fir = Fir(taps)
        val out = FloatArray(80) { i ->
            fir.push(if (i == 0) 1f else 0f)
            fir.output()
        }
        assertEquals(30, out.indices.maxBy { out[it] })
    }
}
