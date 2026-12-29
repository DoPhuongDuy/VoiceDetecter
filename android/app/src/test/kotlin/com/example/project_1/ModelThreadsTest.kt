package com.example.project_1

import com.example.project_1.models.SessionCache
import com.example.project_1.models.ThreadPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadPlanTest {
    @Test
    fun macDinhHaiLuongVadMotLuong() {
        val p = ThreadPlan()
        assertEquals(AppDefaults.SEPARATOR_THREADS, p.separator)
        assertEquals(AppDefaults.ENCODER_THREADS, p.encoder)
        assertEquals(2, p.threadsFor("separator_int8.onnx"))
        assertEquals(2, p.threadsFor("separator_fp32.onnx"))
        assertEquals(2, p.threadsFor(ThreadPlan.ENCODER))
        assertEquals(1, p.threadsFor(ThreadPlan.VAD))
    }

    @Test
    fun chinhDocLapVaGioiHanTheoSoCpu() {
        val p = ThreadPlan(separator = 3, encoder = 1)
        assertEquals(3, p.threadsFor("separator_int8.onnx"))
        assertEquals(1, p.threadsFor(ThreadPlan.ENCODER))
        assertEquals(ThreadPlan(8, 1), ThreadPlan(20, 0).clamped(8))
        assertEquals(ThreadPlan(1, 1), ThreadPlan(4, 4).clamped(1))
        assertEquals(ThreadPlan(1, 1), ThreadPlan(-3, 5).clamped(0))
    }
}

class SessionCacheTest {
    private class Fake(val name: String, val threads: Int) {
        var closed = false
    }

    private val created = ArrayList<Fake>()
    private val cache = SessionCache(
        cores = 8,
        create = { name, threads -> Fake(name, threads).also { created += it } },
        close = { it.closed = true },
    )

    @Test
    fun cungSoLuongThiDungLai() {
        val a = cache.get("separator_int8.onnx")
        assertSame(a, cache.get("separator_int8.onnx"))
        cache.useThreads(ThreadPlan())
        assertSame(a, cache.get("separator_int8.onnx"))
        assertEquals(1, created.size)
        assertEquals(2, a.threads)
    }

    @Test
    fun doiCaiDatGiuaPhienKhongDoiSessionDangChay() {
        cache.useThreads(ThreadPlan())
        val sep = cache.get("separator_int8.onnx")
        val enc = cache.get(ThreadPlan.ENCODER)
        // Người dùng đổi cài đặt trong lúc phiên đang chạy: chưa gọi useThreads nên vẫn dùng bản cũ.
        assertSame(sep, cache.get("separator_int8.onnx"))
        assertSame(enc, cache.get(ThreadPlan.ENCODER))
        assertTrue(created.none { it.closed })
    }

    @Test
    fun phienSauGiaiPhongBanCuTruocKhiNapBanMoi() {
        cache.useThreads(ThreadPlan())
        val oldSep = cache.get("separator_int8.onnx")
        val oldEnc = cache.get(ThreadPlan.ENCODER)
        val vad = cache.get(ThreadPlan.VAD, threads = 1)

        cache.useThreads(ThreadPlan(separator = 4, encoder = 2))
        assertTrue(oldSep.closed)
        val newSep = cache.get("separator_int8.onnx")
        assertNotSame(oldSep, newSep)
        assertEquals(4, newSep.threads)
        assertSame("ECAPA không đổi số luồng thì giữ nguyên", oldEnc, cache.get(ThreadPlan.ENCODER))
        assertSame("VAD luôn 1 luồng, không bị nạp lại", vad, cache.get(ThreadPlan.VAD, threads = 1))

        cache.useThreads(ThreadPlan(separator = 4, encoder = 2))
        assertTrue(!newSep.closed && !oldEnc.closed && !vad.closed)
    }

    @Test
    fun soLuongVuotSoCpuThiGioiHan() {
        cache.useThreads(ThreadPlan(separator = 50, encoder = 0))
        assertEquals(8, cache.get("separator_fp32.onnx").threads)
        assertEquals(1, cache.get(ThreadPlan.ENCODER).threads)
        assertEquals(1, cache.get(ThreadPlan.VAD, threads = 1).threads)
    }

    @Test
    fun doiBanSeparatorThiDongBanCu() {
        val int8 = cache.get("separator_int8.onnx")
        val fp32 = cache.get("separator_fp32.onnx")
        assertTrue(int8.closed)
        cache.useThreads(ThreadPlan())
        assertTrue(int8.closed)
        assertSame(fp32, cache.get("separator_fp32.onnx"))
    }

    @Test
    fun dongHetKhiThoatApp() {
        cache.get("separator_int8.onnx")
        cache.get("separator_fp32.onnx")
        cache.get(ThreadPlan.ENCODER)
        cache.closeAll()
        assertTrue(created.all { it.closed })
    }
}
