package com.example.project_1.models

import com.example.project_1.separation.Fbank
import com.example.project_1.separation.Fft
import com.example.project_1.separation.SAMPLE_RATE
import com.example.project_1.separation.SampleFifo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

private fun directFloats(n: Int): FloatBuffer =
    ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

/** Nạp các model ONNX trong assets khi cần. Chỉ gọi từ một luồng xử lý. */
class ModelStore(private val context: Context) {
    val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val sessions = SessionCache<OrtSession>(
        Runtime.getRuntime().availableProcessors(),
        create = { name, threads ->
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                env.createSession(extract(name).path, options)
            }
        },
        close = { it.close() },
    )

    /** Session của model [name]; [threads] chỉ dùng khi model cần số luồng cố định (VAD). */
    fun session(name: String, threads: Int? = null): OrtSession = sessions.get(name, threads)

    /** Gọi ở đầu mỗi việc trên luồng xử lý: số luồng mới có hiệu lực từ đây, không đóng model đang chạy. */
    fun useThreads(plan: ThreadPlan) = sessions.useThreads(plan)

    fun close() = sessions.closeAll()

    /** ONNX Runtime đọc từ đường dẫn file, nên chép model ra bộ nhớ trong ở lần đầu. */
    private fun extract(name: String): File {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val dir = File(context.noBackupFilesDir, "models")
        val target = File(dir, "$version-$name")
        if (!target.exists()) {
            dir.mkdirs()
            dir.listFiles()?.filter { it.name.endsWith("-$name") }?.forEach { it.delete() }
            val partial = File(dir, "$name.part")
            context.assets.open("models/$name").use { src ->
                partial.outputStream().use { src.copyTo(it) }
            }
            check(partial.renameTo(target)) { "Không ghi được model $name" }
        }
        return target
    }

}

/** WeSpeaker ECAPA-TDNN: biến vài giây giọng nói thành vector 192 chiều. */
class SpeakerEncoder(private val store: ModelStore) {
    fun embed(voiced: FloatArray): FloatArray {
        val fbank = Fbank.compute(voiced)
        require(fbank.size >= 50) { "Đoạn tiếng nói quá ngắn" }
        val input = directFloats(fbank.size * Fbank.MELS)
        fbank.forEach { input.put(it) }
        input.rewind()
        val shape = longArrayOf(1, fbank.size.toLong(), Fbank.MELS.toLong())
        OnnxTensor.createTensor(store.env, input, shape).use { tensor ->
            store.session(ThreadPlan.ENCODER).run(mapOf("fbank" to tensor)).use { result ->
                return FloatArray(DIM).also { (result[0] as OnnxTensor).floatBuffer.get(it) }
            }
        }
    }

    companion object {
        const val DIM = 192
    }
}

/**
 * Causal BSRNN chạy theo dòng: đẩy mẫu âm thanh vào, nhận mẫu đã tách ra.
 * Trạng thái LSTM và phần chồng lấn của STFT được giữ giữa các lần gọi.
 */
class StreamingSeparator(
    private val store: ModelStore,
    modelName: String,
    private val embedding: FloatArray,
) {
    private val session = store.session(modelName)
    private val fft = Fft(WIN)
    private val window = FloatArray(WIN) { (0.5 - 0.5 * cos(2 * PI * it / WIN)).toFloat() }
    private val re = FloatArray(WIN)
    private val im = FloatArray(WIN)

    // Khung đầu tiên có tâm tại mẫu 0, giống STFT center=True của PyTorch.
    private val pending = SampleFifo(WIN * 2 + CHUNK * HOP).apply { append(FloatArray(WIN / 2)) }

    // Dùng lại giữa các lần chạy model thay vì cấp phát mỗi 128 ms (bộ đệm direct tốn kém nhất).
    private val spec = directFloats(CHUNK * 2 * BINS)
    private val mask = FloatArray(CHUNK * 2 * BINS)
    private val overlap = FloatArray(WIN)
    private val overlapNorm = FloatArray(WIN)
    private var toSkip = WIN / 2
    private var received = 0L
    private var emitted = 0L

    private val h = directFloats(STATE)
    private val c = directFloats(STATE)

    /** Xử lý thêm [samples]; kết quả trễ hơn đầu vào vì phải chờ đủ một đoạn. */
    fun push(samples: FloatArray): FloatArray {
        received += samples.size
        return advance(samples, flush = false)
    }

    /** Kết thúc: trả nốt phần còn lại để tổng đầu ra dài bằng đầu vào. */
    fun finish(): FloatArray = advance(FloatArray(WIN + HOP), flush = true)

    private fun advance(samples: FloatArray, flush: Boolean): FloatArray {
        pending.append(samples)
        val out = ArrayList<FloatArray>()
        while (true) {
            val available = if (pending.size < WIN) 0 else 1 + (pending.size - WIN) / HOP
            val frames = if (flush) min(available, CHUNK) else if (available >= CHUNK) CHUNK else 0
            if (frames == 0) break
            out += process(frames)
            pending.drop(frames * HOP)
        }
        var total = out.sumOf { it.size }
        if (flush) total = min(total.toLong(), received - emitted).toInt()
        if (out.size == 1 && out[0].size == total) {
            emitted += total
            return out[0]
        }
        val joined = FloatArray(total)
        var at = 0
        for (part in out) {
            val n = min(part.size, total - at)
            part.copyInto(joined, at, 0, n)
            at += n
        }
        emitted += total
        return joined
    }

    private fun process(frames: Int): FloatArray {
        val size = frames * 2 * BINS
        spec.clear()
        for (t in 0 until frames) {
            for (i in 0 until WIN) re[i] = pending[t * HOP + i] * window[i]
            im.fill(0f)
            fft.run(re, im)
            spec.put(re, 0, BINS)
            spec.put(im, 0, BINS)
        }
        spec.flip() // vị trí 0, giới hạn đúng [size] phần tử cho tensor

        val stateShape = longArrayOf(LAYERS, BANDS, HIDDEN)
        val inputs = linkedMapOf(
            "spec" to OnnxTensor.createTensor(
                store.env, spec, longArrayOf(frames.toLong(), 2, BINS.toLong()),
            ),
            "embedding" to OnnxTensor.createTensor(
                store.env, FloatBuffer.wrap(embedding), longArrayOf(1, embedding.size.toLong()),
            ),
            "h" to OnnxTensor.createTensor(store.env, h, stateShape),
            "c" to OnnxTensor.createTensor(store.env, c, stateShape),
        )
        try {
            session.run(inputs).use { result ->
                fun output(name: String) = (result[name].get() as OnnxTensor).floatBuffer
                output("mask").get(mask, 0, size)
                h.put(output("h_out")).rewind()
                c.put(output("c_out")).rewind()
            }
        } finally {
            inputs.values.forEach { it.close() }
        }

        val out = FloatArray(frames * HOP)
        for (t in 0 until frames) {
            val r = t * 2 * BINS
            val m = r + BINS
            for (b in 0 until BINS) {
                re[b] = spec[r + b] * mask[r + b] - spec[m + b] * mask[m + b]
                im[b] = spec[r + b] * mask[m + b] + spec[m + b] * mask[r + b]
            }
            im[0] = 0f
            im[BINS - 1] = 0f
            for (b in 1 until BINS - 1) {
                re[WIN - b] = re[b]
                im[WIN - b] = -im[b]
            }
            fft.run(re, im, inverse = true)
            for (i in 0 until WIN) {
                overlap[i] += re[i] * window[i]
                overlapNorm[i] += window[i] * window[i]
            }
            for (i in 0 until HOP) {
                out[t * HOP + i] = if (overlapNorm[i] > 1e-8f) overlap[i] / overlapNorm[i] else 0f
            }
            overlap.copyInto(overlap, 0, HOP, WIN)
            overlapNorm.copyInto(overlapNorm, 0, HOP, WIN)
            overlap.fill(0f, WIN - HOP, WIN)
            overlapNorm.fill(0f, WIN - HOP, WIN)
        }
        val skip = min(toSkip, out.size)
        toSkip -= skip
        return if (skip == 0) out else out.copyOfRange(skip, out.size)
    }

    companion object {
        private const val WIN = 512
        private const val HOP = 128
        private const val BINS = WIN / 2 + 1
        private const val LAYERS = 6L
        private const val BANDS = 32L
        private const val HIDDEN = 256L
        private const val STATE = (LAYERS * BANDS * HIDDEN).toInt()

        /** Số khung mỗi lần chạy model: 16 khung = 128 ms. */
        private const val CHUNK = 16

        /** Độ trễ do thuật toán, chưa tính thời gian máy xử lý. */
        const val LATENCY_MS = (WIN + (CHUNK - 1) * HOP) * 1000 / SAMPLE_RATE
    }
}
