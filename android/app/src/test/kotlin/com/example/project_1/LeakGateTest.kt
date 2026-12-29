package com.example.project_1

import com.example.project_1.conversation.AlignedTap
import com.example.project_1.conversation.FrameStats
import com.example.project_1.conversation.LeakGate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlignedTapTest {
    @Test
    fun layDungThuTuVaDem0KhiThieu() {
        val tap = AlignedTap(8)
        tap.push(floatArrayOf(1f, 2f, 3f))
        tap.push(floatArrayOf(4f, 5f))
        assertArrayEquals(floatArrayOf(1f, 2f), tap.take(2), 0f)
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 0f), tap.take(4), 0f)
        assertEquals(1, tap.underflows)
    }

    @Test
    fun boMauCuNhatKhiDayVaDemSoMauBo() {
        val tap = AlignedTap(4)
        tap.push(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))
        assertEquals(2, tap.dropped)
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 6f), tap.take(4), 0f)
    }
}

class LeakGateTest {
    private val frame = FloatArray(512) { 0.1f }

    /** Một câu: [n] khung có tiếng với tỉ lệ sau/trước [ratio] dB, mức sau [post] dBFS. */
    private fun utterance(gate: LeakGate, n: Int, ratio: Double, post: Double = -20.0, prob: Float = 0.9f) {
        repeat(3) { gate.observe(FrameStats(0.05f, -60.0, -40.0), frame) } // khung đệm im lặng
        gate.begin()
        repeat(n) { gate.observe(FrameStats(prob, post, post - ratio), frame) }
    }

    @Test
    fun giuNgayKhiGiuNangLuongKhongGoiEcapa() {
        val gate = LeakGate()
        utterance(gate, 60, ratio = -3.0)
        var called = false
        val v = gate.decide { called = true; 0.0 }
        assertTrue(v.accept)
        assertFalse(called)
    }

    @Test
    fun giongNhoNhungGiuNangLuongVanGiu() {
        // Nói nhỏ (-40 dBFS, dưới mọi ngưỡng tuyệt đối kiểu -25) nhưng REAL-TSE vẫn giữ năng lượng.
        val gate = LeakGate()
        utterance(gate, 40, ratio = -4.0, post = -40.0)
        assertTrue(gate.decide { 0.0 }.accept)
    }

    @Test
    fun cauNganNghiNgoThiUuTienGiu() {
        val gate = LeakGate()
        utterance(gate, 15, ratio = -11.0) // 480 ms, dưới ngưỡng 1 s của ECAPA; giống giọng đích bị chồng tiếng
        var called = false
        val v = gate.decide { called = true; 0.0 }
        assertTrue(v.accept)
        assertFalse(called)
    }

    @Test
    fun manhTiengLotNganThiBo() {
        // Mẩu tiếng lọt ngắn còn lại sau REAL-TSE (đo trên máy: -15 đến -18 dB).
        val gate = LeakGate()
        utterance(gate, 14, ratio = -15.0)
        var called = false
        val v = gate.decide { called = true; 1.0 }
        assertFalse(v.accept)
        assertFalse(called)
    }

    @Test
    fun cauNganBiGiamCucManhThiBo() {
        val gate = LeakGate()
        utterance(gate, 15, ratio = -30.0)
        assertFalse(gate.decide { 1.0 }.accept)
    }

    @Test
    fun cauDaiNghiNgoThiHoiEcapa() {
        val gate = LeakGate()
        utterance(gate, 60, ratio = -14.0) // chồng tiếng: tỉ lệ thấp vì trước có cả người khác
        val ok = gate.decide { 0.6 }
        assertTrue(ok.accept)
        assertEquals(0.6, ok.similarity!!, 1e-9)

        val gate2 = LeakGate()
        utterance(gate2, 60, ratio = -14.0)
        assertFalse(gate2.decide { 0.1 }.accept)
    }

    @Test
    fun khongDungEcapaThiChiDoSoLieu() {
        val gate = LeakGate()
        utterance(gate, 60, ratio = -14.0)
        val v = gate.decide(null)
        assertTrue(v.accept)
        assertNull(v.similarity)
        assertEquals(60 * 32, v.longestRunMs)
    }

    @Test
    fun rmsDb() {
        assertEquals(-20.0, FrameStats.rmsDb(FloatArray(100) { 0.1f }), 1e-6)
    }
}
