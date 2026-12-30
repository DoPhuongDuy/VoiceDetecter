package com.example.project_1

import com.example.project_1.audio.*
import com.example.project_1.conversation.*
import com.example.project_1.enrollment.*
import com.example.project_1.models.*
import com.example.project_1.separation.*
import com.example.project_1.monitoring.StatsFanout
import com.example.project_1.monitoring.SystemStats
import com.example.project_1.storage.*

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Điều phối các bước: đăng ký giọng, thu đoạn thử, tách giọng và phát lại.
 *
 * Các hàm công khai được gọi từ luồng giao diện. Việc nặng chạy trên [worker];
 * [emit] có thể được gọi từ luồng bất kỳ.
 */
class VoiceEngine(private val context: Context, private val emit: (Map<String, Any?>) -> Unit) {
    private enum class State { IDLE, COUNTDOWN, ENROLLING, RECORDING, DEMO, CONVERSING, PROCESSING }

    // ONNX Runtime tạo luồng con từ luồng này, nên chúng cũng được ưu tiên như luồng âm thanh.
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            task.run()
        }, "separator")
    }
    private val store = ModelStore(context)
    private val encoder = SpeakerEncoder(store)
    private val speakers = SpeakerCheck(encoder)

    /** Thư mục dữ liệu test: Android/data/<app>/files/test_data (chép ra máy tính qua USB được). */
    val testDataDir: File = context.getExternalFilesDir("test_data") ?: File(context.noBackupFilesDir, "test_data")
    private val profiles = ProfileStore(testDataDir, context.getSharedPreferences("voice", Context.MODE_PRIVATE))
        .apply { migrateLegacy(File(context.noBackupFilesDir, "my_voice.bin")) }
    private val sessions = SessionStore(testDataDir)
    private val audioFiles = AudioFiles(context, testDataDir)
    private val filePlayer = FilePlayer(emit)
    private val stats = SystemStats(context)
    private var statsTimer: java.util.concurrent.ScheduledExecutorService? = null

    /** Một nhịp đo RAM/CPU dùng chung cho giao diện và thông báo. */
    private val statsFanout = StatsFanout(stats::sample)
    private var enrollName = "Tôi"
    private val player = Player(
        onPosition = { emit(mapOf("type" to "position", "value" to it)) },
        onDone = { emit(mapOf("type" to "playbackDone")) },
    )

    @Volatile private var state = State.IDLE
    private var recorder: Recorder? = null
    private var enrollment = Samples()
    private var queue = LinkedBlockingQueue<FloatArray>()

    @Volatile private var assistant: Assistant? = null
    @Volatile private var conversation: LinkedBlockingQueue<FloatArray>? = null
    @Volatile private var selfTest: SelfTest? = null
    @Volatile private var recognizer: com.k2fsa.sherpa.onnx.OnlineRecognizer? = null
    @Volatile private var phase = ""
    private val settings = context.getSharedPreferences("gemini", Context.MODE_PRIVATE)
    @Volatile private var demoCancelled = false
    @Volatile private var original = FloatArray(0)
    @Volatile private var separated = FloatArray(0)

    /** Đã có mẫu giọng đang được chọn. */
    val isEnrolled get() = profiles.selected() != null

    private fun setState(next: State) {
        state = next
        emit(mapOf("type" to "state", "value" to next.name.lowercase(), "enrolled" to isEnrolled))
    }

    private fun submit(action: () -> Unit) {
        worker.execute {
            try {
                store.useThreads(modelThreads())
                action()
            } catch (e: Throwable) {
                Log.e(TAG, "Lỗi xử lý", e)
                fail(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun fail(message: String) {
        stopRecorder()
        emit(mapOf("type" to "error", "message" to message))
        setState(State.IDLE)
    }

    @Synchronized
    private fun startRecorder(onBlock: (FloatArray) -> Unit) {
        val next = Recorder(
            onBlock = { block ->
                onBlock(block)
                var energy = 0f
                for (v in block) energy += v * v
                emit(mapOf("type" to "level", "value" to sqrt(energy / block.size).toDouble()))
            },
            onError = { emit(mapOf("type" to "error", "message" to it)) },
        )
        next.start()
        recorder = next
    }

    @Synchronized
    private fun stopRecorder() {
        recorder?.stop()
        recorder = null
    }

    /** Nạp sẵn model để lần thu đầu tiên không phải chờ. */
    fun prepare(model: String) = submit { store.session("separator_$model.onnx") }

    // ---- Đăng ký mẫu giọng (package enrollment) ----

    private val main = Handler(Looper.getMainLooper())
    private val enrollPrefs = context.getSharedPreferences("enroll", Context.MODE_PRIVATE)
    private val enrollStats = SystemStats(context)
    private val countdown = Countdown { ms, run -> main.postDelayed(run, ms) }
    private val enrollCache = File(context.cacheDir, "enroll").apply { deleteRecursively() } // bản nháp của lần chạy trước
    private val enrollDenoise = { x: FloatArray -> RnNoise().use { it.push(x) + it.finish() } }
    private val enrollMemo = AnalysisMemo()
    private val enrollVad = { x: FloatArray -> enrollMemo.vad(x) { SileroVad(store).push(it) } }
    private val enrollEmbed = { x: FloatArray -> enrollMemo.embed(x) { encoder.embed(it) } }
    private val enrollProcessor = EnrollProcessor(enrollDenoise, enrollVad)
    private val enrollEvaluator = EnrollEvaluator(enrollVad, enrollEmbed)
    private val enrollDebugger = EnrollDebugger(enrollVad) { transcribe(recognizer(), it) }
    private val enroller = Enroller(enrollCache, enrollProcessor, enrollEvaluator, enrollDebugger, enrollEmbed, profiles::list)

    /** Nguồn âm thanh thay cho micro, chỉ bản debug đặt được (để thử luồng thu mà không thu âm thật). */
    @Volatile var fakeMic: FloatArray? = null

    /** Cấu hình xử lý của phần đăng ký, lưu riêng với bộ lọc của các tab khác. */
    fun enrollConfig() = EnrollConfig.fromMap(enrollPrefs.all, AppDefaults.ENROLL_CONFIG)

    /** Cài đặt chung của app: chế độ nhà phát triển (chỉ ẩn/hiện giao diện) và cấu hình xử lý mẫu. */
    private val appPrefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun appSettings(): Map<String, Any?> = mapOf(
        "developer" to developerMode(),
        "enroll" to enrollConfig().toMap(),
        "recordSeconds" to enrollRecordSeconds(),
        "separatorThreads" to modelThreads().separator,
        "encoderThreads" to modelThreads().encoder,
        "cores" to cores,
        "segmentProbe" to segmentProbeEnabled(),
        "defaults" to AppDefaults.toMap(),
    )

    /** Thời gian ghi âm mẫu giọng, lưu cùng cấu hình đăng ký. */
    fun enrollRecordSeconds() = enrollPrefs.getInt(RECORD_SECONDS, AppDefaults.ENROLL_RECORD_SECONDS)
        .coerceIn(AppDefaults.ENROLL_RECORD_MIN_SECONDS, AppDefaults.ENROLL_RECORD_MAX_SECONDS)

    fun setEnrollRecordSeconds(seconds: Int) = enrollPrefs.edit()
        .putInt(RECORD_SECONDS, seconds.coerceIn(AppDefaults.ENROLL_RECORD_MIN_SECONDS, AppDefaults.ENROLL_RECORD_MAX_SECONDS)).apply()

    /** Số luồng ONNX của REAL-TSE và ECAPA đã lưu, giới hạn theo số CPU. Có hiệu lực từ việc kế tiếp. */
    fun modelThreads() = ThreadPlan(
        appPrefs.getInt(SEPARATOR_THREADS, AppDefaults.SEPARATOR_THREADS),
        appPrefs.getInt(ENCODER_THREADS, AppDefaults.ENCODER_THREADS),
    ).clamped(cores)

    fun setModelThreads(separator: Int, encoder: Int) {
        val p = ThreadPlan(separator, encoder).clamped(cores)
        appPrefs.edit().putInt(SEPARATOR_THREADS, p.separator).putInt(ENCODER_THREADS, p.encoder).apply()
        Log.i(TAG, "Số luồng ONNX: REAL-TSE ${p.separator}, ECAPA ${p.encoder} (áp dụng từ phiên sau)")
    }

    /** Về mặc định: xóa giá trị đã lưu để theo AppDefaults. */
    fun resetModelThreads() = appPrefs.edit().remove(SEPARATOR_THREADS).remove(ENCODER_THREADS).apply()

    private val cores = Runtime.getRuntime().availableProcessors()

    fun developerMode() = appPrefs.getBoolean("developer", AppDefaults.DEVELOPER)

    /** Debug ECAPA theo đoạn: chỉ chạy khi cả chế độ nhà phát triển và ô này cùng bật. */
    fun segmentProbeEnabled() = appPrefs.getBoolean(SEGMENT_PROBE, AppDefaults.SEGMENT_PROBE)

    fun setSegmentProbe(on: Boolean) = appPrefs.edit().putBoolean(SEGMENT_PROBE, on).apply()

    fun setDeveloper(on: Boolean) = appPrefs.edit().putBoolean("developer", on).apply()

    fun saveEnrollConfig(c: EnrollConfig) = enrollPrefs.edit()
        .putBoolean("highPass", c.highPass).putBoolean("rnnoise", c.rnnoise)
        .putBoolean("vad", c.vad).putBoolean("rmsGate", c.rmsGate).putInt("gainDb", c.gainDb).putBoolean("limiter", c.limiter).apply()

    /** Đếm ngược đủ 3 giây rồi mới mở micro. Gọi trên luồng giao diện. */
    fun startEnroll(name: String?, config: EnrollConfig) {
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        filePlayer.stop()
        enrollName = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Tôi"
        worker.execute { enrollMemo.clear() }
        saveEnrollConfig(config)
        Log.i(TAG, "Đăng ký: bắt đầu đếm ngược")
        setState(State.COUNTDOWN)
        countdown.start(
            EnrollLimits.COUNTDOWN_SECONDS,
            onTick = { emit(mapOf("type" to "enrollCountdown", "left" to it)) },
            onDone = {
                try {
                    recordEnroll()
                } catch (e: Exception) {
                    fail(e.message ?: "Không mở được micro")
                }
            },
        )
    }

    private fun recordEnroll() {
        if (state != State.COUNTDOWN) return
        val samples = Samples()
        enrollment = samples
        var left = enrollRecordSeconds() * SAMPLE_RATE
        val take = { block: FloatArray ->
            if (left > 0) {
                samples.add(if (block.size > left) block.copyOf(left) else block)
                left -= block.size
                // Đủ 12 giây âm thanh thì tự xong; không gọi thẳng vì phải chờ luồng thu dừng.
                if (left <= 0) main.post { if (enrollment === samples) finishEnroll() }
            }
        }
        Log.i(TAG, "Đăng ký: hết đếm ngược, mở micro, thu ${left / SAMPLE_RATE} giây")
        val fake = fakeMic
        if (fake == null) startRecorder(take) else thread(name = "fake-mic") {
            for (at in 0 until fake.size step DEMO_BLOCK) {
                Thread.sleep(DEMO_BLOCK * 1000L / SAMPLE_RATE)
                if (enrollment !== samples) break
                take(fake.copyOfRange(at, minOf(at + DEMO_BLOCK, fake.size)))
            }
        }
        setState(State.ENROLLING)
    }

    /** Hủy lúc đếm ngược hoặc lúc đang thu: không giữ gì của lần này; bản nháp trước (nếu có) vẫn còn. */
    fun cancelEnroll() {
        countdown.cancel()
        if (state != State.COUNTDOWN && state != State.ENROLLING) return
        Log.i(TAG, "Đăng ký: hủy lúc $state")
        stopRecorder()
        enrollment = Samples()
        setState(State.IDLE)
    }

    fun finishEnroll() {
        if (state != State.ENROLLING) return
        stopRecorder()
        val samples = enrollment
        enrollment = Samples()
        val name = enrollName
        val config = enrollConfig()
        enrollWork { enroller.record(name, samples.join(), config) }
    }

    /**
     * Đăng ký từ một file âm thanh người dùng chọn: đọc tối đa số giây ghi âm lớn nhất, đổi về 16 kHz một kênh,
     * rồi xử lý và chấm như bản vừa thu. Bản gốc lưu cùng mẫu là bản đã đổi định dạng; file gốc không bị sửa.
     */
    fun enrollFromFile(name: String?, uri: android.net.Uri, config: EnrollConfig) {
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        filePlayer.stop()
        enrollName = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Tôi"
        saveEnrollConfig(config)
        enrollWork {
            enrollMemo.clear()
            val file = AudioFileDecoder.decode(context, uri, AppDefaults.ENROLL_RECORD_MAX_SECONDS)
            Log.i(TAG, "Đăng ký từ file: ${file.sourceRate} Hz, ${file.channels} kênh, %.1f s, cắt bớt=${file.truncated}".format(file.seconds))
            if (file.truncated) {
                emit(mapOf("type" to "enrollNotice", "message" to "Tệp dài hơn ${AppDefaults.ENROLL_RECORD_MAX_SECONDS} giây nên chỉ dùng ${AppDefaults.ENROLL_RECORD_MAX_SECONDS} giây đầu."))
            }
            enroller.record(enrollName, file.samples, config)
        }
    }

    /** Mở WAV gốc của một mẫu đã lưu để chấm lại hoặc thử cấu hình khác; mẫu đó không bị sửa. */
    fun openEnrollment(id: String) {
        check(state == State.IDLE) { "Đang bận" }
        val profile = checkNotNull(profiles.get(id)) { "Không có mẫu $id" }
        val wav = checkNotNull(profiles.audioFile(id)) { "Mẫu này không có bản ghi gốc" }
        val config = profiles.enrollConfig(id)?.let { EnrollConfig.fromMap(jsonToMap(it)) } ?: EnrollConfig(highPass = profile.highPass) // cách tạo mẫu trước khi có phần này
        val debug = EnrollDebugState.fromMap(profiles.debugInfo(id)?.let { jsonToMap(it) })
        enrollWork { enroller.open(profile, wav, config, debug) }
    }

    fun reprocessEnroll(config: EnrollConfig) {
        check(state == State.IDLE) { "Đang bận" }
        saveEnrollConfig(config)
        enrollWork { enroller.reprocess(config) }
    }

    /** Chỉ chạy khi người dùng bấm nút Debug. */
    fun debugEnroll() {
        check(state == State.IDLE) { "Đang bận" }
        val firstLoad = recognizer == null
        enrollWork(mapOf("debug" to true, "sttLoaded" to firstLoad)) { enroller.debug() }
    }

    fun setEnrollAnswer(text: String) {
        check(state == State.IDLE) { "Đang bận" }
        submit { emitDraft(enroller.setAnswer(text), null) }
    }

    private fun enrollWork(info: Map<String, Any?> = emptyMap(), action: () -> EnrollDraft) {
        filePlayer.stop()
        setState(State.PROCESSING)
        submit {
            enrollStats.sample()
            val started = System.nanoTime()
            val draft = action()
            val ms = (System.nanoTime() - started) / 1e6
            val load = enrollStats.sample()
            val metrics = info + mapOf("totalMs" to ms, "cpuPercent" to load["appCpuPercent"], "ramMb" to load["appRamMb"])
            Log.i(
                TAG,
                "Đăng ký [${draft.result.config.label}]: $metrics, bước ${draft.result.stepMs}, lời %.1f s, chặn: ${draft.result.blockReason}, STT đã nạp: ${recognizer != null}"
                    .format(draft.result.quality.speechSeconds),
            )
            emitDraft(draft, metrics)
            setState(State.IDLE)
        }
    }

    private fun emitDraft(draft: EnrollDraft, metrics: Map<String, Any?>?) =
        emit(mapOf("type" to "enrollDraft", "draft" to draft.toMap() + mapOf("metrics" to metrics)))

    /** Nghe bản gốc hoặc bản sau xử lý của bản nháp. */
    fun playEnroll(processed: Boolean): String {
        check(state == State.IDLE) { "Đang bận" }
        val d = checkNotNull(enroller.draft) { "Chưa có bản thu nào" }
        val file = if (processed) d.result.file else d.rawFile
        player.stop()
        filePlayer.play(file)
        return file.absolutePath
    }

    /** Người dùng xác nhận: lưu thành mẫu mới và chọn mẫu đó. */
    fun saveEnroll() {
        check(state == State.IDLE) { "Đang bận" }
        filePlayer.stop()
        setState(State.PROCESSING)
        submit {
            val d = checkNotNull(enroller.draft) { "Chưa có bản thu nào" }
            val r = d.result
            check(r.canSave) { r.blockReason ?: "Bản thu chưa đủ điều kiện để lưu" }
            val extra = mapOf(
                "highPass" to r.config.highPass, "rnnoise" to r.config.rnnoise,
                "enrollConfig" to r.config.toMap(), "basedOn" to d.basedOn,
                "quality" to mapOf("raw" to d.rawQuality.toMap(), "processed" to r.quality.toMap()),
            )
            val debug = d.debug.takeIf { it.raw != null }?.toMap()
            val profile = profiles.addEnrollment(d.name, d.rawFile, r.file, r.quality.speechSeconds, r.embedding!!, extra, debug)
            profiles.selectedId = profile.id
            enroller.discard()
            enrollMemo.clear()
            emitProfiles()
            emit(mapOf("type" to "enrollSaved", "id" to profile.id))
            setState(State.IDLE)
        }
    }

    /** Bài đo cục bộ của phần đăng ký (bản debug, mở bằng ADB). Chỉ đọc dữ liệu đã lưu. */
    fun runEnrollBench(mode: String) {
        check(state == State.IDLE) { "Đang bận" }
        setState(State.PROCESSING)
        submit {
            EnrollBench(
                File(context.externalCacheDir, "enroll_bench"), store, enrollProcessor, enrollEvaluator, enrollDebugger,
                encoder::embed, enrollDenoise, profiles, sessions, SystemStats(context),
            ).run(mode, context.getSharedPreferences("enroll_bench", Context.MODE_PRIVATE))
            setState(State.IDLE)
        }
    }

    /** Đặt âm thanh dựng sẵn thay cho micro khi thử luồng đăng ký (bản debug, mở bằng ADB). */
    fun useFakeMic(asset: String) {
        fakeMic = if (asset.isEmpty()) null else readWav(context.assets.open("demo/$asset.wav"))
    }

    /** Rời màn hình đăng ký: hủy đếm ngược / thu, bỏ bản nháp chưa lưu. */
    fun closeEnroll() {
        cancelEnroll()
        filePlayer.stop()
        worker.execute {
            enroller.discard()
            enrollMemo.clear()
        }
    }

    /** Xóa mẫu đang chọn (giữ cho tương thích với nút cũ). */
    fun forgetVoice() {
        profiles.selectedId?.let { deleteProfile(it) }
    }

    fun deleteProfile(id: String) {
        check(state == State.IDLE) { "Đang bận" }
        profiles.delete(id)
        emitProfiles()
        setState(State.IDLE)
    }

    fun selectProfile(id: String) {
        check(state == State.IDLE) { "Đang bận, chờ xong rồi hãy đổi mẫu" }
        val profile = checkNotNull(profiles.get(id)) { "Không có mẫu $id" }
        profiles.selectedId = profile.id
        Log.i(TAG, "Chọn mẫu ${profile.id} (${profile.name}/${profile.label}) ${profile.fingerprint}")
        emitProfiles()
        setState(State.IDLE)
    }

    /** Danh sách mẫu, mẫu đang chọn, và mỗi mẫu giống mẫu đang chọn tới đâu. */
    fun profilesStatus(): Map<String, Any?> {
        val all = profiles.list()
        val selected = all.firstOrNull { it.id == profiles.selectedId }
        return mapOf(
            "type" to "profiles",
            "selectedId" to selected?.id,
            "profiles" to all.map { p ->
                p.toMap() + mapOf(
                    "audioPath" to profiles.audioFile(p.id)?.absolutePath,
                    "enrollLabel" to profiles.enrollConfig(p.id)?.let { EnrollConfig.fromMap(jsonToMap(it)).label },
                    "similarityToSelected" to selected?.takeIf { it.id != p.id }
                        ?.let { AudioMath.cosine(it.embedding, p.embedding) },
                )
            },
        )
    }

    private fun emitProfiles() = emit(profilesStatus())

    /** Mẫu đang chọn, đã kiểm tra hợp lệ; ghi log id và dấu embedding để đối chiếu đúng người. */
    private fun selectedProfile(purpose: String): VoiceProfile {
        val profile = profiles.selected() ?: error("Chưa chọn mẫu giọng nào. Hãy đăng ký hoặc chọn một mẫu.")
        VoiceProfile.validate(profile.embedding, "Mẫu ${profile.name}")
        Log.i(TAG, "$purpose: dùng mẫu ${profile.id} (${profile.name}/${profile.label}) ${profile.fingerprint}")
        return profile
    }

    /** Thu đoạn thử; model tách ngay trong lúc thu, và phát ra tai nghe nếu [listen]. */
    fun startTake(model: String, listen: Boolean) {
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        val profile = selectedProfile("Thu thử")
        val blocks = LinkedBlockingQueue<FloatArray>()
        queue = blocks
        val captured = AtomicLong()
        val monitor = if (listen && LivePlayer.hasHeadphones(context)) LivePlayer(true) else null
        try {
            startRecorder { block ->
                captured.addAndGet(block.size.toLong())
                blocks.put(block)
            }
        } catch (e: Exception) {
            monitor?.stop()
            throw e
        }
        setState(State.RECORDING)
        submit { separate(blocks, captured, monitor, profile, model, reference = null, source = "mic") }
    }

    fun finishTake() {
        if (state != State.RECORDING) return
        stopRecorder()
        setState(State.PROCESSING)
        queue.put(END)
    }

    /**
     * Thử với âm thanh dựng sẵn (giọng nam David trộn giọng nữ Zira), đưa vào đúng tốc độ thật.
     * [voice] = "male" hoặc "female": tách người nào, dùng mẫu đăng ký riêng của người đó
     * (câu khác với câu trong đoạn trộn). Cùng một đoạn trộn mà đổi mẫu thì kết quả phải đổi theo.
     */
    fun runDemo(model: String, listen: Boolean, voice: String = "male") {
        check(!AppDefaults.RELEASE_LITE) { "Bản này không có âm thanh mẫu" }
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        demoCancelled = false
        setState(State.DEMO)
        submit {
            fun asset(name: String) = readWav(context.assets.open("demo/$name.wav"))
            val male = asset("target")
            val femaleRaw = asset("others")
            val female = FloatArray(male.size) { if (it < femaleRaw.size) femaleRaw[it] else 0f }
            val mixture = FloatArray(male.size) { (male[it] + female[it]) * 0.6f }
            val isMale = voice != "female"
            val enrolled = speakers.enroll(filterSettings().preprocess(asset(if (isMale) "enroll" else "enroll_female")))
            val (embedding, seconds) = enrolled
            Log.i(TAG, "Demo $voice: hai nửa bản đăng ký giống nhau ${enrolled.consistency}")
            val profile = VoiceProfile(
                id = "demo_$voice",
                name = if (isMale) "Mẫu thử: giọng nam" else "Mẫu thử: giọng nữ",
                label = "demo",
                createdAt = System.currentTimeMillis(),
                seconds = seconds,
                source = "demo",
                embedding = embedding,
                highPass = filterSettings().highPass,
            )
            Log.i(TAG, "Demo: dùng mẫu ${profile.id} ${profile.fingerprint}")
            val blocks = LinkedBlockingQueue<FloatArray>()
            store.session("separator_$model.onnx")
            val captured = AtomicLong()
            val monitor = if (listen) LivePlayer(false) else null
            thread(name = "demo-source") {
                val started = System.nanoTime()
                for (start in mixture.indices step DEMO_BLOCK) {
                    if (demoCancelled) break
                    val end = minOf(start + DEMO_BLOCK, mixture.size)
                    val due = started + end * 1_000_000_000L / SAMPLE_RATE
                    Thread.sleep(max(0L, (due - System.nanoTime()) / 1_000_000))
                    captured.addAndGet((end - start).toLong())
                    blocks.put(mixture.copyOfRange(start, end))
                }
                blocks.put(END)
            }
            separate(
                blocks, captured, monitor, profile, model,
                reference = if (isMale) male else female,
                source = "demo-$voice",
                extraCandidates = listOf(demoProfile(if (isMale) "female" else "male", ::asset)),
            )
        }
    }

    /** Mẫu thử còn lại, để kết quả demo so được với cả hai giọng. */
    private fun demoProfile(voice: String, asset: (String) -> FloatArray): VoiceProfile {
        val (embedding, seconds) = speakers.enroll(filterSettings().preprocess(asset(if (voice == "male") "enroll" else "enroll_female")))
        return VoiceProfile(
            "demo_$voice", if (voice == "male") "Mẫu thử: giọng nam" else "Mẫu thử: giọng nữ",
            "demo", 0, seconds, "demo", embedding,
        )
    }

    /** Chạy lại một phiên đã lưu (âm thanh gốc của phiên đó) với mẫu giọng đang chọn. */
    fun replaySession(id: String, model: String) {
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        val saved = checkNotNull(sessions.get(id)) { "Không còn phiên $id" }
        val profile = selectedProfile("Chạy lại phiên $id")
        // Đáp án (chữ người dùng tự nhập) đi theo sang phiên chạy lại để so tiếp.
        val answer = saved.meta.optString("answer").takeIf { it.isNotBlank() }
        setState(State.PROCESSING)
        submit {
            val raw = saved.raw()
            val blocks = LinkedBlockingQueue<FloatArray>()
            for (start in raw.indices step DEMO_BLOCK) blocks.put(raw.copyOfRange(start, minOf(start + DEMO_BLOCK, raw.size)))
            blocks.put(END)
            separate(
                blocks, AtomicLong(raw.size.toLong()), null, profile, model,
                reference = null, source = "replay", replayOf = id, realtime = false, answer = answer,
            )
        }
    }

    /** Chạy thử tách giọng trên một file âm thanh chọn từ máy (chế độ nhà phát triển), lưu thành phiên như khi thu. */
    fun runFile(uri: android.net.Uri, model: String) {
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        val profile = selectedProfile("Chạy thử từ file")
        val name = AudioFileDecoder.displayName(context, uri)
        setState(State.PROCESSING)
        submit {
            val file = AudioFileDecoder.decode(context, uri, AppDefaults.FILE_TEST_MAX_SECONDS)
            Log.i(TAG, "Chạy thử từ file $name: ${file.sourceRate} Hz, ${file.channels} kênh, %.1f s, cắt bớt=${file.truncated}".format(file.seconds))
            check(file.samples.size >= SAMPLE_RATE) { "Tệp quá ngắn, cần ít nhất 1 giây âm thanh" }
            if (file.truncated) {
                emit(mapOf("type" to "separationWarning", "message" to "Tệp dài hơn ${AppDefaults.FILE_TEST_MAX_SECONDS} giây nên chỉ chạy ${AppDefaults.FILE_TEST_MAX_SECONDS} giây đầu."))
            }
            val raw = file.samples
            val blocks = LinkedBlockingQueue<FloatArray>()
            for (start in raw.indices step DEMO_BLOCK) blocks.put(raw.copyOfRange(start, minOf(start + DEMO_BLOCK, raw.size)))
            blocks.put(END)
            separate(
                blocks, AtomicLong(raw.size.toLong()), null, profile, model,
                reference = null, source = "file", realtime = false, fileName = name,
            )
        }
    }

    private fun separate(
        blocks: LinkedBlockingQueue<FloatArray>,
        captured: AtomicLong,
        monitor: LivePlayer?,
        profile: VoiceProfile,
        model: String,
        reference: FloatArray?,
        source: String,
        replayOf: String? = null,
        answer: String? = null,
        realtime: Boolean = true,
        extraCandidates: List<VoiceProfile> = emptyList(),
        fileName: String? = null,
    ) {
        VoiceProfile.validate(profile.embedding, "Mẫu ${profile.name}")
        Log.i(TAG, "Tách âm [$source] model=$model, mẫu ${profile.id} (${profile.name}/${profile.label}) ${profile.fingerprint}")
        val embedding = profile.embedding
        val separator = StreamingSeparator(store, "separator_$model.onnx", embedding)
        val filters = filterSettings()
        val highPass = if (filters.highPass) HighPass() else null
        val denoiser = if (filters.rnnoise) RnNoise() else null
        // Khuếch đại / limiter sau thông cao, trước REAL-TSE; bản gốc (input) giữ nguyên để lưu và chấm.
        val gainSettings = inputGainSettings()
        val gain = gainSettings.create()
        if (gain != null) Log.i(TAG, "Tách âm: khuếch đại ${gain.gainDb} dB, limiter=${gain.limiter}")
        var filterNanos = 0L
        val input = Samples()
        val output = Samples()
        var busyNanos = 0L
        var done = 0L
        val waiting = SampleFifo() // đầu vào chưa có đầu ra tương ứng
        val delays = ArrayList<Int>()
        try {
            while (true) {
                val block = blocks.take()
                val started = System.nanoTime()
                // Thông cao trước REAL-TSE; RNNoise sau REAL-TSE để dọn tiếng ồn còn sót.
                val separatedOut = if (block === END) {
                    separator.finish()
                } else {
                    val filtered = highPass?.process(block) ?: block
                    separator.push(gain?.process(filtered) ?: filtered)
                }
                // Bù đúng hệ số khuếch đại cố định để năng lượng sau tách cùng thang với bản gốc.
                val separatedRaw = gain?.compensate(separatedOut) ?: separatedOut
                val separatedAt = System.nanoTime()
                busyNanos += separatedAt - started
                val voice = when {
                    denoiser == null -> separatedRaw
                    block === END -> denoiser.push(separatedRaw) + denoiser.finish()
                    else -> denoiser.push(separatedRaw)
                }
                filterNanos += System.nanoTime() - separatedAt
                output.add(voice)
                if (block === END) break
                input.add(block)
                waiting.append(block)
                if (voice.isEmpty()) continue
                done += voice.size
                monitor?.play(voice, done)
                val reached = monitor?.heard?.takeIf { it > 0 } ?: done
                val delay = ((captured.get() - reached) * 1000 / SAMPLE_RATE).toInt()
                if (realtime) delays.add(delay)
                emit(
                    mapOf(
                        "type" to "live",
                        "original" to peaks(waiting, voice.size),
                        "separated" to peaks(voice, voice.size),
                        "delayMs" to if (realtime) delay else 0,
                        "audible" to (monitor?.audible ?: false),
                    ),
                )
                waiting.drop(voice.size)
            }
        } finally {
            monitor?.stop()
            denoiser?.close()
        }
        if (state != State.PROCESSING) setState(State.PROCESSING)
        val mix = input.join()
        val voice = output.join()
        original = mix
        separated = voice

        // Kết quả giống mẫu nào nhất: để phát hiện tách nhầm người.
        val saved = profiles.list()
        val candidates = (listOf(profile) + extraCandidates + saved).distinctBy { it.id }
        val matches = speakers.matches(voice, candidates)
        val selectedMatch = matches.firstOrNull { it.profile.id == profile.id }
        val best = matches.firstOrNull()
        val mismatch = best != null && selectedMatch != null && best.profile.id != profile.id &&
            best.similarity - selectedMatch.similarity > SpeakerCheck.MISMATCH_MARGIN
        if (mismatch) {
            Log.w(TAG, "Kết quả giống ${best!!.profile.name} (%.2f) hơn mẫu đang chọn ${profile.name} (%.2f)"
                .format(best.similarity, selectedMatch!!.similarity))
            emit(
                mapOf(
                    "type" to "separationWarning",
                    "message" to "Kết quả tách giống giọng ${best.profile.name} (%.2f) hơn giọng đang chọn ${profile.name} (%.2f): model có thể đang tách nhầm người."
                        .format(best.similarity, selectedMatch.similarity),
                ),
            )
        }

        val gateOn = leakGateEnabled()
        // Phân tích từng câu (VAD + LeakGate/ECAPA + STT cả phiên) chỉ hiện ở chế độ nhà phát triển.
        // Tắt thì bỏ hẳn, không nạp STT; phiên vẫn lưu đủ âm thanh, chạy lại phiên khi bật để có phân tích.
        val analyze = developerMode()
        val utterances = if (!analyze) null else try {
            // LeakGate so năng lượng sau/trước REAL-TSE: luôn đưa bản đã tách về thang bản gốc để không lệch.
            analyzeUtterances(mix, gain?.toOriginalScale(voice) ?: voice, embedding, filters, gateOn)
        } catch (e: Exception) {
            Log.w(TAG, "Không phân tích được từng câu: ${e.message}")
            emptyList()
        }
        val seconds = mix.size.toDouble() / SAMPLE_RATE
        val before = speakers.matches(mix, listOf(profile)).firstOrNull()?.similarity
        val result = mapOf(
            "type" to "result",
            "model" to model,
            "source" to source,
            "replayOf" to replayOf,
            "answer" to answer,
            "profile" to profile.toMap(),
            "seconds" to seconds,
            "rtf" to busyNanos / 1e9 / max(seconds, 0.001),
            "denoiseRtf" to if (denoiser == null) null else filterNanos / 1e9 / max(seconds, 0.001),
            "highPass" to filters.highPass,
            "inputGain" to gainSettings.toMap() + mapOf("appliedDb" to gainSettings.effectiveDb) + (gain?.stats() ?: emptyMap()),
            "rnnoise" to filters.rnnoise,
            "latencyMs" to StreamingSeparator.LATENCY_MS,
            "liveDelayMs" to delays.sorted().getOrNull(delays.size * 95 / 100),
            "similarityBefore" to before,
            "similarityAfter" to selectedMatch?.similarity,
            // Bật thông cao thì bản gốc sạch cũng qua cùng bộ lọc, để chấm SI-SDR công bằng (bộ lọc làm lệch pha vùng tần số thấp).
            "sdrBefore" to reference?.let { AudioMath.siSdr(filters.preprocess(mix), filters.preprocess(it)) },
            "sdrAfter" to reference?.let { AudioMath.siSdr(voice, filters.preprocess(it)) },
            "matches" to matches.map { it.toMap() },
            "mismatch" to mismatch,
            "leakGate" to gateOn,
            "utterances" to (utterances ?: emptyList()),
            "utterancesSkipped" to (utterances == null),
        ) + listOfNotNull(
            // Chạy từ file: đặt sẵn tên phiên là tên file (đổi được như các phiên khác). Không có thì không ghi khóa.
            fileName?.let { "name" to it },
        )
        val sessionId = try {
            val meta = org.json.JSONObject(result.filterValues { it !is Double || it.isFinite() })
                .put("device", android.os.Build.MODEL)
                .put("sampleRate", SAMPLE_RATE)
            sessions.save(mix, voice, meta).id
        } catch (e: Exception) {
            Log.w(TAG, "Không lưu được phiên: ${e.message}")
            null
        }
        Log.i(TAG, result.toString())
        val probe = developerMode() && segmentProbeEnabled()
        emit(
            result + mapOf(
                "sessionId" to sessionId,
                "originalWave" to AudioMath.envelope(mix, WAVE_POINTS),
                "separatedWave" to AudioMath.envelope(voice, WAVE_POINTS),
                "segmentProbePending" to probe,
            ),
        )
        // Hiện kết quả trước rồi mới phân tích, vẫn trên luồng xử lý (trạng thái vẫn là đang xử lý tới khi xong).
        if (probe) probeSegments(sessionId, mix, voice, profile, candidates.filter { it.id != profile.id })
        setState(State.IDLE)
    }

    /**
     * Debug ECAPA theo đoạn (chỉ khi bật Developer và ô Debug ECAPA theo đoạn): chạy sau khi tách, chỉ đọc âm thanh,
     * lưu số liệu vào meta.json của phiên rồi gửi cho giao diện. Lỗi ở đây không làm mất phiên hay kết quả.
     */
    private fun probeSegments(sessionId: String?, mix: FloatArray, voice: FloatArray, profile: VoiceProfile, others: List<VoiceProfile>) {
        val map = try {
            val report = SegmentProbe(encoder::embed).run(mix, voice, profile, others)
            Log.i(TAG, "Debug ECAPA theo đoạn: ${report.segments.size} đoạn, %.0f ms, embed ${report.embedCalls} lần, dùng lại ${report.embedReused}".format(report.elapsedMs))
            report.toMap()
        } catch (e: Exception) {
            Log.w(TAG, "Debug ECAPA theo đoạn lỗi: ${e.message}")
            mapOf("version" to SegmentProbe.VERSION, "error" to (e.message ?: e.javaClass.simpleName), "segments" to emptyList<Any>())
        }
        if (sessionId != null) {
            runCatching { sessions.setExtra(sessionId, "segmentProbe", org.json.JSONObject(map)) }
                .onFailure { Log.w(TAG, "Không ghi được Debug ECAPA vào phiên: ${it.message}") }
        }
        emit(mapOf("type" to "segmentProbe", "sessionId" to sessionId, "data" to map))
    }

    // ---- Phân tích từng câu (giống chuỗi của Trò chuyện) ----

    /**
     * Chạy lại trên bản đã tách đúng chuỗi của Trò chuyện để tự kiểm tra: Silero VAD chốt câu, lọc tiếng
     * lọt (tỉ lệ năng lượng sau/trước REAL-TSE, ECAPA khi nghi ngờ và đủ dài) rồi STT trên máy cho từng câu.
     * [mix] và [voice] đã khớp thời gian (cùng độ dài). Không gửi gì ra ngoài.
     */
    private fun analyzeUtterances(
        mix: FloatArray,
        voice: FloatArray,
        embedding: FloatArray,
        filters: FilterSettings,
        gateOn: Boolean,
    ): List<Map<String, Any?>> {
        val frame = SileroVad.FRAME
        val pre = filters.preprocess(mix)
        val probs = SileroVad(store).push(voice)
        val segmenter = Segmenter(700)
        val gate = if (gateOn) LeakGate() else null
        val rec = recognizer()
        val out = ArrayList<Map<String, Any?>>()
        var count = 0
        fun handle(segment: Segment, index: Int) {
            when (segment) {
                Segment.Start -> {
                    gate?.begin()
                    count = 0
                }
                is Segment.Audio -> count++
                is Segment.End -> {
                    val end = index + 1
                    val start = maxOf(0, end - count)
                    if (segment.keep) {
                        val verdict = gate?.decide { audio -> speakerSimilarity(audio, embedding) }
                        // Bỏ bớt im lặng cuối câu (giữ khoảng 200 ms) như khi gửi STT trong Trò chuyện.
                        val last = maxOf(start + 1, end - maxOf(0, segment.silentFrames - 6))
                        val from = start * frame
                        val to = minOf(voice.size, last * frame)
                        val text = transcribe(rec, voice.copyOfRange(from, to))
                        out += mapOf(
                            "from" to from,
                            "to" to to,
                            "startMs" to from * 1000 / SAMPLE_RATE,
                            "endMs" to to * 1000 / SAMPLE_RATE,
                            "kept" to (verdict?.accept ?: true),
                            "reason" to (verdict?.reason ?: "không lọc"),
                            "ratioDb" to verdict?.medianRatioDb,
                            "voicedMs" to verdict?.voicedMs,
                            "peakPostDb" to verdict?.peakPostDb,
                            "similarity" to verdict?.similarity,
                            "ecapaMs" to verdict?.ecapaMs,
                            "text" to text,
                        )
                    }
                    gate?.reset()
                }
            }
        }
        for ((i, p) in probs.withIndex()) {
            val post = voice.copyOfRange(i * frame, (i + 1) * frame)
            gate?.observe(FrameStats(p, FrameStats.rmsDb(post), FrameStats.rmsDb(pre, i * frame, (i + 1) * frame)), post)
            segmenter.accept(post, p) { handle(it, i) }
        }
        segmenter.reset { handle(it, probs.size - 1) } // câu còn dở ở cuối bản thu
        Log.i(TAG, "Phân tích từng câu: ${out.size} câu, lọc tiếng lọt=$gateOn")
        return out
    }

    /** Chép lời một đoạn bằng Sherpa-ONNX trên máy (đệm 0,8 s im lặng để chép nốt chữ cuối). */
    private fun transcribe(rec: com.k2fsa.sherpa.onnx.OnlineRecognizer, audio: FloatArray): String {
        val stream = rec.createStream("")
        return try {
            stream.acceptWaveform(audio, SAMPLE_RATE)
            stream.acceptWaveform(FloatArray(SAMPLE_RATE * 8 / 10), SAMPLE_RATE)
            stream.inputFinished()
            while (rec.isReady(stream)) rec.decode(stream)
            rec.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    /** Nghe riêng một câu của bản đã tách đang mở; trả về đường dẫn tệp tạm để giao diện biết đang phát gì. */
    fun playClip(from: Int, to: Int, original: Boolean = false): String {
        val voice = if (original) this.original else separated
        check(voice.isNotEmpty()) { if (original) "Chưa có bản gốc" else "Chưa có bản đã tách" }
        val clip = voice.copyOfRange(from.coerceIn(0, voice.size), to.coerceIn(0, voice.size))
        val file = File(context.cacheDir, "clip_${if (original) "o_" else ""}${from}_$to.wav")
        writeWav(file, clip)
        player.stop()
        filePlayer.play(file)
        return file.absolutePath
    }

    // ---- Phiên test đã lưu ----

    fun listSessions(): List<Map<String, Any?>> = sessions.list().map { s ->
        val m = s.meta
        mapOf(
            "id" to s.id,
            "createdAt" to m.optLong("createdAt"),
            "source" to m.optString("source"),
            "replayOf" to m.optString("replayOf").takeIf { it.isNotEmpty() && it != "null" },
            "profileName" to m.optJSONObject("profile")?.optString("name"),
            "profileLabel" to m.optJSONObject("profile")?.optString("label"),
            "model" to m.optString("model"),
            "seconds" to m.optDouble("seconds"),
            "similarityAfter" to m.optDouble("similarityAfter").takeIf { !it.isNaN() },
            "sdrAfter" to m.optDouble("sdrAfter").takeIf { !it.isNaN() },
            "mismatch" to m.optBoolean("mismatch"),
            "name" to m.optString("name").takeIf { it.isNotEmpty() },
            "answer" to m.optString("answer").takeIf { it.isNotBlank() && it != "null" },
            "highPass" to m.optBoolean("highPass"),
            "rnnoise" to m.optBoolean("rnnoise"),
            "inputGain" to m.optJSONObject("inputGain")?.let { jsonToMap(it) },
        )
    }

    fun deleteSession(id: String) = sessions.delete(id)

    fun renameSession(id: String, name: String) = sessions.rename(id, name)

    /** Lưu đáp án (chữ đúng người dùng đã nói) cho phiên, để so với chữ STT. Rỗng thì xóa đáp án. */
    fun setAnswer(id: String, text: String) = sessions.setAnswer(id, text)

    /** Mở lại một phiên: nạp âm thanh để nghe A/B và hiện lại kết quả đã lưu. */
    fun loadSession(id: String) {
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        val saved = checkNotNull(sessions.get(id)) { "Không còn phiên $id" }
        submit {
            val mix = saved.raw()
            val voice = saved.separated()
            original = mix
            separated = voice
            emit(
                jsonToMap(saved.meta) + mapOf(
                    "type" to "result",
                    "sessionId" to id,
                    "originalWave" to AudioMath.envelope(mix, WAVE_POINTS),
                    "separatedWave" to AudioMath.envelope(voice, WAVE_POINTS),
                ),
            )
        }
    }

    private fun jsonToMap(json: org.json.JSONObject): Map<String, Any?> =
        json.keys().asSequence().associateWith { key -> unwrap(json.get(key)) }

    private fun unwrap(value: Any?): Any? = when (value) {
        org.json.JSONObject.NULL -> null
        is org.json.JSONObject -> jsonToMap(value)
        is org.json.JSONArray -> (0 until value.length()).map { unwrap(value.get(it)) }
        else -> value
    }

    // ---- Bộ lọc âm thanh ----

    private val audioPrefs = context.getSharedPreferences("audio", Context.MODE_PRIVATE)

    /** Thông cao 80 Hz trước REAL-TSE, RNNoise sau REAL-TSE. Mặc định khi mới cài nằm ở AppDefaults. */
    fun filterSettings() = FilterSettings(
        highPass = audioPrefs.getBoolean("highPass", AppDefaults.HIGH_PASS),
        rnnoise = audioPrefs.getBoolean("rnnoise", AppDefaults.RNNOISE),
    )

    /** Khuếch đại trước REAL-TSE và limiter của tab Tách giọng (không dùng cho đăng ký, Trò chuyện). */
    fun inputGainSettings() = InputGainSettings(
        audioPrefs.getBoolean("inputGain", AppDefaults.INPUT_GAIN),
        audioPrefs.getInt("inputGainDb", AppDefaults.INPUT_GAIN_DB),
        audioPrefs.getBoolean("limiter", AppDefaults.LIMITER),
        audioPrefs.getBoolean("inputGainRestore", AppDefaults.INPUT_GAIN_RESTORE),
    )

    fun setInputGain(on: Boolean, db: Int, limiter: Boolean, restore: Boolean) {
        val s = InputGainSettings(on, InputGainSettings.snap(db), limiter, restore)
        audioPrefs.edit().putBoolean("inputGain", s.gainOn).putInt("inputGainDb", s.gainDb).putBoolean("limiter", s.limiter)
            .putBoolean("inputGainRestore", s.restore).apply()
        Log.i(TAG, "Khuếch đại trước REAL-TSE: ${s.toMap()}")
    }

    fun setFilters(highPass: Boolean, rnnoise: Boolean) {
        audioPrefs.edit().putBoolean("highPass", highPass).putBoolean("rnnoise", rnnoise).apply()
        Log.i(TAG, "Bộ lọc: thông cao=$highPass, RNNoise=$rnnoise")
    }

    // ---- Kho học tập ----

    /** Kho học tập lưu trên máy; đổi dữ liệu thì báo giao diện tải lại. */
    val learning = com.example.project_1.learning.LearningStore(File(context.filesDir, "learning/learning.json")) {
        emit(mapOf("type" to "learningChanged"))
    }
    private val learningWorker = Executors.newSingleThreadExecutor()

    fun learningSnapshot(): Map<String, Any?> = learning.snapshot()

    /** Gemini dùng để tra nghĩa khi lưu bằng tay; null nếu chưa có API key (khi đó lưu không kèm nghĩa). */
    private fun explainClient(): GeminiClient? {
        val key = settings.getString(KEY, null) ?: return null
        val models = linkModels.ifEmpty {
            GeminiClient.candidates(settings.getString(MODEL, DEFAULT_MODEL)!!, settings.getString(MODELS, null)?.split(',').orEmpty())
        }
        return GeminiClient(key, models)
    }

    private fun explain(word: String?, sentence: String): Triple<String, String, String> {
        val client = explainClient() ?: return Triple("", "", "")
        return try {
            client.explain(word, sentence)
        } catch (e: Exception) {
            Log.w(TAG, "Không tra được nghĩa: ${e.message}")
            Triple("", "", "")
        } finally {
            client.close()
        }
    }

    /** Lưu một từ chọn trong câu: tra nghĩa theo ngữ cảnh rồi thêm (không trùng, nhiều nghĩa gộp một bản ghi). */
    fun learningAddWord(word: String, sentence: String, done: (Map<String, Any?>?, String?) -> Unit) {
        learningWorker.execute {
            try {
                val clean = com.example.project_1.learning.LearningBook.cleanWord(word)
                require(clean.isNotEmpty()) { "Chưa chọn từ" }
                val existing = learning.read { it.findWord(clean) }
                val (meaning, sentenceVi, language) = explain(clean, sentence)
                val result = learning.edit { it.addWord(clean, meaning, sentence, sentenceVi, language) }
                Log.i(TAG, "Lưu từ $clean -> ${result.outcome} (đã có trước: ${existing != null})")
                done(mapOf("outcome" to result.outcome.name.lowercase(), "word" to result.word.text, "meaning" to meaning), null)
            } catch (e: Exception) {
                done(null, e.message ?: "Không lưu được từ")
            }
        }
    }

    /** Lưu các câu đã chọn (kèm bản dịch nếu tra được); câu đã có thì bỏ qua. */
    fun learningAddSentences(sentences: List<String>, context: String, done: (Map<String, Any?>?, String?) -> Unit) {
        learningWorker.execute {
            try {
                var added = 0
                var existed = 0
                for (text in sentences.map { it.trim() }.filter { it.isNotEmpty() }) {
                    if (learning.read { it.findSentence(text) } != null) {
                        existed++
                        continue
                    }
                    val (_, translation, language) = explain(null, text)
                    val r = learning.edit { it.addSentence(text, translation, context, language) }
                    if (r.outcome == com.example.project_1.learning.AddSentenceOutcome.ADDED) added++ else existed++
                }
                done(mapOf("added" to added, "existed" to existed), null)
            } catch (e: Exception) {
                done(null, e.message ?: "Không lưu được câu")
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun learningUpdateWord(id: Long, text: String, meanings: List<Map<String, Any?>>) {
        learning.edit { b ->
            b.updateWord(id, text, meanings.map { Triple(it["meaning"] as? String ?: "", it["example"] as? String ?: "", it["exampleVi"] as? String ?: "") })
        }
    }

    fun learningDeleteWord(id: Long) = learning.edit { it.removeWord(id) }

    fun learningSetStatus(id: Long, learned: Boolean) = learning.edit {
        it.setStatus(id, if (learned) com.example.project_1.learning.WordStatus.LEARNED else com.example.project_1.learning.WordStatus.LEARNING)
    }

    fun learningUpdateSentence(id: Long, text: String, translation: String) = learning.edit { it.updateSentence(id, text, translation) }

    fun learningDeleteSentence(id: Long) = learning.edit { it.removeSentence(id) }

    fun learningSetSettings(wordsPerReply: Int, usesToLearn: Int) = learning.edit {
        it.settings.wordsPerReply = wordsPerReply.coerceIn(0, 10)
        it.settings.usesToLearn = usesToLearn.coerceIn(1, 20)
    }

    private var previewSpeaker: Speaker? = null

    /** Phát âm một từ/câu trong Kho học tập bằng giọng đọc của máy (TTS sẵn có). */
    fun speakText(text: String, language: String) {
        learningWorker.execute {
            val voice = speaker ?: previewSpeaker ?: Speaker(context, ::warn).also { previewSpeaker = it }
            voice.stop()
            voice.say(text, language)
        }
    }

    // ---- Tệp âm thanh đã lưu ----

    fun audioFileList(): List<Map<String, Any?>> = audioFiles.list()

    /** Nghe một tệp đã lưu (bản đăng ký hoặc bản của phiên test). */
    fun playFile(path: String) {
        player.stop()
        filePlayer.play(audioFiles.checked(path))
    }

    fun stopFile() = filePlayer.stop()

    fun shareFile(path: String, wholeSession: Boolean) = audioFiles.share(path, wholeSession)

    fun openFile(path: String) = audioFiles.open(path)

    // ---- Theo dõi RAM/CPU ----

    /** Bật/tắt gửi số đo RAM/CPU mỗi giây cho giao diện. */
    fun watchStats(on: Boolean) {
        statsFanout.toUi = if (on) emit else null
        updateStatsTimer()
    }

    /** Chạy một nhịp đo mỗi giây khi giao diện hoặc thông báo cần; không ai cần thì dừng. */
    @Synchronized
    private fun updateStatsTimer() {
        if (!statsFanout.active) {
            statsTimer?.shutdownNow()
            statsTimer = null
        } else if (statsTimer == null) {
            statsTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor().also {
                it.scheduleWithFixedDelay({ statsFanout.tick() }, 0, 1, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
    }

    /** Thông tin Gemini đã lưu. Không bao giờ trả API key về giao diện, chỉ 4 ký tự cuối. */
    fun geminiStatus(): Map<String, Any?> {
        val key = settings.getString(KEY, null)
        return mapOf(
            "keyHint" to key?.takeLast(4),
            "model" to settings.getString(MODEL, DEFAULT_MODEL),
            "speechRate" to settings.getFloat(SPEECH_RATE, AppDefaults.SPEECH_RATE).toDouble(),
            "models" to settings.getString(MODELS, null)?.split(',')?.filter { it.isNotEmpty() }.orEmpty(),
        )
    }

    /** Kiểm tra key bằng cách lấy danh sách model, rồi mới lưu. Chạy trên luồng riêng. */
    fun saveGemini(key: String?, model: String?, done: (Map<String, Any?>?, String?) -> Unit) {
        thread(name = "gemini-check") {
            try {
                val apiKey = key?.trim()?.takeIf { it.isNotEmpty() } ?: settings.getString(KEY, null)
                    ?: error("Hãy nhập API key")
                val models = GeminiClient.listModels(apiKey)
                check(models.isNotEmpty()) { "Key này không dùng được model Gemini nào" }
                val chosen = model?.takeIf { it in models }
                    ?: settings.getString(MODEL, null)?.takeIf { it in models }
                    ?: DEFAULT_MODEL.takeIf { it in models }
                    ?: models.firstOrNull { it.contains("flash") } ?: models.first()
                settings.edit()
                    .putString(KEY, apiKey)
                    .putString(MODEL, chosen)
                    .putString(MODELS, models.joinToString(","))
                    .apply()
                done(geminiStatus(), null)
            } catch (e: Exception) {
                done(null, e.message ?: "Không kiểm tra được API key")
            }
        }
    }

    /** Lưu tốc độ đọc và áp dụng ngay cho câu trả lời kế tiếp. */
    fun setSpeechRate(value: Float) {
        val rate = value.coerceIn(0.5f, 2f)
        settings.edit().putFloat(SPEECH_RATE, rate).apply()
        speaker?.rate = rate
    }

    fun forgetGemini() {
        settings.edit().remove(KEY).remove(MODEL).remove(MODELS).apply() // giữ tốc độ đọc
        disconnectChat()
    }

    // ---- Kết nối chat: dựng khi mở tab Trò chuyện, giữ tới khi thoát app ----

    private enum class Link { NONE, CONNECTING, READY, FAILED }

    @Volatile private var link = Link.NONE
    @Volatile private var linkGeneration = 0
    @Volatile private var linkModels: List<String> = emptyList()
    @Volatile private var linkLatency = 0L
    @Volatile private var linkMessage: String? = null
    @Volatile private var speaker: Speaker? = null
    private var keepAlive: java.util.concurrent.ScheduledExecutorService? = null

    fun chatStatus(): Map<String, Any?> = mapOf(
        "state" to link.name.lowercase(),
        "model" to linkModels.firstOrNull(),
        "latencyMs" to linkLatency,
        "message" to linkMessage,
    )

    private fun emitLink() = emit(mapOf("type" to "connection") + chatStatus())

    /** Model chép lời, nạp một lần và giữ lại (vài giây nên không nạp lại mỗi lần). */
    @Synchronized
    private fun recognizer(): com.k2fsa.sherpa.onnx.OnlineRecognizer =
        recognizer ?: StreamingAsr.load(context.assets).also { recognizer = it }

    /**
     * Mở kết nối chat: dò model Gemini nào đang trả lời nhanh (đồng thời mở sẵn kết nối HTTPS),
     * và nạp sẵn mọi thứ chạy trên máy (tách giọng, VAD, chép lời, giọng đọc).
     * Gọi lại khi đã kết nối thì chỉ báo trạng thái, trừ khi [force].
     */
    fun connectChat(force: Boolean) {
        val generation: Int
        synchronized(this) {
            if (!force && (link == Link.CONNECTING || link == Link.READY)) {
                emitLink()
                return
            }
            generation = ++linkGeneration
            link = Link.CONNECTING
            linkMessage = null
        }
        emitLink()
        thread(name = "chat-connect") {
            try {
                val key = settings.getString(KEY, null) ?: error("Hãy nhập Gemini API key")
                val order = GeminiClient.candidates(
                    settings.getString(MODEL, DEFAULT_MODEL)!!,
                    settings.getString(MODELS, null)?.split(',').orEmpty(),
                ).toMutableList()
                // Nạp phần chạy trên máy song song với lúc dò mạng.
                val local = thread(name = "chat-preload") {
                    worker.submit {
                        store.useThreads(modelThreads())
                        store.session("separator_int8.onnx")
                        store.session("silero_vad.onnx", threads = 1)
                    }.get()
                    recognizer()
                    val voice = speaker ?: Speaker(context, ::warn).also { speaker = it }
                    voice.rate = settings.getFloat(SPEECH_RATE, AppDefaults.SPEECH_RATE)
                    voice.warmUp()
                }
                var picked: String? = null
                var failure: Exception? = null
                for (model in order) {
                    try {
                        linkLatency = GeminiClient.probe(key, model)
                        picked = model
                        break
                    } catch (e: java.io.IOException) {
                        if (e is GeminiException && !e.transient) throw e
                        failure = e
                        Log.w(TAG, "$model không phản hồi lúc kết nối (${e.javaClass.simpleName})")
                    }
                }
                if (picked == null) throw failure ?: IllegalStateException("Không model Gemini nào phản hồi")
                order.remove(picked)
                order.add(0, picked)
                local.join()
                if (generation != linkGeneration) return@thread
                linkModels = order
                link = Link.READY
                Log.i(TAG, "Đã kết nối chat: $picked (${linkLatency} ms)")
                scheduleKeepAlive(key, generation)
            } catch (e: Exception) {
                if (generation != linkGeneration) return@thread
                link = Link.FAILED
                linkMessage = e.message ?: "Không kết nối được"
            }
            emitLink()
        }
    }

    /** Cứ 4 phút gửi một lệnh nhẹ để kết nối HTTPS không bị đóng; hỏng thì tự kết nối lại. */
    @Synchronized
    private fun scheduleKeepAlive(key: String, generation: Int) {
        keepAlive?.shutdownNow()
        keepAlive = Executors.newSingleThreadScheduledExecutor().also { timer ->
            timer.scheduleWithFixedDelay({
                if (generation != linkGeneration) return@scheduleWithFixedDelay
                try {
                    GeminiClient.keepAlive(key, linkModels.first())
                } catch (e: Exception) {
                    Log.w(TAG, "Giữ kết nối lỗi (${e.javaClass.simpleName}), kết nối lại")
                    connectChat(force = true)
                }
            }, KEEP_ALIVE_MINUTES, KEEP_ALIVE_MINUTES, java.util.concurrent.TimeUnit.MINUTES)
        }
    }

    /** Đóng kết nối chat; chỉ gọi khi thoát app hoặc xóa API key. */
    @Synchronized
    fun disconnectChat() {
        linkGeneration++
        keepAlive?.shutdownNow()
        keepAlive = null
        speaker?.shutdown()
        speaker = null
        link = Link.NONE
        linkModels = emptyList()
        emitLink()
    }

    /**
     * Trò chuyện: tách giọng bạn, Silero VAD chốt từng câu, Gemini chép lời và trả lời,
     * rồi máy đọc câu trả lời lên.
     */
    fun startConversation(model: String, silenceMs: Int, selfTest: Boolean = false, sendAudio: Boolean = false, script: String? = null) {
        check(state == State.IDLE) { "Đang bận" }
        // Tự kiểm tra đọc âm thanh mẫu (demo/*.wav), không có trong bản release gọn.
        check(!(selfTest && AppDefaults.RELEASE_LITE)) { "Bản này không có âm thanh mẫu để tự kiểm tra" }
        val apiKey = settings.getString(KEY, null) ?: error("Hãy nhập Gemini API key trước")
        val test = if (selfTest) SelfTest(context, if (script == "learning") SelfTest.LEARNING_SCRIPT else SelfTest.SCRIPT) else null
        val saved = if (test == null) selectedProfile("Trò chuyện").embedding else null
        player.stop()
        val voice = speaker
        check(link == Link.READY && voice != null) { "Chưa kết nối xong, chờ một chút rồi bấm lại" }
        val client = GeminiClient(apiKey, linkModels)
        val blocks = LinkedBlockingQueue<FloatArray>()
        val helper = Assistant(
            voice, client, emit, { emitPhase() },
            onTurnDone = { resumeMic(blocks) },
            learning = learning,
            tools = com.example.project_1.learning.LearningTools(learning, client::verify) { note ->
                emit(mapOf("type" to "learningNote", "message" to note))
            },
        )
        helper.sendAudio = sendAudio
        listening = true
        assistant = helper
        conversation = blocks
        this.selfTest = test
        phase = ""
        micYielded = false
        if (test == null) {
            arbiter = MicArbiter(context, { recorder?.sessionId }, { yieldMic(blocks) }, { reclaimMic(blocks) })
                .also { it.start() }
        }
        serviceOn = true
        watchStatus(true)
        ConversationService.start(context)
        setState(State.CONVERSING)
        emitPhase()
        submit {
            var asr: StreamingAsr? = null
            try {
                val embedding = saved ?: run {
                    warn("Tự kiểm tra: máy đang tạo giọng đọc thử…")
                    test!!.prepare(::warn)
                    encoder.embed(AudioMath.keepVoiced(filterSettings().preprocess(test.enrollment)))
                }
                val rec = recognizer()
                asr = StreamingAsr(rec, onPartial = { emit(mapOf("type" to "partial", "text" to it)) }) { text, audio ->
                    Log.i(TAG, "ASR chốt câu (${audio.size * 1000 / SAMPLE_RATE} ms âm thanh): $text")
                    helper.submit(text, audio)
                }
                if (state != State.CONVERSING) return@submit
                if (test != null) {
                    warn("Tự kiểm tra: máy tự đọc ${test.lineCount} câu, có tiếng người khác chen vào.")
                    thread(name = "selftest-source") { test.feed(blocks, helper, END) { listening } }
                } else {
                    warn(null)
                    openMic(blocks)
                }
                converse(blocks, embedding, model, silenceMs, asr)
            } finally {
                arbiter?.stop()
                arbiter = null
                micYielded = false
                serviceOn = false
                watchStatus(false)
                ConversationService.stop(context)
                Notices.clearAll(context)
                stopRecorder()
                test?.cancelled = true
                this.selfTest = null
                asr?.close()
                helper.shutdown()
                assistant = null
                if (state == State.CONVERSING) setState(State.IDLE)
            }
        }
    }

    private fun warn(message: String?) = emit(mapOf("type" to "warning", "message" to message))

    /** Đổi chế độ gửi ngay cả khi đang trò chuyện. */
    fun setSendAudio(value: Boolean) {
        assistant?.sendAudio = value
    }

    /** Micro có đang ghi không. Tắt từ lúc VAD chốt câu đến khi xong lượt trả lời. */
    @Volatile private var listening = true

    /** VAD vừa chốt một câu thật: tắt micro, không ghi và không tách giọng trong lúc chờ trả lời. */
    private fun pauseMic() {
        listening = false
        stopRecorder() // các khối còn chờ trong hàng đợi sẽ bị bỏ qua
    }

    /** Xong lượt (đã đọc xong trả lời, hoặc không có gì để trả lời): bật lại micro. */
    private fun resumeMic(blocks: LinkedBlockingQueue<FloatArray>) {
        Thread.sleep(RESUME_DELAY_MS) // chờ tiếng loa tắt hẳn trong phòng
        if (state != State.CONVERSING || conversation !== blocks || listening) return
        blocks.put(PAUSE) // báo luồng xử lý xóa trạng thái câu cũ trước khi nghe tiếp
        listening = true
        openMic(blocks)
    }

    // ---- Nhường micro cho ứng dụng khác ----

    private var arbiter: MicArbiter? = null
    /** Foreground service (thông báo cố định) đang chạy. */
    @Volatile private var serviceOn = false
    @Volatile private var micYielded = false

    /** Mở micro, trừ khi ứng dụng khác đang dùng (khi đó nhường luôn). */
    private fun openMic(blocks: LinkedBlockingQueue<FloatArray>) {
        if (selfTest != null || micYielded) return
        if (arbiter?.yieldIfBusy() == true) return
        startRecorder(blocks::put)
    }

    /** Ứng dụng khác cần micro: tắt micro của mình, bỏ câu đang nói dở, báo cho người dùng. */
    private fun yieldMic(blocks: LinkedBlockingQueue<FloatArray>) {
        if (micYielded) return
        micYielded = true
        stopRecorder()
        blocks.put(YIELD)
        phase = ""
        emitPhase()
        Notices.alert(
            context,
            "Đã nhường micro",
            "Ứng dụng khác đang dùng micro. Trò chuyện tạm ngừng nghe và sẽ tự tiếp tục khi micro rảnh.",
        )
    }

    /** Micro rảnh trở lại: mở lại (nếu đang tới lượt nghe) và báo cho người dùng. */
    private fun reclaimMic(blocks: LinkedBlockingQueue<FloatArray>) {
        if (!micYielded) return
        micYielded = false
        if (state != State.CONVERSING || conversation !== blocks) return
        if (listening) {
            blocks.put(PAUSE)
            openMic(blocks)
        }
        phase = ""
        emitPhase()
        Notices.alert(context, "Đã lấy lại micro", "Micro đã rảnh, tiếp tục trò chuyện.")
    }

    fun stopConversation() {
        if (state != State.CONVERSING) return
        selfTest?.cancelled = true
        stopRecorder()
        conversation?.put(END)
        conversation = null
        assistant?.shutdown()
    }

    @Volatile private var hearing = false

    private fun emitPhase() {
        val helper = assistant ?: return
        val next = when {
            helper.speaking -> "speaking"
            hearing -> "hearing"
            helper.working -> "thinking"
            else -> "listening"
        }
        val key = "$next/${helper.paused}/$micYielded"
        if (key == phase) return
        phase = key
        emit(mapOf("type" to "phase", "value" to next, "paused" to helper.paused, "micYielded" to micYielded))
        statusText = when {
                micYielded -> "Đã nhường micro cho ứng dụng khác, sẽ tự tiếp tục"
                helper.paused -> "Tạm dừng. Gọi \"Duy\" để tiếp tục"
                next == "speaking" -> "Đang đọc câu trả lời"
                next == "hearing" -> "Bạn đang nói…"
                next == "thinking" -> "Đang nghĩ…"
                else -> "Đang nghe"
        }
        pushStatus()
    }

    /** Trạng thái trò chuyện cho thông báo (Đang nghe, Đang nghĩ…). */
    @Volatile private var statusText = "Đang nghe"

    /** Cập nhật thông báo cố định: trạng thái + RAM/CPU của app (để theo dõi khi chạy nền). */
    private fun pushStatus(sample: Map<String, Any?>? = null) {
        if (!serviceOn) return
        // Dùng số đo chung gần nhất, không đo riêng (đo riêng làm khoảng đo CPU của giao diện bị lệch).
        val s = sample ?: statsFanout.latestOrSample()
        val ram = "RAM %.0f MB (%.1f%%)".format(s["appRamMb"] as Double, s["appRamPercent"] as Double)
        val cpu = (s["appCpuPercent"] as Double?)?.let { "CPU %.0f%%".format(it) } ?: "CPU …"
        Notices.updateStatus(context, statusText, "Trò chuyện · $ram · $cpu")
    }

    private fun watchStatus(on: Boolean) {
        statsFanout.toNotice = if (on) { s -> pushStatus(s) } else null
        updateStatsTimer()
    }

    /**
     * Một luồng cho mọi khối âm thanh: REAL-TSE tách giọng, Silero VAD chấm từng khung 32 ms,
     * Segmenter gửi ngay các khung trong câu cho ASR (chạy song song trên luồng riêng) và
     * gửi dấu chốt câu đúng chỗ VAD dừng, nên ASR luôn có đủ dữ liệu của câu.
     */
    private fun converse(
        blocks: LinkedBlockingQueue<FloatArray>,
        embedding: FloatArray,
        model: String,
        silenceMs: Int,
        asr: StreamingAsr,
        gateOn: Boolean = leakGateEnabled(),
        onVerdict: ((LeakVerdict, Boolean) -> Unit)? = null,
    ) {
        // Tạo mới mỗi lần bật lại micro: giữ trạng thái cũ qua khoảng tắt micro làm méo âm thanh lúc nối.
        var separator = StreamingSeparator(store, "separator_$model.onnx", embedding)
        var vad = SileroVad(store)
        val filters = filterSettings()
        var highPass = if (filters.highPass) HighPass() else null
        var denoiser = if (filters.rnnoise) RnNoise() else null
        Log.i(TAG, "Trò chuyện: bộ lọc ${filters.toMap()}, lọc tiếng lọt=$gateOn")
        val segmenter = Segmenter(silenceMs)
        // Mẫu trước REAL-TSE, khớp từng mẫu với đầu ra (REAL-TSE và RNNoise đã bù trễ). Giới hạn 3 s.
        // Tắt lọc thì không tạo gì cả: không đồng bộ, không tính RMS, không LeakGate, không ECAPA.
        val tap = if (gateOn) AlignedTap(SAMPLE_RATE * 3) else null
        val gate = if (gateOn) LeakGate() else null
        val frames = SampleFifo()
        var lagLogged = 0L
        fun updateHearing() {
            if (hearing != segmenter.inSpeech) {
                hearing = segmenter.inSpeech
                emitPhase()
            }
        }
        while (true) {
            val block = blocks.take()
            if (block === END) break
            if (block === PAUSE || block === YIELD) {
                // YIELD: micro bị lấy giữa chừng, câu đang nói dở không đủ nên bỏ.
                segmenter.reset(discard = block === YIELD, out = asr::push)
                frames.clear()
                tap?.reset()
                gate?.reset()
                separator = StreamingSeparator(store, "separator_$model.onnx", embedding)
                vad = SileroVad(store)
                highPass = if (filters.highPass) HighPass() else null
                denoiser?.close()
                denoiser = if (filters.rnnoise) RnNoise() else null
                updateHearing()
                emit(mapOf("type" to "vad", "value" to 0.0))
                continue
            }
            if (blocks.size > LAG_BLOCKS && System.nanoTime() - lagLogged > 5_000_000_000L) {
                lagLogged = System.nanoTime()
                Log.w(TAG, "Xử lý chậm hơn thời gian thực: còn ${blocks.size} khối chờ")
            }
            if (!listening) continue // khối thu trước lúc tắt micro
            val before = highPass?.process(block) ?: block
            tap?.push(before)
            val separatedRaw = separator.push(before)
            val voice = denoiser?.push(separatedRaw) ?: separatedRaw
            if (voice.isEmpty()) continue
            val probs = vad.push(voice)
            frames.append(voice)
            var peak = 0f
            for (p in probs) {
                val frame = frames.take(SileroVad.FRAME)
                peak = max(peak, p)
                if (!listening) break
                // Số liệu khung: mức sau / trước REAL-TSE trên đúng cùng một đoạn thời gian.
                if (gate != null && tap != null) {
                    gate.observe(FrameStats(p, FrameStats.rmsDb(frame), tap.takeRmsDb(SileroVad.FRAME)), frame)
                }
                segmenter.accept(frame, p) { segment ->
                    when (segment) {
                        Segment.Start -> {
                            gate?.begin()
                            asr.push(segment)
                        }
                        is Segment.Audio -> asr.push(segment)
                        is Segment.End -> {
                            var keep = segment.keep
                            if (segment.keep && gate != null) {
                                val verdict = gate.decide { audio -> speakerSimilarity(audio, embedding) }
                                Log.i(TAG, "Lọc tiếng lọt: $verdict")
                                onVerdict?.invoke(verdict, true)
                                if (!verdict.accept) {
                                    keep = false
                                    emit(mapOf("type" to "leakNote", "message" to "Bỏ qua một câu nghi là tiếng người khác lọt vào (${verdict.reason})"))
                                }
                            }
                            gate?.reset()
                            asr.push(if (keep == segment.keep) segment else Segment.End(false, segment.silentFrames))
                            if (keep) pauseMic()
                        }
                    }
                }
            }
            updateHearing()
            emit(mapOf("type" to "vad", "value" to peak.toDouble()))
        }
        if (tap != null && (tap.dropped > 0 || tap.underflows > 0)) Log.w(TAG, "Đồng bộ trước/sau: bỏ ${tap.dropped} mẫu, thiếu ${tap.underflows} lần")
        denoiser?.close()
        hearing = false
    }

    /**
     * Bài đo cục bộ cho lọc tiếng lọt (chỉ bản debug, mở bằng ADB): chạy đúng chuỗi Trò chuyện
     * (REAL-TSE -> VAD -> LeakGate -> ASR trên máy) với các câu dựng sẵn có nhãn từ âm thanh demo.
     * Không gọi Gemini, không đụng mẫu giọng hay phiên của người dùng. Kết quả ghi vào logcat (LeakBench).
     */
    fun runLeakBench(gateOn: Boolean, model: String = "int8") {
        check(state == State.IDLE) { "Đang bận" }
        setState(State.DEMO)
        submit {
            fun asset(name: String) = readWav(context.assets.open("demo/$name.wav"))
            val male = asset("target")
            val female = asset("others")
            fun slice(x: FloatArray, from: Double, to: Double, gain: Float) =
                FloatArray(((to - from) * SAMPLE_RATE).toInt()) { i -> x[(from * SAMPLE_RATE).toInt() + i % (x.size - (from * SAMPLE_RATE).toInt())] * gain }
            fun mix(a: FloatArray, b: FloatArray) = FloatArray(maxOf(a.size, b.size)) { i ->
                ((if (i < a.size) a[i] else 0f) + (if (i < b.size) b[i] else 0f)).coerceIn(-1f, 1f)
            }
            // Câu có nhãn: giọng đích (nam) = người dùng, giọng nữ = người khác.
            val cases = listOf(
                Triple("A chồng tiếng, đích 0 dB", true, mix(slice(male, 0.0, 3.5, 0.6f), slice(female, 0.0, 3.5, 0.6f))),
                Triple("B chỉ tiếng lọt", false, slice(female, 3.5, 7.0, 0.6f)),
                Triple("C đích nói nhỏ -12 dB", true, slice(male, 3.5, 7.0, 0.15f)),
                Triple("D chồng tiếng, đích -10 dB", true, mix(slice(male, 6.5, 10.0, 0.19f), slice(female, 6.5, 10.0, 0.6f))),
                Triple("E tiếng lọt to +6 dB", false, slice(female, 0.0, 3.5, 1.0f)),
            )
            val enrolled = speakers.enroll(filterSettings().preprocess(asset("enroll")))
            val rec = recognizer()
            val blocks = LinkedBlockingQueue<FloatArray>()
            val verdicts = ArrayList<LeakVerdict>()
            val texts = ArrayList<String>()
            listening = true
            val asr = StreamingAsr(rec, onPartial = {}) { text, _ ->
                texts += text
                // Không có trợ lý: chép xong thì bật lại "micro" ngay như khi lượt trả lời kết thúc.
                blocks.put(PAUSE)
                listening = true
            }
            // Đo CPU/RAM mỗi giây bằng bộ đo của app.
            val cpu = ArrayList<Double>()
            val ram = ArrayList<Double>()
            // Bộ đo riêng: không làm lệch khoảng đo CPU của thanh RAM/CPU và thông báo.
            val benchStats = SystemStats(context)
            val sampler = Executors.newSingleThreadScheduledExecutor()
            benchStats.sample()
            sampler.scheduleWithFixedDelay({
                val s = benchStats.sample()
                (s["appCpuPercent"] as Double?)?.let { cpu += it }
                ram += s["appRamMb"] as Double
            }, 1, 1, java.util.concurrent.TimeUnit.SECONDS)
            val started = System.nanoTime()
            thread(name = "leak-bench-source") {
                var fed = 0L
                fun feed(x: FloatArray) {
                    var at = 0
                    while (at < x.size) {
                        val end = minOf(at + DEMO_BLOCK, x.size)
                        fed += end - at
                        val due = started + fed * 1_000_000_000L / SAMPLE_RATE
                        Thread.sleep(max(0L, (due - System.nanoTime()) / 1_000_000))
                        blocks.put(x.copyOfRange(at, end))
                        at = end
                    }
                }
                feed(FloatArray(SAMPLE_RATE)) // 1 s im lặng đầu
                for ((label, _, audio) in cases) {
                    Log.i("LeakBench", "Phát $label")
                    feed(audio)
                    feed(FloatArray(SAMPLE_RATE * 3 / 2)) // 1,5 s im lặng để VAD chốt câu
                }
                feed(FloatArray(SAMPLE_RATE))
                blocks.put(END)
            }
            try {
                converse(blocks, enrolled.embedding, model, 700, asr, gateOn) { v, _ -> verdicts += v }
            } finally {
                Thread.sleep(1500) // chờ ASR chép nốt câu cuối
                sampler.shutdownNow()
                asr.close()
                listening = true
            }
            val seconds = (System.nanoTime() - started) / 1e9
            Log.i("LeakBench", "=== Lọc tiếng lọt ${if (gateOn) "BẬT" else "TẮT"}, model $model, ${"%.1f".format(seconds)} s ===")
            verdicts.forEachIndexed { i, v -> Log.i("LeakBench", "Câu ${i + 1}: $v") }
            Log.i("LeakBench", "Câu đã đánh giá: ${verdicts.size}, gửi STT: ${texts.size}, chữ: $texts")
            val ecapa = verdicts.mapNotNull { it.ecapaMs }
            Log.i(
                "LeakBench",
                "CPU app TB %.1f%% / max %.1f%%, RAM TB %.0f MB / max %.0f MB, ECAPA %s".format(
                    cpu.average(), cpu.maxOrNull() ?: 0.0, ram.average(), ram.maxOrNull() ?: 0.0,
                    if (!gateOn) "không áp dụng (tắt lọc)" else if (ecapa.isEmpty()) "CHƯA KÍCH HOẠT lần nào" else "${ecapa.size} lần, ${ecapa.joinToString()} ms",
                ),
            )
            setState(State.IDLE)
        }
    }

    /** Độ giống mẫu giọng (ECAPA sẵn có) của đoạn sau REAL-TSE; null nếu có tiếng dưới 1 giây. */
    private fun speakerSimilarity(audio: FloatArray, embedding: FloatArray): Double? {
        val voiced = AudioMath.keepVoiced(audio)
        if (voiced.size < SAMPLE_RATE) return null
        // ECAPA lỗi thì coi như không có kết quả: LeakGate sẽ ưu tiên giữ câu (trừ khi bị giảm cực mạnh).
        return try {
            AudioMath.cosine(encoder.embed(voiced), embedding)
        } catch (e: Exception) {
            Log.w(TAG, "ECAPA lỗi, bỏ qua bước so giọng: ${e.message}")
            null
        }
    }

    /** Lọc tiếng người khác lọt vào trong Trò chuyện (mặc định bật). */
    fun leakGateEnabled() = audioPrefs.getBoolean("leakGate", AppDefaults.LEAK_GATE)

    fun setLeakGate(on: Boolean) {
        audioPrefs.edit().putBoolean("leakGate", on).apply()
        Log.i(TAG, "Lọc tiếng lọt: $on")
    }

    private fun peaks(x: FloatArray, size: Int) = DoubleArray((size + LIVE_STEP - 1) / LIVE_STEP) { p ->
        var peak = 0f
        for (i in p * LIVE_STEP until minOf((p + 1) * LIVE_STEP, size)) peak = max(peak, abs(x[i]))
        peak.toDouble()
    }

    private fun peaks(x: SampleFifo, size: Int) = DoubleArray((size + LIVE_STEP - 1) / LIVE_STEP) { p ->
        var peak = 0f
        for (i in p * LIVE_STEP until minOf((p + 1) * LIVE_STEP, size, x.size)) peak = max(peak, abs(x[i]))
        peak.toDouble()
    }

    fun play(useSeparated: Boolean) {
        check(state == State.IDLE && original.isNotEmpty()) { "Chưa có gì để nghe" }
        filePlayer.stop()
        val source = if (useSeparated) separated else original
        if (player.isPlaying) player.select(source) else player.start(source)
    }

    fun stopPlayback() = player.stop()

    /** Dừng micro và loa khi app bị đưa xuống nền. */
    fun onBackground() {
        player.stop()
        filePlayer.stop()
        emit(mapOf("type" to "playbackDone"))
        when (state) {
            State.RECORDING -> finishTake()
            State.DEMO -> demoCancelled = true
            State.COUNTDOWN, State.ENROLLING -> cancelEnroll()
            else -> Unit
        }
    }

    /** Thoát app: dừng mọi thứ và đóng kết nối chat. */
    fun close() {
        onBackground()
        watchStats(false)
        learningWorker.shutdownNow()
        previewSpeaker?.shutdown()
        previewSpeaker = null
        disconnectChat()
        worker.execute {
            recognizer?.release()
            recognizer = null
            store.close()
        }
        worker.shutdown()
    }

    private class Samples {
        private val parts = ArrayList<FloatArray>()

        @Synchronized
        fun add(part: FloatArray) {
            parts.add(part)
        }

        @Synchronized
        fun join(): FloatArray {
            val out = FloatArray(parts.sumOf { it.size })
            var at = 0
            for (p in parts) {
                p.copyInto(out, at)
                at += p.size
            }
            return out
        }
    }

    private companion object {
        const val TAG = "VoiceEngine"
        const val WAVE_POINTS = 160
        const val LIVE_STEP = 512 // 32 ms mỗi vạch sóng
        const val DEMO_BLOCK = 800
        const val RESUME_DELAY_MS = 250L
        const val KEEP_ALIVE_MINUTES = 4L
        val PAUSE = FloatArray(0)
        val YIELD = FloatArray(0)
        const val LAG_BLOCKS = 4
        const val KEY = "api_key"
        const val MODEL = "model"
        const val MODELS = "models"
        const val DEFAULT_MODEL = AppDefaults.GEMINI_MODEL
        const val SPEECH_RATE = "speech_rate"
        const val RECORD_SECONDS = "recordSeconds"
        const val SEPARATOR_THREADS = "separatorThreads"
        const val SEGMENT_PROBE = "segmentProbe"
        const val ENCODER_THREADS = "encoderThreads"
        val END = FloatArray(0)
    }
}
