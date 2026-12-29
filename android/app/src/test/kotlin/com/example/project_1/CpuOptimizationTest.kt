package com.example.project_1

import com.example.project_1.conversation.AlignedTap
import com.example.project_1.conversation.FrameStats
import com.example.project_1.enrollment.AnalysisMemo
import com.example.project_1.monitoring.DeviceCpu
import com.example.project_1.monitoring.StatsFanout
import com.example.project_1.separation.SampleFifo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SampleFifoTest {
    /** So với cách cũ (mảng += khối, copyOfRange) qua nhiều thao tác ngẫu nhiên: cùng thứ tự, cùng giá trị. */
    @Test
    fun giongCachCuQuaNhieuThaoTacNgauNhien() {
        val random = Random(7)
        val fifo = SampleFifo(16)
        var naive = FloatArray(0)
        var next = 0f
        repeat(5000) {
            when (random.nextInt(4)) {
                0, 1 -> {
                    val block = FloatArray(random.nextInt(0, 900)) { next++ }
                    fifo.append(block)
                    naive += block
                }
                2 -> {
                    val n = random.nextInt(0, naive.size + 1)
                    assertArrayEquals(naive.copyOfRange(0, n), fifo.take(n), 0f)
                    naive = naive.copyOfRange(n, naive.size)
                }
                else -> {
                    val n = random.nextInt(0, naive.size + 1)
                    fifo.drop(n)
                    naive = naive.copyOfRange(n, naive.size)
                }
            }
            assertEquals(naive.size, fifo.size)
            if (naive.isNotEmpty()) {
                assertEquals(naive[0], fifo[0], 0f)
                assertEquals(naive.last(), fifo[naive.size - 1], 0f)
            }
        }
    }

    @Test
    fun clearVaDropQuaSoMauThiRong() {
        val fifo = SampleFifo()
        fifo.append(floatArrayOf(1f, 2f, 3f))
        fifo.drop(10)
        assertEquals(0, fifo.size)
        fifo.append(floatArrayOf(4f))
        fifo.clear()
        assertEquals(0, fifo.size)
        fifo.append(floatArrayOf(5f, 6f))
        assertArrayEquals(floatArrayOf(5f, 6f), fifo.take(2), 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun layQuaSoMauThiBaoLoi() {
        SampleFifo().apply { append(floatArrayOf(1f)) }.take(2)
    }

    @Test
    fun khungLayRaKhongBiGhiDeKhiThemTiep() {
        val fifo = SampleFifo(16)
        fifo.append(FloatArray(12) { it.toFloat() })
        val frame = fifo.take(8)
        repeat(20) { fifo.append(FloatArray(10) { -1f }) }
        assertArrayEquals(FloatArray(8) { it.toFloat() }, frame, 0f)
    }
}

class AlignedTapRmsTest {
    @Test
    fun takeRmsDbGiongTakeRoiTinhRms() {
        val random = Random(3)
        val a = AlignedTap(2000)
        val b = AlignedTap(2000)
        repeat(50) {
            val block = FloatArray(random.nextInt(100, 700)) { random.nextFloat() - 0.5f }
            a.push(block)
            b.push(block)
            val n = random.nextInt(1, 900)
            assertEquals(FrameStats.rmsDb(a.take(n)), b.takeRmsDb(n), 1e-9)
            assertEquals(a.buffered, b.buffered)
            assertEquals(a.underflows, b.underflows)
        }
    }

    @Test
    fun rmsTrenDoanGiongRmsTrenMangChepRa() {
        val x = FloatArray(4096) { kotlin.math.sin(it * 0.01).toFloat() }
        assertEquals(FrameStats.rmsDb(x.copyOfRange(512, 1024)), FrameStats.rmsDb(x, 512, 1024), 0.0)
    }
}

class AnalysisMemoTest {
    @Test
    fun cungNoiDungThiKhongTinhLai() {
        val memo = AnalysisMemo()
        var calls = 0
        val f = { x: FloatArray -> calls++; floatArrayOf(x.sum()) }
        val a = FloatArray(1000) { it * 0.001f }
        val first = memo.vad(a, f)
        val again = memo.vad(a.copyOf(), f)
        assertEquals(1, calls)
        assertArrayEquals(first, again, 0f)
        assertEquals(1, memo.hits)
    }

    @Test
    fun khacNoiDungHoacKhacLoaiThiTinhRieng() {
        val memo = AnalysisMemo()
        var calls = 0
        val f = { x: FloatArray -> calls++; floatArrayOf(x.size.toFloat()) }
        val a = FloatArray(1000) { 1f }
        val b = a.copyOf().also { it[999] = 2f }
        memo.vad(a, f)
        memo.vad(b, f)
        memo.embed(a, f)
        assertEquals(3, calls)
    }

    @Test
    fun suaKetQuaTraVeKhongLamHongBoNho() {
        val memo = AnalysisMemo()
        val a = FloatArray(10) { 1f }
        memo.embed(a) { floatArrayOf(1f, 2f) }[0] = 99f
        assertArrayEquals(floatArrayOf(1f, 2f), memo.embed(a) { error("không được tính lại") }, 0f)
        a[0] = 5f // sửa đầu vào sau khi gọi thì không còn trùng
        var calls = 0
        memo.embed(a) { calls++; floatArrayOf(0f) }
        assertEquals(1, calls)
    }

    @Test
    fun clearVaGioiHanDungLuong() {
        val memo = AnalysisMemo(capacity = 2)
        var calls = 0
        val f = { x: FloatArray -> calls++; x.copyOf(1) }
        val inputs = List(3) { i -> FloatArray(5) { i.toFloat() } }
        inputs.forEach { memo.vad(it, f) }
        memo.vad(inputs[0], f) // bị đẩy ra vì vượt dung lượng
        assertEquals(4, calls)
        memo.clear()
        memo.vad(inputs[2], f)
        assertEquals(5, calls)
    }
}

class StatsFanoutTest {
    @Test
    fun moiNhipChiDoMotLanChoCaGiaoDienVaThongBao() {
        var samples = 0
        val fanout = StatsFanout({ samples++; mapOf("n" to samples) })
        val ui = ArrayList<Any?>()
        val notice = ArrayList<Any?>()
        fanout.toUi = { ui += it["n"] }
        fanout.toNotice = { notice += it["n"] }
        repeat(4) { fanout.tick() }
        assertEquals(4, samples)
        assertEquals(listOf(1, 2, 3, 4), ui)
        assertEquals("thông báo mỗi 2 nhịp, dùng đúng số đo của nhịp đó", listOf(1, 3), notice)
        assertEquals(4, fanout.latestOrSample()["n"])
        assertEquals("lấy số gần nhất không đo thêm", 4, samples)
    }

    @Test
    fun khongAiCanThiKhongDo() {
        var samples = 0
        val fanout = StatsFanout({ samples++; emptyMap() })
        fanout.tick()
        assertFalse(fanout.active)
        assertEquals(0, samples)
        fanout.toNotice = {}
        assertTrue(fanout.active)
        fanout.toNotice = null
        assertNotNull(fanout.latestOrSample())
        assertEquals(1, samples)
    }
}

class DeviceCpuTest {
    @Test
    fun biTuChoiThiKhongDocLai() {
        var reads = 0
        val cpu = DeviceCpu { reads++; throw SecurityException("EACCES") }
        repeat(5) { assertNull(cpu.sample()) }
        assertEquals(1, reads)
        assertTrue(cpu.unavailable)
    }

    @Test
    fun docDuocThiTinhPhanTramBan() {
        val lines = ArrayDeque(listOf("cpu  100 0 100 800 0 0 0", "cpu  150 0 150 900 0 0 0"))
        val cpu = DeviceCpu { lines.removeFirst() }
        assertNull("lần đầu chưa có mốc so", cpu.sample())
        assertEquals(50.0, cpu.sample()!!, 1e-9)
        assertFalse(cpu.unavailable)
    }
}
