package com.example.project_1

import com.example.project_1.audio.readWav
import com.example.project_1.audio.writeWav
import com.example.project_1.enrollment.*
import com.example.project_1.separation.AudioMath
import com.example.project_1.separation.HighPass
import com.example.project_1.separation.SAMPLE_RATE
import com.example.project_1.storage.VoiceProfile
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

private const val FRAME = 512

private fun tone(seconds: Double, gain: Double = 0.3, hz: Double = 300.0) =
    FloatArray((seconds * SAMPLE_RATE).toInt()) { (gain * sin(2 * PI * hz * it / SAMPLE_RATE)).toFloat() }

private fun noise(seconds: Double, rms: Double) = Random(1).let { r ->
    FloatArray((seconds * SAMPLE_RATE).toInt()) { (r.nextGaussian() * rms).toFloat() }
}

private fun silence(seconds: Double) = FloatArray((seconds * SAMPLE_RATE).toInt())

private fun plus(a: FloatArray, b: FloatArray) = FloatArray(a.size) { a[it] + b[it] }

/** VAD giả: khung có RMS trên 0,1 là lời. */
private val vad = { x: FloatArray ->
    FloatArray(x.size / FRAME) { f ->
        var e = 0.0
        for (i in f * FRAME until (f + 1) * FRAME) e += x[i].toDouble() * x[i]
        if (sqrt(e / FRAME) > 0.1) 0.9f else 0.05f
    }
}

private fun unit(at: Int) = FloatArray(192) { if (it == at) 1f else 0f }

class CountdownTest {
    /** Đồng hồ giả: chạy việc đã hẹn theo thứ tự thời gian. */
    private class Clock {
        var now = 0L
        val jobs = ArrayList<Pair<Long, () -> Unit>>()
        val countdown = Countdown { ms, run -> jobs += now + ms to run }
        fun advance(ms: Long) {
            val until = now + ms
            while (true) {
                val next = jobs.filter { it.first <= until }.minByOrNull { it.first } ?: break
                jobs.remove(next)
                now = next.first
                next.second()
            }
            now = until
        }
    }

    @Test
    fun demDu3GiayRoiMoiMoMicro() {
        val clock = Clock()
        val ticks = ArrayList<Pair<Long, Int>>()
        var opened: Long? = null
        clock.countdown.start(3, { ticks += clock.now to it }, { opened = clock.now })
        clock.advance(2999)
        assertNull("chưa đủ 3 giây thì chưa mở micro", opened)
        assertTrue(clock.countdown.running)
        clock.advance(1)
        assertEquals(3000L, opened)
        assertEquals(listOf(0L to 3, 1000L to 2, 2000L to 1), ticks)
        assertFalse(clock.countdown.running)
    }

    @Test
    fun huyOBatKyLucNaoCungKhongMoMicro() {
        for (at in listOf(0L, 500L, 1000L, 2999L)) {
            val clock = Clock()
            var opened = 0
            clock.countdown.start(3, {}, { opened++ })
            clock.advance(at)
            clock.countdown.cancel()
            clock.advance(10_000)
            assertEquals("hủy lúc $at ms", 0, opened)
        }
    }

    @Test
    fun huyRoiBatDauLaiChiMoMotLanVaDemLaiTuDau() {
        val clock = Clock()
        val opened = ArrayList<Long>()
        clock.countdown.start(3, {}, { opened += clock.now })
        clock.advance(2500)
        clock.countdown.cancel()
        clock.countdown.start(3, {}, { opened += clock.now })
        clock.advance(10_000)
        assertEquals(listOf(5500L), opened)
    }
}

class EnrollProcessorTest {
    private val calls = ArrayList<String>()
    private val processor = EnrollProcessor(
        denoise = { calls += "rnnoise"; FloatArray(it.size) { i -> it[i] * 0.5f } },
        vad = { calls += "vad"; vad(it) },
    )
    private val raw = silence(1.0) + tone(3.0) + silence(1.0) + tone(3.0) + silence(1.0)

    @Test
    fun du16CauHinhKhacNhauVaDungBuocDaBat() {
        val all = EnrollConfig.all()
        assertEquals(16, all.toSet().size)
        for (c in all) {
            calls.clear()
            val keep = raw.copyOf()
            val r = processor.process(raw, c)
            assertArrayEquals("không được sửa bản gốc: ${c.label}", keep, raw, 0f)
            assertEquals(c.label, listOfNotNull("rnnoise".takeIf { c.rnnoise }, "vad".takeIf { c.vad }), calls)
            assertEquals(
                c.label,
                listOfNotNull("highPass".takeIf { c.highPass }, "rnnoise".takeIf { c.rnnoise }, "vad".takeIf { c.vad }, "rmsGate".takeIf { c.rmsGate }),
                r.stepMs.keys.toList(),
            )
            // Tính lại từng bước theo đúng thứ tự yêu cầu.
            var x = raw
            if (c.highPass) x = HighPass().process(x)
            if (c.rnnoise) x = FloatArray(x.size) { x[it] * 0.5f }
            assertArrayEquals(c.label, x, r.filtered, 0f)
            assertEquals("bước lọc giữ độ dài", raw.size, r.filtered.size)
            if (c.vad) x = EnrollProcessor.keepSpeech(x, vad(x))
            if (c.rmsGate) x = AudioMath.keepVoiced(x)
            assertArrayEquals(c.label, x, r.output, 0f)
            if (c.vad || c.rmsGate) assertTrue(r.output.size < raw.size)
        }
    }

    @Test
    fun tatHetThiDuaNguyenBanGoc() {
        val r = processor.process(raw, EnrollConfig(rmsGate = false))
        assertSame(raw, r.output)
        assertSame(raw, r.filtered)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun imLangVaDoanRatNganKhongLamHong() {
        for (x in listOf(silence(12.0), silence(0.0), tone(0.01))) for (c in EnrollConfig.all()) {
            val r = processor.process(x, c)
            assertTrue(r.output.size <= x.size)
        }
        assertEquals(0, processor.process(silence(12.0), EnrollConfig(vad = true, rmsGate = false)).output.size)
    }

    @Test
    fun cauHinhDocLaiDungVaThieuKhoaThiDungMacDinh() {
        for (c in EnrollConfig.all()) assertEquals(c, EnrollConfig.fromMap(c.toMap()))
        assertEquals("mẫu cũ không ghi cấu hình", EnrollConfig(), EnrollConfig.fromMap(null))
        val fresh = AppDefaults.ENROLL_CONFIG
        assertEquals("chưa lưu thì theo mặc định khi cài mới", fresh, EnrollConfig.fromMap(mapOf("recordSeconds" to 20), fresh))
        val off = EnrollConfig(false, false, false, false)
        assertEquals("đã lưu thì theo cái đã lưu", off, EnrollConfig.fromMap(off.toMap(), fresh))
        assertEquals(EnrollConfig(highPass = true), EnrollConfig.fromMap(mapOf("highPass" to true)))
    }
}

class VerdictTest {
    private fun q(speech: Double = 9.0, snr: Double? = 30.0, clip: Double = 0.0, wind: Double = 0.0, same: Double? = 0.9) = QualityReport(
        seconds = 12.0, speechSeconds = speech, rmsDb = -20.0, speechRmsDb = -18.0, peakDb = -3.0, clippingPercent = clip, windPercent = wind,
        snrDb = snr, snrNote = if (snr == null) "không đủ khoảng lặng" else null, consistency = same, consistencyMin = same,
        consistencyChunks = 3, consistencyNote = if (same == null) "cần ít nhất 6 giây lời" else null,
    )
    private fun verdict(raw: QualityReport, processed: QualityReport = raw, blocked: Boolean = false) =
        verdictFor(raw, processed, adviceFor(raw, processed, null), blocked)

    @Test
    fun banThuSachThiTot() {
        val v = verdict(q())
        assertEquals(Level.GOOD, v.level)
        assertTrue(v.notes.all { it.level == Level.GOOD })
    }

    @Test
    fun onOBanGocThiVanKemDuSauXuLySach() {
        val v = verdict(q(snr = 0.6, wind = 21.0, same = 0.56), q(snr = 57.0, wind = 0.0, same = 0.57))
        assertEquals(Level.BAD, v.level)
        assertTrue(v.notes.any { "vẫn chấm theo bản gốc" in it.text })
        assertTrue(v.notes.any { it.level == Level.GOOD && "lọc gần hết" in it.text })
    }

    @Test
    fun canhBaoThiDungDuocNhungChuaTot() {
        assertEquals(Level.WARN, verdict(q(snr = 15.0)).level)
        assertEquals(Level.WARN, verdict(q(same = 0.9), q(same = 0.8)).level)
        assertEquals(Level.WARN, verdict(q(speech = 9.0), q(speech = 6.1)).level)
    }

    @Test
    fun thieuDuLieuThiKhongKetLuanTot() {
        for (x in listOf(q(snr = null), q(same = null))) {
            val v = verdict(x)
            assertEquals(Level.WARN, v.level)
            assertTrue(v.notes.any { it.level == Level.UNKNOWN })
        }
    }

    @Test
    fun khongLuuDuocThiChuaDungDuoc() = assertEquals("Mẫu chưa dùng được", verdict(q(speech = 2.0), blocked = true).title)
}

class EnrollQualityTest {
    private val evaluator = EnrollEvaluator(vad) { unit(0) }
    private fun eval(x: FloatArray) = evaluator.evaluate(x, x)

    @Test
    fun imLangThiGhiThieuDuLieu() {
        val q = eval(silence(12.0))
        assertEquals(0.0, q.speechSeconds, 0.0)
        assertNull(q.snrDb)
        assertNotNull(q.snrNote)
        assertNull(q.consistency)
        assertNotNull(q.consistencyNote)
        assertNull(q.speechRmsDb)
        assertEquals(Level.BAD, EnrollLimits.speech(q.speechSeconds))
        assertEquals(Level.UNKNOWN, EnrollLimits.snr(q.snrDb))
    }

    @Test
    fun banThuRongKhongLoi() {
        val q = eval(FloatArray(0))
        assertNull(q.rmsDb)
        assertNull(q.windPercent)
        assertEquals(0.0, q.speechRatio, 0.0)
    }

    @Test
    fun snrGanDungVoiMucNhieuDaBiet() {
        // Lời RMS 0,3/√2 = 0,212 trên nền 0,0212 → 20 dB.
        for ((rms, expected) in listOf(0.0212 to 20.0, 0.067 to 10.0)) {
            val x = plus(silence(2.0) + tone(5.0) + silence(2.0), noise(9.0, rms))
            assertEquals(expected, eval(x).snrDb!!, 0.7)
        }
        assertNull("toàn lời thì không có nền để đo", eval(tone(8.0)).snrDb)
    }

    @Test
    fun snrDoTruocKhiCatImLang() {
        val filtered = plus(silence(2.0) + tone(7.0) + silence(2.0), noise(11.0, 0.0212))
        val output = AudioMath.keepVoiced(EnrollProcessor.keepSpeech(filtered, vad(filtered)))
        val q = evaluator.evaluate(filtered, output)
        assertEquals(20.0, q.snrDb!!, 0.7)
        assertEquals(output.size.toDouble() / SAMPLE_RATE, q.seconds, 1e-9)
    }

    @Test
    fun clippingVaDinh() {
        val loud = FloatArray(SAMPLE_RATE * 4) { tone(4.0, 2.0)[0] }
        val x = tone(4.0, 2.0)
        for (i in x.indices) loud[i] = x[i].coerceIn(-1f, 1f)
        val q = eval(loud)
        assertTrue("${q.clippingPercent}", q.clippingPercent!! > 50)
        assertEquals(0.0, q.peakDb!!, 0.01)
        assertEquals(0.0, eval(tone(4.0)).clippingPercent!!, 0.0)
        assertEquals(20 * kotlin.math.log10(0.3 / sqrt(2.0)), eval(tone(4.0)).rmsDb!!, 0.05)
    }

    @Test
    fun gioTanSoThapBiPhatHienVaThongCaoLamGiam() {
        val windy = plus(tone(4.0, 0.1), tone(4.0, 0.5, 40.0))
        assertTrue(eval(windy).windPercent!! > 90)
        assertEquals(0.0, eval(tone(4.0)).windPercent!!, 0.0)
        assertEquals(0.0, eval(silence(4.0)).windPercent!!, 0.0)
        val weaker = plus(tone(4.0, 0.1), tone(4.0, 0.15, 40.0))
        assertTrue(eval(weaker).windPercent!! > 90)
        assertTrue(eval(HighPass().process(weaker)).windPercent!! < 5)
    }

    @Test
    fun nhatQuanSoCheoCacDoan3Giay() {
        // Đoạn 1, 2 cùng giọng, đoạn 3 giọng khác: 1 cặp giống, 2 cặp khác.
        var n = 0
        val e = EnrollEvaluator(vad) { unit(if (n++ == 2) 1 else 0) }
        val q = e.evaluate(tone(9.1), tone(9.1))
        assertEquals(3, q.consistencyChunks)
        assertEquals(1 / 3.0, q.consistency!!, 1e-6)
        assertEquals(0.0, q.consistencyMin!!, 1e-6)
        val short = eval(tone(5.0))
        assertNull(short.consistency)
        assertNotNull(short.consistencyNote)
    }

    @Test
    fun nguongDungTaiMep() {
        assertEquals(listOf(Level.BAD, Level.WARN, Level.WARN, Level.GOOD), listOf(2.99, 3.0, 5.99, 6.0).map { EnrollLimits.speech(it) })
        assertEquals(listOf(Level.BAD, Level.WARN, Level.GOOD), listOf(9.9, 10.0, 20.0).map { EnrollLimits.snr(it) })
        assertEquals(listOf(Level.BAD, Level.WARN, Level.GOOD), listOf(0.49, 0.5, 0.7).map { EnrollLimits.consistency(it) })
        assertEquals(listOf(Level.GOOD, Level.WARN, Level.BAD), listOf(0.09, 0.1, 1.0).map { EnrollLimits.clipping(it) })
    }
}

class EnrollerTest {
    private val dir = Files.createTempDirectory("enroll").toFile()
    private var stt = 0
    private var next = { _: FloatArray -> unit(0) }
    private var others = listOf<VoiceProfile>()
    private val enroller = Enroller(
        File(dir, "cache"),
        EnrollProcessor(denoise = { it }, vad = vad),
        EnrollEvaluator(vad) { unit(0) },
        EnrollDebugger(vad) { stt++; "chữ $stt" },
        embed = { next(it) },
        saved = { others },
    )
    private val good = silence(1.0) + tone(7.0) + silence(1.0)

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    private fun profile(name: String, at: Int) = VoiceProfile("id_$name", name, "enroll_1", 0, 8.0, "mic", unit(at))

    @Test
    fun dangKyThuongKhongDungSttVaKhongChayDebug() {
        val d = enroller.record("A", good, EnrollConfig())
        enroller.reprocess(EnrollConfig(true, true, true, true))
        assertEquals(0, stt)
        assertNull(d.debug.raw)
        assertNull(d.debug.answer)
        assertTrue(d.result.canSave)
        assertTrue(d.result.advice.none { it.level == Level.BAD })
    }

    @Test
    fun duoi3GiayLoiHoacEmbeddingHongThiChanLuu() {
        assertFalse(enroller.record("A", silence(12.0), EnrollConfig()).result.canSave)
        assertFalse(enroller.record("A", tone(2.5), EnrollConfig()).result.canSave)
        assertTrue(enroller.record("A", tone(3.5), EnrollConfig()).result.canSave)
        for (bad in listOf(FloatArray(192), FloatArray(192) { Float.NaN }, FloatArray(5) { 1f })) {
            next = { bad }
            val r = enroller.record("A", good, EnrollConfig()).result
            assertFalse(r.canSave)
            assertNull(r.embedding)
        }
        next = { error("quá ngắn") }
        assertNotNull(enroller.record("A", good, EnrollConfig()).result.blockReason)
    }

    @Test
    fun banXauVanLuuDuocNhungCoCanhBao() {
        val clipped = FloatArray(good.size) { (good[it] * 10).coerceIn(-1f, 1f) }
        val noisy = plus(good, noise(9.0, 0.09))
        for (x in listOf(clipped, noisy)) {
            val r = enroller.record("A", x, EnrollConfig()).result
            assertTrue(r.canSave)
            assertTrue(r.advice.isNotEmpty())
        }
    }

    @Test
    fun canhBaoGiongMauNguoiKhacNhungKhongTinhMauCuaChinhMinh() {
        others = listOf(profile("a", 0))
        assertTrue(enroller.record("A", good, EnrollConfig()).result.advice.isEmpty())
        others = listOf(profile("a", 0), profile("B", 0))
        assertTrue(enroller.record("A", good, EnrollConfig()).result.advice.single().text.contains("B (enroll_1)"))
    }

    @Test
    fun chayLaiTuDungWavGocVaKhongDoiWavGoc() {
        val first = enroller.record("A", good, EnrollConfig())
        val bytes = first.rawFile.readBytes()
        val embedded = first.result.quality.seconds
        enroller.reprocess(EnrollConfig(rmsGate = false))
        val back = enroller.reprocess(EnrollConfig())
        assertArrayEquals(bytes, back.rawFile.readBytes())
        assertSame(first.raw, back.raw)
        assertEquals(embedded, back.result.quality.seconds, 0.0)
        assertEquals("chỉ còn tệp của lần cuối", 2, File(dir, "cache").listFiles()!!.size)
    }

    @Test
    fun debugChepBanGocMotLanVaGiuDapAnKhiXuLyLai() {
        enroller.record("A", good, EnrollConfig())
        val a = enroller.debug().debug
        assertEquals(2, stt) // gốc + sau xử lý
        assertEquals("chữ 1", a.answer)
        assertFalse(a.confirmed)
        enroller.setAnswer("  đáp án đúng ")
        val b = enroller.reprocess(EnrollConfig(vad = true)).debug
        assertEquals("xử lý lại không tự chạy STT", 2, stt)
        assertNull("chữ của cấu hình cũ không được giữ", b.processed)
        assertEquals("đáp án đúng", b.answer)
        assertTrue(b.confirmed)
        val c = enroller.debug().debug
        assertEquals("chữ gốc lấy từ cache", 3, stt)
        assertEquals("chữ 1", c.raw!!.text)
        assertEquals("đáp án đúng", c.answer)
        val d = enroller.setAnswer(" ").debug
        assertEquals("để trống thì về đáp án tự động", "chữ 1", d.answer)
        assertFalse(d.confirmed)
    }

    @Test
    fun debugDocLaiDuocVaTatHetThiKhongChepHaiLan() {
        enroller.record("A", good, EnrollConfig(rmsGate = false))
        val s = enroller.debug().debug
        assertEquals(1, stt)
        val back = EnrollDebugState.fromMap(s.toMap())!!
        assertEquals(s.raw!!.text, back.raw!!.text)
        assertEquals(s.answer, back.answer)
        assertNull(EnrollDebugState.fromMap(null))
    }

    @Test
    fun moMauCuChiDocVaGiuDapAnCu() {
        val wav = File(dir, "enroll.wav").also { writeWav(it, good) }
        val before = wav.readBytes()
        val old = EnrollDebugState(DebugBranch("cũ", 1.0, 1, 1.0, 1.0), DebugBranch("x", 1.0, 1, 1.0, 1.0), "đáp án cũ", true)
        val d = enroller.open(profile("A", 0), wav, EnrollConfig(), old)
        assertEquals("id_A", d.basedOn)
        assertArrayEquals(before, d.rawFile.readBytes())
        assertEquals("đáp án cũ", d.debug.answer)
        enroller.reprocess(EnrollConfig(true, true, true, true))
        enroller.discard()
        assertNull(enroller.draft)
        assertTrue(File(dir, "cache").listFiles()!!.isEmpty())
        assertArrayEquals("tệp mẫu cũ không đổi", before, wav.readBytes())
        assertEquals(good.size, readWav(wav.inputStream()).size)
    }

    @Test
    fun loiKhiMoThiGiuBanNhapTruoc() {
        val d = enroller.record("A", good, EnrollConfig())
        val broken = File(dir, "hong.wav").also { it.writeBytes(ByteArray(20)) }
        assertTrue(runCatching { enroller.open(profile("B", 1), broken, EnrollConfig(), null) }.isFailure)
        assertSame(d, enroller.draft)
        assertTrue(d.rawFile.isFile && d.result.file.isFile)
    }
}

/** Đăng ký với bộ nhớ VAD/ECAPA như VoiceEngine: xử lý lại cùng cấu hình không chạy lại model, kết quả y hệt. */
class EnrollMemoTest {
    private val dir = Files.createTempDirectory("enroll_memo").toFile()
    private val memo = AnalysisMemo()
    private var vadCalls = 0
    private var embedCalls = 0
    private val countedVad = { x: FloatArray -> memo.vad(x) { vadCalls++; vad(it) } }
    private val countedEmbed = { x: FloatArray -> memo.embed(x) { embedCalls++; unit((it.size / FRAME) % 192) } }
    private val enroller = Enroller(
        File(dir, "cache"),
        EnrollProcessor(denoise = { it }, vad = countedVad),
        EnrollEvaluator(countedVad, countedEmbed),
        EnrollDebugger(countedVad) { "chữ" },
        embed = countedEmbed,
        saved = { emptyList() },
    )
    private val good = silence(1.0) + tone(7.0) + silence(1.0)

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    @Test
    fun xuLyLaiCungCauHinhKhongChayLaiVadVaEcapa() {
        val config = EnrollConfig(vad = true, rmsGate = true)
        val first = enroller.record("A", good, config)
        val vadAfterFirst = vadCalls
        val embedAfterFirst = embedCalls
        val again = enroller.reprocess(config)
        assertEquals(vadAfterFirst, vadCalls)
        assertEquals(embedAfterFirst, embedCalls)
        assertArrayEquals(first.result.embedding, again.result.embedding, 0f)
        assertEquals(first.result.quality.consistency, again.result.quality.consistency)
        assertEquals(first.result.quality.speechSeconds, again.result.quality.speechSeconds, 0.0)
    }

    @Test
    fun cauHinhKhacDauVaoKhacThiVanTinh() {
        enroller.record("A", good, EnrollConfig(rmsGate = true))
        val before = vadCalls
        enroller.reprocess(EnrollConfig(highPass = true, rmsGate = true))
        assertTrue("thông cao làm đổi đầu vào nên VAD phải chạy lại", vadCalls > before)
    }
}
