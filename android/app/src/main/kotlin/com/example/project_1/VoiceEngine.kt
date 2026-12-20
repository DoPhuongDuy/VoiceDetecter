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
    private enum class State { IDLE, ENROLLING, RECORDING, DEMO, PROCESSING }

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

    fun close() {
        onBackground()
        worker.execute(store::close)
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
        val END = FloatArray(0)
    }
}
