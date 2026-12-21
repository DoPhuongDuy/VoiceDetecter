package com.example.project_1

import android.content.Context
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
    private enum class State { IDLE, ENROLLING, RECORDING, DEMO, CONVERSING, PROCESSING }

    // ONNX Runtime tạo luồng con từ luồng này, nên chúng cũng được ưu tiên như luồng âm thanh.
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            task.run()
        }, "separator")
    }
    private val store = ModelStore(context)
    private val encoder = SpeakerEncoder(store)
    private val embeddingFile = File(context.noBackupFilesDir, "my_voice.bin")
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

    val isEnrolled get() = embeddingFile.length() == SpeakerEncoder.DIM * 4L

    private fun setState(next: State) {
        state = next
        emit(mapOf("type" to "state", "value" to next.name.lowercase(), "enrolled" to isEnrolled))
    }

    private fun submit(action: () -> Unit) {
        worker.execute {
            try {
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

    fun startEnroll() {
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        val samples = Samples()
        enrollment = samples
        startRecorder(samples::add)
        setState(State.ENROLLING)
    }

    fun finishEnroll() {
        if (state != State.ENROLLING) return
        stopRecorder()
        setState(State.PROCESSING)
        val samples = enrollment
        enrollment = Samples()
        submit {
            val voiced = AudioMath.keepVoiced(samples.join())
            check(voiced.size >= MIN_VOICE_SECONDS * SAMPLE_RATE) {
                "Chưa nghe đủ giọng bạn. Hãy nói liên tục và gần micro hơn."
            }
            val embedding = encoder.embed(voiced)
            val bytes = ByteBuffer.allocate(embedding.size * 4)
            embedding.forEach { bytes.putFloat(it) }
            embeddingFile.writeBytes(bytes.array())
            setState(State.IDLE)
        }
    }

    fun forgetVoice() {
        check(state == State.IDLE) { "Đang bận" }
        embeddingFile.delete()
        setState(State.IDLE)
    }

    private fun loadEmbedding(): FloatArray {
        check(isEnrolled) { "Bạn chưa đăng ký giọng" }
        val bytes = ByteBuffer.wrap(embeddingFile.readBytes())
        return FloatArray(SpeakerEncoder.DIM) { bytes.getFloat() }
    }

    /** Thu đoạn thử; model tách ngay trong lúc thu, và phát ra tai nghe nếu [listen]. */
    fun startTake(model: String, listen: Boolean) {
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        val embedding = loadEmbedding()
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
        submit { separate(blocks, captured, monitor, embedding, model, reference = null) }
    }

    fun finishTake() {
        if (state != State.RECORDING) return
        stopRecorder()
        setState(State.PROCESSING)
        queue.put(END)
    }

    /**
     * Thử với âm thanh dựng sẵn, đưa vào đúng tốc độ thật như đang thu bằng micro.
     * Có bản gốc sạch nên chấm điểm được chính xác.
     */
    fun runDemo(model: String, listen: Boolean) {
        check(state == State.IDLE) { "Đang bận" }
        player.stop()
        demoCancelled = false
        setState(State.DEMO)
        submit {
            fun asset(name: String) = readWav(context.assets.open("demo/$name.wav"))
            val target = asset("target")
            val others = asset("others")
            val mixture = FloatArray(target.size) {
                (target[it] + (if (it < others.size) others[it] else 0f)) * 0.6f
            }
            val embedding = encoder.embed(AudioMath.keepVoiced(asset("enroll")))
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
            separate(blocks, captured, monitor, embedding, model, reference = target)
        }
    }

    private fun separate(
        blocks: LinkedBlockingQueue<FloatArray>,
        captured: AtomicLong,
        monitor: LivePlayer?,
        embedding: FloatArray,
        model: String,
        reference: FloatArray?,
    ) {
        val separator = StreamingSeparator(store, "separator_$model.onnx", embedding)
        val input = Samples()
        val output = Samples()
        var busyNanos = 0L
        var done = 0L
        var waiting = FloatArray(0) // đầu vào chưa có đầu ra tương ứng
        val delays = ArrayList<Int>()
        try {
            while (true) {
                val block = blocks.take()
                val started = System.nanoTime()
                val voice = if (block === END) separator.finish() else separator.push(block)
                busyNanos += System.nanoTime() - started
                output.add(voice)
                if (block === END) break
                input.add(block)
                waiting += block
                if (voice.isEmpty()) continue
                done += voice.size
                monitor?.play(voice, done)
                val reached = monitor?.heard?.takeIf { it > 0 } ?: done
                val delay = ((captured.get() - reached) * 1000 / SAMPLE_RATE).toInt()
                delays.add(delay)
                emit(
                    mapOf(
                        "type" to "live",
                        "original" to peaks(waiting, voice.size),
                        "separated" to peaks(voice, voice.size),
                        "delayMs" to delay,
                        "audible" to (monitor?.audible ?: false),
                    ),
                )
                waiting = waiting.copyOfRange(voice.size, waiting.size)
            }
        } finally {
            monitor?.stop()
        }
        if (state != State.PROCESSING) setState(State.PROCESSING)
        val mix = input.join()
        val voice = output.join()
        original = mix
        separated = voice

        fun similarity(x: FloatArray): Double? {
            val voiced = AudioMath.keepVoiced(x)
            return if (voiced.size < SAMPLE_RATE) null
            else AudioMath.cosine(encoder.embed(voiced), embedding)
        }
        val seconds = mix.size.toDouble() / SAMPLE_RATE
        val result = mapOf(
            "type" to "result",
            "model" to model,
            "seconds" to seconds,
            "rtf" to busyNanos / 1e9 / max(seconds, 0.001),
            "latencyMs" to StreamingSeparator.LATENCY_MS,
            "liveDelayMs" to delays.sorted().getOrNull(delays.size * 95 / 100),
            "similarityBefore" to similarity(mix),
            "similarityAfter" to similarity(voice),
            "sdrBefore" to reference?.let { AudioMath.siSdr(mix, it) },
            "sdrAfter" to reference?.let { AudioMath.siSdr(voice, it) },
            "originalWave" to AudioMath.envelope(mix, WAVE_POINTS),
            "separatedWave" to AudioMath.envelope(voice, WAVE_POINTS),
        )
        Log.i(TAG, result.filterKeys { !it.endsWith("Wave") }.toString())
        emit(result)
        setState(State.IDLE)
    }

    /** Thông tin Gemini đã lưu. Không bao giờ trả API key về giao diện, chỉ 4 ký tự cuối. */
    fun geminiStatus(): Map<String, Any?> {
        val key = settings.getString(KEY, null)
        return mapOf(
            "keyHint" to key?.takeLast(4),
            "model" to settings.getString(MODEL, DEFAULT_MODEL),
            "speechRate" to settings.getFloat(SPEECH_RATE, 1f).toDouble(),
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
                        store.session("separator_int8.onnx")
                        store.session("silero_vad.onnx", threads = 1)
                    }.get()
                    recognizer()
                    val voice = speaker ?: Speaker(context, ::warn).also { speaker = it }
                    voice.rate = settings.getFloat(SPEECH_RATE, 1f)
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
    fun startConversation(model: String, silenceMs: Int, selfTest: Boolean = false, sendAudio: Boolean = false) {
        check(state == State.IDLE) { "Đang bận" }
        val apiKey = settings.getString(KEY, null) ?: error("Hãy nhập Gemini API key trước")
        val test = if (selfTest) SelfTest(context) else null
        val saved = if (test == null) loadEmbedding() else null
        player.stop()
        val voice = speaker
        check(link == Link.READY && voice != null) { "Chưa kết nối xong, chờ một chút rồi bấm lại" }
        val client = GeminiClient(apiKey, linkModels)
        val blocks = LinkedBlockingQueue<FloatArray>()
        val helper = Assistant(voice, client, emit, { emitPhase() }) { resumeMic(blocks) }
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
        ConversationService.start(context)
        setState(State.CONVERSING)
        emitPhase()
        submit {
            var asr: StreamingAsr? = null
            try {
                val embedding = saved ?: run {
                    warn("Tự kiểm tra: máy đang tạo giọng đọc thử…")
                    test!!.prepare(::warn)
                    encoder.embed(AudioMath.keepVoiced(test.enrollment))
                }
                val rec = recognizer()
                asr = StreamingAsr(rec, onPartial = { emit(mapOf("type" to "partial", "text" to it)) }) { text, audio ->
                    Log.i(TAG, "ASR chốt câu (${audio.size * 1000 / SAMPLE_RATE} ms âm thanh): $text")
                    helper.submit(text, audio)
                }
                if (state != State.CONVERSING) return@submit
                if (test != null) {
                    warn("Tự kiểm tra: máy tự đọc 6 câu, có tiếng người khác chen vào.")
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
        if (serviceOn) Notices.updateStatus(
            context,
            when {
                micYielded -> "Đã nhường micro cho ứng dụng khác, sẽ tự tiếp tục"
                helper.paused -> "Tạm dừng. Gọi \"Duy\" để tiếp tục"
                next == "speaking" -> "Đang đọc câu trả lời"
                next == "hearing" -> "Bạn đang nói…"
                next == "thinking" -> "Đang nghĩ…"
                else -> "Đang nghe"
            },
        )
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
    ) {
        // Tạo mới mỗi lần bật lại micro: giữ trạng thái cũ qua khoảng tắt micro làm méo âm thanh lúc nối.
        var separator = StreamingSeparator(store, "separator_$model.onnx", embedding)
        var vad = SileroVad(store)
        val segmenter = Segmenter(silenceMs)
        var frames = FloatArray(0)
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
                frames = FloatArray(0)
                separator = StreamingSeparator(store, "separator_$model.onnx", embedding)
                vad = SileroVad(store)
                updateHearing()
                emit(mapOf("type" to "vad", "value" to 0.0))
                continue
            }
            if (blocks.size > LAG_BLOCKS && System.nanoTime() - lagLogged > 5_000_000_000L) {
                lagLogged = System.nanoTime()
                Log.w(TAG, "Xử lý chậm hơn thời gian thực: còn ${blocks.size} khối chờ")
            }
            if (!listening) continue // khối thu trước lúc tắt micro
            val voice = separator.push(block)
            if (voice.isEmpty()) continue
            val probs = vad.push(voice)
            frames += voice
            var peak = 0f
            for (p in probs) {
                val frame = frames.copyOfRange(0, SileroVad.FRAME)
                frames = frames.copyOfRange(SileroVad.FRAME, frames.size)
                peak = max(peak, p)
                if (!listening) break
                segmenter.accept(frame, p) { segment ->
                    asr.push(segment)
                    if (segment is Segment.End && segment.keep) pauseMic()
                }
            }
            updateHearing()
            emit(mapOf("type" to "vad", "value" to peak.toDouble()))
        }
        hearing = false
    }

    private fun peaks(x: FloatArray, size: Int) = DoubleArray((size + LIVE_STEP - 1) / LIVE_STEP) { p ->
        var peak = 0f
        for (i in p * LIVE_STEP until minOf((p + 1) * LIVE_STEP, size)) peak = max(peak, abs(x[i]))
        peak.toDouble()
    }

    fun play(useSeparated: Boolean) {
        check(state == State.IDLE && original.isNotEmpty()) { "Chưa có gì để nghe" }
        val source = if (useSeparated) separated else original
        if (player.isPlaying) player.select(source) else player.start(source)
    }

    fun stopPlayback() = player.stop()

    /** Dừng micro và loa khi app bị đưa xuống nền. */
    fun onBackground() {
        player.stop()
        emit(mapOf("type" to "playbackDone"))
        when (state) {
            State.RECORDING -> finishTake()
            State.DEMO -> demoCancelled = true
            State.ENROLLING -> {
                stopRecorder()
                setState(State.IDLE)
            }
            else -> Unit
        }
    }

    /** Thoát app: dừng mọi thứ và đóng kết nối chat. */
    fun close() {
        onBackground()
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
        const val MIN_VOICE_SECONDS = 3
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
        const val DEFAULT_MODEL = "gemini-flash-latest"
        const val SPEECH_RATE = "speech_rate"
        val END = FloatArray(0)
    }
}
