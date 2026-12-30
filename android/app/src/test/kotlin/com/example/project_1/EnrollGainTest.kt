package com.example.project_1

import com.example.project_1.enrollment.EnrollConfig
import com.example.project_1.enrollment.EnrollProcessor
import com.example.project_1.separation.HighPass
import com.example.project_1.separation.InputGain
import com.example.project_1.separation.SAMPLE_RATE
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/** Khuếch đại trong phần đăng ký; chỉ dùng sóng sin tổng hợp. */
class EnrollGainTest {
    private val processor = EnrollProcessor(denoise = { it.copyOf() }, vad = { x -> FloatArray(x.size / 512) { 0.9f } })
    private fun sine(seconds: Double, amp: Double) =
        FloatArray((seconds * SAMPLE_RATE).toInt()) { (amp * sin(2 * PI * 300.0 * it / SAMPLE_RATE)).toFloat() }

    @Test
    fun tatThiGiongNhuTruoc() {
        val x = sine(1.0, 0.3)
        val r = processor.process(x, EnrollConfig(rmsGate = false))
        assertTrue("không bước nào thì là chính bản gốc", r.output === x)
        assertFalse(r.stepMs.containsKey("gain"))
    }

    @Test
    fun khuechDaiDungHeSoVaKhongCat() {
        val x = sine(1.0, 0.3)
        for (db in listOf(1, 6, 12, 18, 25, 40)) {
            val r = processor.process(x, EnrollConfig(rmsGate = false, gainDb = db))
            val k = 10.0.pow(db / 20.0).toFloat()
            assertTrue(r.stepMs.containsKey("gain"))
            for (i in x.indices step 97) assertEquals("$db dB mẫu $i", x[i] * k, r.output[i], 1e-6f)
            assertArrayEquals("đo chất lượng trên bản đã khuếch đại, chưa cắt im lặng", r.output, r.filtered, 0f)
        }
        val loud = processor.process(sine(1.0, 0.5), EnrollConfig(rmsGate = false, gainDb = 18)).output
        assertTrue("số thực vượt 1.0 vẫn giữ, không cắt", loud.maxOf { kotlin.math.abs(it) } > 3f)
    }

    @Test
    fun khuechDaiSauThongCaoTruocRnnoise() {
        val x = sine(1.0, 0.3)
        var seen: FloatArray? = null
        val p = EnrollProcessor(denoise = { seen = it.copyOf(); it.copyOf() }, vad = { FloatArray(it.size / 512) { 0.9f } })
        p.process(x, EnrollConfig(highPass = true, rnnoise = true, rmsGate = false, gainDb = 12))
        val expected = HighPass().process(x).let { hp -> FloatArray(hp.size) { hp[it] * 10.0.pow(12 / 20.0).toFloat() } }
        assertArrayEquals(expected, seen, 1e-6f)
    }

    @Test
    fun limiterGiongTachGiongKhongVuotDinh() {
        val quiet = sine(1.0, 0.3)
        val onlyLimiter = processor.process(quiet, EnrollConfig(rmsGate = false, limiter = true))
        assertTrue(onlyLimiter.stepMs.containsKey("limiter"))
        assertArrayEquals("tín hiệu nhỏ không bị đổi", quiet, onlyLimiter.output, 0f)
        for (db in listOf(0, 6, 12, 18, 33, 40)) {
            val r = processor.process(sine(1.0, 0.9), EnrollConfig(rmsGate = false, gainDb = db, limiter = true))
            assertTrue("$db dB: đỉnh ${r.output.maxOf { kotlin.math.abs(it) }}", r.output.maxOf { kotlin.math.abs(it) } <= InputGain.CEILING + 1e-6f)
        }
        val same = sine(1.0, 0.9)
        assertArrayEquals(
            "cùng thuật toán với Tách giọng",
            InputGain(12, true).process(same),
            processor.process(same, EnrollConfig(rmsGate = false, gainDb = 12, limiter = true)).output,
            0f,
        )
    }

    @Test
    fun luuVaDocLaiTuongThichMauCu() {
        val c = EnrollConfig(highPass = true, rnnoise = false, vad = true, rmsGate = true, gainDb = 12, limiter = true)
        assertEquals("mẫu cũ không ghi limiter thì tắt", false, EnrollConfig.fromMap(mapOf("gainDb" to 12)).limiter)
        assertTrue(c.label.contains("khuếch đại +12 dB → limiter"))
        assertTrue(EnrollConfig(rmsGate = false, limiter = true).anyOn)
        assertEquals(c, EnrollConfig.fromMap(c.toMap()))
        assertEquals("mẫu cũ không ghi khuếch đại thì là 0", 0, EnrollConfig.fromMap(mapOf("highPass" to true)).gainDb)
        assertEquals("mỗi nấc 1 dB", 7, EnrollConfig.fromMap(mapOf("gainDb" to 7)).gainDb)
        assertEquals("quá 40 thì giữ 40", 40, EnrollConfig.fromMap(mapOf("gainDb" to 90)).gainDb)
        assertEquals("SharedPreferences trả Int", 18, EnrollConfig.fromMap(mapOf("gainDb" to 18L)).gainDb)
        assertTrue(c.label.contains("khuếch đại +12 dB"))
        assertTrue(EnrollConfig(rmsGate = false, gainDb = 6).anyOn)
        assertEquals("16 tổ hợp bốn ô vẫn không khuếch đại", 16, EnrollConfig.all().count { it.gainDb == 0 })
    }
}
