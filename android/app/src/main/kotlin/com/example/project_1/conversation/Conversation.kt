package com.example.project_1.conversation

import com.example.project_1.MainActivity
import com.example.project_1.R
import com.example.project_1.VoiceEngine
import com.example.project_1.audio.readWav
import com.example.project_1.models.ModelStore
import com.example.project_1.separation.SAMPLE_RATE

import ai.onnxruntime.OnnxTensor
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max

/** Silero VAD v5: xác suất có tiếng nói cho từng khung 32 ms. */
class SileroVad(store: ModelStore) {
    private val env = store.env
    private val session = store.session("silero_vad.onnx", threads = 1)
    private val state = FloatArray(2 * 128)
    private val context = FloatArray(CONTEXT)
    private var pending = FloatArray(0)

    /** Trả về một xác suất cho mỗi khung [FRAME] mẫu đã đủ. */
    fun push(samples: FloatArray): FloatArray {
        pending += samples
        val frames = pending.size / FRAME
        val out = FloatArray(frames)
        for (f in 0 until frames) {
            val input = context + pending.copyOfRange(f * FRAME, (f + 1) * FRAME)
            val tensors = listOf(
                OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, input.size.toLong())),
                OnnxTensor.createTensor(env, FloatBuffer.wrap(state), longArrayOf(2, 1, 128)),
                OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(SAMPLE_RATE.toLong())), longArrayOf()),
            )
            try {
                session.run(mapOf("input" to tensors[0], "state" to tensors[1], "sr" to tensors[2])).use { r ->
                    out[f] = (r[0] as OnnxTensor).floatBuffer.get(0)
                    (r[1] as OnnxTensor).floatBuffer.get(state)
                }
            } finally {
                tensors.forEach { it.close() }
            }
            input.copyInto(context, 0, input.size - CONTEXT)
        }
        pending = pending.copyOfRange(frames * FRAME, pending.size)
        return out
    }

    companion object {
        const val FRAME = 512
        private const val CONTEXT = 64
    }
}

/** Việc Segmenter báo cho ASR, theo đúng thứ tự âm thanh. */
sealed interface Segment {
    /** Bắt đầu một câu mới. */
    object Start : Segment

    /** Một khung giọng đã tách thuộc câu đang nói. */
    class Audio(val samples: FloatArray) : Segment

    /**
     * VAD chốt câu tại đây. [keep] = false khi chỉ là tiếng động quá ngắn;
     * [silentFrames] = số khung im lặng ở cuối (đã gửi cho ASR) trước khi chốt.
     */
    class End(val keep: Boolean, val silentFrames: Int = 0) : Segment
}

/**
 * Chia luồng giọng đã tách thành từng câu theo Silero VAD: bắt đầu khi VAD chắc là có tiếng
 * (gửi kèm 320 ms đệm trước đó để không mất chữ đầu), chốt câu khi im lặng đủ [silenceMs].
 * Mọi khung trong câu được gửi ngay cho ASR, nên ASR chép lời song song với lúc bạn nói.
 */
class Segmenter(private val silenceMs: Int) {
    private val preRoll = ArrayDeque<FloatArray>()
    private var frames = 0
    private var loudFrames = 0
    private var quietFrames = 0
    private var voicedFrames = 0

    var inSpeech = false
        private set

    /** Bỏ trạng thái; nếu đang dở câu thì chốt câu đó lại. */
    fun reset(discard: Boolean = false, out: (Segment) -> Unit) {
        if (inSpeech) out(Segment.End(!discard && voicedFrames * FRAME_MS >= MIN_SPEECH_MS, quietFrames))
        preRoll.clear()
        inSpeech = false
        frames = 0
        loudFrames = 0
        quietFrames = 0
        voicedFrames = 0
    }

    fun accept(frame: FloatArray, prob: Float, out: (Segment) -> Unit) {
        if (!inSpeech) {
            preRoll.addLast(frame)
            if (preRoll.size > PRE_ROLL_FRAMES) preRoll.removeFirst()
            loudFrames = if (prob >= START) loudFrames + 1 else 0
            if (loudFrames >= START_FRAMES) {
                inSpeech = true
                out(Segment.Start)
                preRoll.forEach { out(Segment.Audio(it)) }
                frames = preRoll.size
                preRoll.clear()
                quietFrames = 0
                voicedFrames = loudFrames
            }
            return
        }
        out(Segment.Audio(frame))
        frames++
        if (prob >= END) {
            quietFrames = 0
            voicedFrames++
        } else {
            quietFrames++
        }
        if (quietFrames * FRAME_MS >= silenceMs || frames >= MAX_FRAMES) reset(out = out)
    }

    private companion object {
        const val START = 0.5f
        const val END = 0.35f
        const val FRAME_MS = SileroVad.FRAME * 1000 / SAMPLE_RATE
        const val START_FRAMES = 2
        const val PRE_ROLL_FRAMES = 10 // 320 ms trước khi phát hiện tiếng
        const val MIN_SPEECH_MS = 250
        const val MAX_FRAMES = 20 * 1000 / FRAME_MS
    }
}

/**
 * Sherpa-ONNX streaming ASR (Zipformer tiếng Việt) chạy trên luồng riêng.
 * Nhận [Segment] theo thứ tự; khi gặp [Segment.End] thì đệm im lặng để giải mã nốt
 * phần cuối, rồi trả nguyên câu qua [onFinal]. Lời tạm thời được báo qua [onPartial].
 */
class StreamingAsr(
    private val recognizer: com.k2fsa.sherpa.onnx.OnlineRecognizer,
    private val onPartial: (String) -> Unit,
    /** Gọi mỗi khi chốt một câu thật (kể cả ASR không ra chữ), kèm âm thanh của câu đó. */
    private val onFinal: (String, FloatArray) -> Unit,
) {
    private val queue = java.util.concurrent.LinkedBlockingQueue<Segment>()
    @Volatile private var running = true
    private val worker = Thread({ loop() }, "asr").apply { start() }

    fun push(segment: Segment) = queue.put(segment)

    private fun loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        var stream: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var shown = ""
        val audio = ArrayList<FloatArray>()
        try {
            while (running) {
                when (val s = queue.take()) {
                    Segment.Start -> {
                        stream?.release()
                        stream = recognizer.createStream("")
                        shown = ""
                        audio.clear()
                    }
                    is Segment.Audio -> {
                        val st = stream ?: continue
                        audio += s.samples
                        st.acceptWaveform(s.samples, SAMPLE_RATE)
                        while (recognizer.isReady(st)) recognizer.decode(st)
                        val text = recognizer.getResult(st).text.trim()
                        if (text != shown) {
                            shown = text
                            onPartial(text)
                        }
                    }
                    is Segment.End -> {
                        val st = stream ?: run {
                            if (s.keep) onFinal("", FloatArray(0))
                            continue
                        }
                        // Đệm im lặng để encoder xử lý hết khung cuối, rồi báo hết dữ liệu.
                        st.acceptWaveform(FloatArray(TAIL_PADDING), SAMPLE_RATE)
                        st.inputFinished()
                        while (recognizer.isReady(st)) recognizer.decode(st)
                        val text = recognizer.getResult(st).text.trim()
                        st.release()
                        stream = null
                        onPartial("")
                        // Bỏ bớt im lặng cuối câu (chỉ giữ khoảng 200 ms) trước khi gửi âm thanh đi.
                        val drop = (s.silentFrames - TAIL_FRAMES).coerceIn(0, audio.size)
                        if (s.keep) onFinal(text, join(audio.subList(0, audio.size - drop)))
                        audio.clear()
                    }
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            stream?.release()
        }
    }

    fun close() {
        running = false
        worker.interrupt()
        worker.join(2000)
    }

    companion object {
        private const val TAIL_PADDING = SAMPLE_RATE * 8 / 10 // 0,8 s, hơn một chunk 640 ms
        private const val TAIL_FRAMES = 6

        private fun join(parts: List<FloatArray>): FloatArray {
            val out = FloatArray(parts.sumOf { it.size })
            var at = 0
            for (p in parts) {
                p.copyInto(out, at)
                at += p.size
            }
            return out
        }

        /** Nạp model từ assets; mất vài giây nên gọi trên luồng nền. */
        fun load(assets: android.content.res.AssetManager): com.k2fsa.sherpa.onnx.OnlineRecognizer {
            val dir = "models/asr"
            val config = com.k2fsa.sherpa.onnx.OnlineRecognizerConfig(
                featConfig = com.k2fsa.sherpa.onnx.FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = com.k2fsa.sherpa.onnx.OnlineModelConfig(
                    transducer = com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig(
                        encoder = "$dir/encoder.int8.onnx",
                        decoder = "$dir/decoder.int8.onnx",
                        joiner = "$dir/joiner.int8.onnx",
                    ),
                    tokens = "$dir/tokens.txt",
                    numThreads = 2,
                    modelType = "zipformer2",
                ),
                enableEndpoint = false, // Silero VAD quyết định chỗ chốt câu
                decodingMethod = "greedy_search",
            )
            return com.k2fsa.sherpa.onnx.OnlineRecognizer(assets, config)
        }
    }
}

/** Lời đáp của chatbot: văn bản để đọc, và chatbot có gọi tool tạm dừng hay không. */
class Reply(val text: String, val pause: Boolean, val language: String = "vi", val usedTools: Boolean = false)

private val languageTag = Regex("^\\s*\\[([A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,4})?)\\]\\s*")

/** Tách mã ngôn ngữ ở đầu câu trả lời, ví dụ "[en] Hello" -> ("en", "Hello"). */
fun splitLanguage(reply: String): Pair<String, String> {
    val match = languageTag.find(reply) ?: return "vi" to reply
    return match.groupValues[1] to reply.substring(match.range.last + 1).trim()
}

class GeminiException(message: String, val code: Int) : IOException(message) {
    /** Lỗi tạm thời phía Google: thử lại hoặc đổi model là được. */
    val transient get() = code == 429 || code >= 500
}

/** Gọi Gemini API qua HTTPS. Không ghi API key ra log. */
class GeminiClient(private val apiKey: String, models: List<String>) {
    // Thứ tự model: model nhanh nhất lúc kết nối đứng đầu, các model dự phòng theo sau.
    private val chatModels = ArrayList(models)
    private val calls = Executors.newCachedThreadPool()

    private val history = ArrayList<JSONObject>()

    /**
     * Gửi một lượt của người dùng; chatbot có thể gọi tool `pause_conversation` và các lệnh Kho học tập.
     * [audio] khác null: chỉ gửi giọng đã tách để Gemini tự nghe (bản ASR có thể sai, gửi kèm sẽ làm Gemini nghe nhầm); [userText] chỉ dùng cho lịch sử.
     * [learning]: các lệnh Kho học tập (app tự thực thi rồi gửi kết quả lại cho Gemini).
     * [practice]: hướng dẫn dùng các từ đang học được chọn cho lượt này (chỉ gửi vài từ, không gửi cả kho).
     */
    fun chat(
        userText: String,
        audio: FloatArray? = null,
        learning: com.example.project_1.learning.LearningTools? = null,
        practice: String? = null,
    ): Reply {
        val parts = JSONArray()
        if (audio != null) {
            parts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject().put("mime_type", "audio/wav").put("data", Base64.encodeToString(wav(audio), Base64.NO_WRAP)),
                ),
            )
        } else {
            parts.put(JSONObject().put("text", userText))
        }
        val turn = JSONObject().put("role", "user").put("parts", parts)
        val contents = JSONArray()
        history.forEach { contents.put(it) }
        contents.put(turn)
        val declarations = JSONArray().put(JSONObject().put("name", PAUSE_TOOL).put("description", PAUSE_DESCRIPTION))
        learning?.declarations()?.forEach { declarations.put(it) }
        val system = listOfNotNull(
            SYSTEM_PROMPT,
            learning?.let { com.example.project_1.learning.LearningTools.SYSTEM_GUIDE },
            practice,
        ).joinToString("\n")
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations)))
        var response = generate(body, chatModels)
        var pause = false
        var usedTools = false
        // Vòng tool: Gemini gọi lệnh -> app thực thi -> gửi kết quả lại -> Gemini nói kết quả cho người dùng.
        for (round in 0 until MAX_TOOL_ROUNDS) {
            val calls = parts(response).mapNotNull { it.optJSONObject("functionCall") }
            if (calls.isEmpty()) break
            if (calls.any { it.optString("name") == PAUSE_TOOL }) pause = true
            val learningCalls = calls.filter { it.optString("name") != PAUSE_TOOL }
            if (learningCalls.isEmpty() || learning == null) break
            usedTools = true
            // Gửi lại nguyên phần trả lời của model (gồm thought signature mà Gemini 3 yêu cầu).
            response.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.let { contents.put(it) }
            val results = JSONArray()
            for (call in learningCalls) {
                val name = call.optString("name")
                val result = learning.execute(name, call.optJSONObject("args") ?: JSONObject())
                Log.i(TAG, "Tool $name ${call.optJSONObject("args")} -> $result")
                val functionResponse = JSONObject().put("name", name).put("response", result)
                if (call.has("id")) functionResponse.put("id", call.getString("id"))
                results.put(JSONObject().put("functionResponse", functionResponse))
            }
            contents.put(JSONObject().put("role", "user").put("parts", results))
            response = generate(body, chatModels)
        }
        val (language, said) = splitLanguage(text(response).trim())

        // Lịch sử chỉ giữ văn bản: không gửi lại âm thanh cũ hay lời gọi tool ở các lượt sau.
        val asText = userText.ifBlank { "(tin nhắn giọng nói)" }
        history += JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", asText)))
        val modelText = said.ifEmpty { if (pause) "(đã tạm dừng)" else "…" }
        history += JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", "[$language] $modelText")))
        while (history.size > MAX_HISTORY) history.removeAt(0)
        return Reply(said, pause, language, usedTools)
    }

    /**
     * Xác minh mô tả của người dùng ("từ có nghĩa đằng ấy") có đúng là [word] trong [sentence] không.
     * Với từ: hỏi phần được mô tả trong bản dịch [translation] ứng với từ nào trong câu gốc, rồi so với [word]
     * (người dùng thường dựa vào cách dịch trong hội thoại, không phải nghĩa từ điển).
     * [word] null: xác minh cả câu. Trả về (khớp?, nghĩa theo ngữ cảnh).
     */
    fun verify(word: String?, sentence: String, description: String, translation: String = ""): Pair<Boolean, String> {
        val prompt = if (word != null) {
            "Câu gốc: \"$sentence\".\n" +
                (if (translation.isNotBlank()) "Bản dịch tiếng Việt đã dùng trong hội thoại: \"$translation\".\n" else "Tự dịch câu này sang tiếng Việt tự nhiên.\n") +
                "Người dùng nhắc tới một từ bằng mô tả: \"$description\".\n" +
                "Dựa theo bản dịch (kể cả dịch thoáng), phần được mô tả ứng với TỪ nào trong câu gốc? Ghi nguyên văn từ đó. " +
                "Nếu không có từ nào tương ứng thì để chuỗi rỗng.\n" +
                "Chỉ trả về JSON: {\"word\": \"...\", \"meaning\": \"nghĩa tiếng Việt của từ đó trong ngữ cảnh\"}"
        } else {
            "Câu: \"$sentence\". Người dùng nhắc tới một câu bằng mô tả: \"$description\".\n" +
                "Mô tả đó có chỉ câu này không (xét theo nghĩa, chấp nhận dịch thoáng)? Chỉ sai khi rõ ràng là câu khác.\n" +
                "Chỉ trả về JSON: {\"matches\": true hoặc false, \"meaning\": \"nghĩa tiếng Việt của câu\"}"
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0))
        val raw = text(generate(body, chatModels)).trim()
        val json = runCatching { JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1)) }.getOrElse { JSONObject() }
        val meaning = json.optString("meaning").trim()
        if (word == null) return json.optBoolean("matches", false) to meaning
        val found = com.example.project_1.learning.LearningBook.wordKey(json.optString("word"))
        val wanted = com.example.project_1.learning.LearningBook.wordKey(word)
        val ok = found.isNotEmpty() && (found == wanted || found.split(' ').contains(wanted) || wanted.split(' ').contains(found))
        Log.i(TAG, "Xác minh \"$description\" -> \"$found\" (muốn \"$wanted\"): $ok")
        return ok to meaning
    }

    /**
     * Nghĩa tiếng Việt của [word] trong ngữ cảnh [sentence] và nghĩa của cả câu (để lưu từ/câu khi chạm).
     * [word] null: chỉ dịch câu. Trả về (nghĩa từ, nghĩa câu).
     */
    fun explain(word: String?, sentence: String): Pair<String, String> {
        val prompt = buildString {
            append("Bạn là từ điển Anh-Việt. Câu: \"").append(sentence).append("\".\n")
            if (word != null) append("Cho biết nghĩa tiếng Việt NGẮN GỌN của từ \"").append(word).append("\" đúng theo ngữ cảnh câu này.\n")
            append("Và dịch cả câu sang tiếng Việt tự nhiên.\n")
            append("Chỉ trả về JSON: {\"word_meaning\": \"...\", \"sentence_meaning\": \"...\"}")
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0))
        val raw = text(generate(body, chatModels)).trim()
        val json = runCatching { JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1)) }.getOrElse { JSONObject() }
        return json.optString("word_meaning").trim() to json.optString("sentence_meaning").trim()
    }

    private fun parts(response: JSONObject): List<JSONObject> {
        val parts = response.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts") ?: return emptyList()
        return (0 until parts.length()).map { parts.getJSONObject(it) }
    }

    private fun text(response: JSONObject) = parts(response)
        .filter { !it.optBoolean("thought") && it.has("text") }
        .joinToString("") { it.getString("text") }

    /**
     * Gọi model đầu danh sách. Nếu sau [HEDGE_MS] vẫn chưa xong thì gửi song song cho model kế tiếp
     * và lấy kết quả về trước; model lỗi bị đẩy xuống cuối, model thắng lên đầu cho lượt sau.
     */
    private fun generate(body: JSONObject, models: MutableList<String>): JSONObject {
        val payload = body.toString()
        val results = java.util.concurrent.LinkedBlockingQueue<Pair<String, Result<JSONObject>>>()
        val tried = ArrayList<String>()
        fun launch(model: String) {
            tried += model
            calls.execute { results.put(model to runCatching { request("models/$model:generateContent", payload) }) }
        }
        launch(models.first())
        var waiting = 1
        var last: Throwable? = null
        while (waiting > 0) {
            val next = models.firstOrNull { it !in tried }
            val got = if (next != null) results.poll(HEDGE_MS, TimeUnit.MILLISECONDS) else results.take()
            if (got == null) {
                Log.w(TAG, "${tried.last()} chưa trả lời sau $HEDGE_MS ms, gửi song song cho $next")
                launch(next!!)
                waiting++
                continue
            }
            waiting--
            val (model, result) = got
            result.onSuccess {
                models.remove(model)
                models.add(0, model)
                return it
            }
            val e = result.exceptionOrNull()!!
            if (e is GeminiException && !e.transient) throw e
            Log.w(TAG, "$model lỗi tạm thời (${e.javaClass.simpleName}), chuyển model khác")
            last = e
            models.remove(model)
            models.add(model)
            if (waiting == 0 && next != null) {
                launch(next)
                waiting++
            }
        }
        throw last as? IOException ?: GeminiException("Gemini không phản hồi", 0)
    }

    fun close() = calls.shutdownNow()

    companion object {
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta/"
        private const val MAX_HISTORY = 20
        private const val MAX_TOOL_ROUNDS = 3
        private const val TAG = "Gemini"
        private const val HEDGE_MS = 6000L
        private val FALLBACKS = listOf("gemini-flash-lite-latest", "gemini-2.5-flash", "gemini-2.5-flash-lite")
        private const val PAUSE_TOOL = "pause_conversation"
        private const val PAUSE_DESCRIPTION =
            "Tạm dừng cuộc trò chuyện. Gọi khi người dùng muốn bạn tạm nghỉ, ngừng nghe, " +
                "im lặng hoặc không trả lời nữa (ví dụ: 'tạm dừng', 'dừng lại', 'thôi nghỉ đi', " +
                "'đừng nghe nữa'). Không gọi khi người dùng chỉ hỏi về việc dừng."
        private const val SYSTEM_PROMPT =
            "Bạn là trợ lý trò chuyện bằng giọng nói. Câu trả lời sẽ được đọc to, nên hãy trả lời ngắn gọn " +
                "(thường 1 đến 3 câu), tự nhiên như nói chuyện, không dùng markdown, danh sách, ký hiệu hay emoji.\n" +
                "NGÔN NGỮ: luôn trả lời bằng đúng ngôn ngữ mà người dùng dùng trong lượt nói gần nhất " +
                "(nói tiếng Anh thì trả lời tiếng Anh, tiếng Nhật thì trả lời tiếng Nhật...), kể cả khi các lượt trước " +
                "dùng ngôn ngữ khác. Nếu một câu trộn nhiều thứ tiếng, dùng ngôn ngữ chính của câu đó. Không chắc thì dùng tiếng Việt.\n" +
                "BẮT BUỘC: mở đầu câu trả lời bằng mã ngôn ngữ BCP-47 trong ngoặc vuông, ví dụ [vi], [en], [ja], [fr], " +
                "rồi mới tới nội dung. Mã này dùng để chọn giọng đọc và sẽ không được đọc lên.\n" +
                "Người dùng gửi văn bản do máy tự chép từ giọng nói (viết thường, không dấu câu, có thể sai vài chữ; hãy đoán ý hợp lý), " +
                "hoặc gửi thẳng đoạn ghi âm giọng nói (hãy nghe kỹ và trả lời nội dung trong đó).\n" +
                "Khi người dùng muốn tạm dừng, hãy gọi tool pause_conversation và nói một câu xác nhận ngắn. " +
                "Khi đang tạm dừng, người dùng gọi tên 'Duy' để tiếp tục."

        /** Các model trong tài khoản dùng được với generateContent. */
        fun listModels(apiKey: String): List<String> {
            val response = request("models?pageSize=1000", null, apiKey)
            val models = response.optJSONArray("models") ?: return emptyList()
            return (0 until models.length()).map { models.getJSONObject(it) }
                .filter { m ->
                    val methods = m.optJSONArray("supportedGenerationMethods") ?: JSONArray()
                    (0 until methods.length()).any { methods.getString(it) == "generateContent" }
                }
                .map { it.getString("name").removePrefix("models/") }
                .filter { name ->
                    name.startsWith("gemini") &&
                        listOf("image", "tts", "embedding", "live", "audio").none { name.contains(it) }
                }
                .sorted()
        }

        /** WAV PCM 16-bit 16 kHz, chuẩn hóa âm lượng vì giọng đã tách thường khá nhỏ. */
        fun wav(audio: FloatArray): ByteArray {
            var peak = 1e-4f
            for (v in audio) peak = max(peak, abs(v))
            val gain = minOf(0.9f / peak, 20f)
            val out = java.nio.ByteBuffer.allocate(44 + audio.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray()).putInt(36 + audio.size * 2).put("WAVE".toByteArray())
                .put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(audio.size * 2)
            for (v in audio) out.putShort((v * gain * 32767f).toInt().coerceIn(-32768, 32767).toShort())
            return out.array()
        }

        private fun request(path: String, body: String?, apiKey: String, readTimeout: Int = 20_000): JSONObject {
            val connection = URL(BASE + path).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = readTimeout
                connection.setRequestProperty("x-goog-api-key", apiKey)
                if (body != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val detail = runCatching {
                        JSONObject(text).getJSONObject("error").getString("message")
                    }.getOrDefault(text.take(200))
                    throw GeminiException(
                        when (code) {
                            400, 401, 403 -> "Gemini từ chối ($code). Kiểm tra API key và tên model. $detail"
                            404 -> "Không có model này ($code). Hãy chọn model khác. $detail"
                            429 -> "Đã hết hạn mức Gemini ($code). Thử lại sau."
                            else -> "Gemini lỗi $code. $detail"
                        },
                        code,
                    )
                }
                return JSONObject(text)
            } finally {
                // Không disconnect(): đọc hết phản hồi là đủ để kết nối HTTPS quay về pool và dùng lại.
            }
        }

        /** Danh sách model theo thứ tự ưu tiên: model người dùng chọn, rồi các model dự phòng có trong tài khoản. */
        fun candidates(model: String, available: List<String>) =
            (listOf(model) + FALLBACKS.filter { it in available }).distinct()

        /** Gửi một yêu cầu rất nhỏ để xem [model] có trả lời không; trả về số ms, mở sẵn kết nối HTTPS. */
        fun probe(apiKey: String, model: String): Long {
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "ping")))))
                .put("generationConfig", JSONObject().put("maxOutputTokens", 1))
            val started = System.nanoTime()
            request("models/$model:generateContent", body.toString(), apiKey, readTimeout = PROBE_TIMEOUT_MS)
            return (System.nanoTime() - started) / 1_000_000
        }

        /** Lệnh nhẹ, không tốn hạn mức, giữ kết nối HTTPS khỏi bị đóng vì để lâu. */
        fun keepAlive(apiKey: String, model: String) {
            request("models/$model", null, apiKey, readTimeout = PROBE_TIMEOUT_MS)
        }

        private const val PROBE_TIMEOUT_MS = 8000
    }

    private fun request(path: String, body: String?) = Companion.request(path, body, apiKey)
}

object WakeWord {
    // Các từ ghép có chữ "duy" nhưng không phải là gọi tên.
    private val compounds = Regex(
        "\\b(tu duy|duy nhat|duy tri|duy tan|duy tam|duy vat|duy my|duy ly|duy thuc)\\b",
    )
    private val name = Regex("\\bduy\\b")

    fun matches(text: String): Boolean {
        val plain = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace('đ', 'd')
            .replace(Regex("[^a-z0-9 ]"), " ")
        return name.containsMatchIn(plain.replace(compounds, " "))
    }
}

/** Đọc câu trả lời bằng giọng tiếng Việt của Android. */
class Speaker(context: Context, private val onWarning: (String) -> Unit) {
    private val ready = CountDownLatch(1)
    @Volatile private var done: CountDownLatch? = null
    @Volatile private var ok = false

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ok = status == TextToSpeech.SUCCESS
        ready.countDown()
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) {
                done?.countDown()
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                done?.countDown()
            }

            override fun onError(id: String?, code: Int) {
                done?.countDown()
            }
        })
    }

    private fun setUp(): Boolean {
        if (!ready.await(10, TimeUnit.SECONDS) || !ok) return false
        val language = tts.setLanguage(Locale("vi", "VN"))
        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
            onWarning("Máy chưa có giọng đọc tiếng Việt, đang dùng giọng mặc định.")
        }
        return true
    }

    private val usable by lazy { setUp() }

    /** Chờ bộ đọc của máy khởi động xong, để câu trả lời đầu tiên không phải chờ. */
    fun warmUp(): Boolean = usable

    /** Tốc độ đọc: 1 là bình thường, 2 là nhanh gấp đôi. Đổi lúc nào cũng được, áp dụng từ câu sau. */
    @Volatile var rate = 1f

    private var currentLanguage = "vi"
    private val missingWarned = HashSet<String>()

    /** Chọn giọng theo mã ngôn ngữ chatbot báo; máy không có giọng đó thì giữ giọng tiếng Việt. */
    private fun useLanguage(tag: String) {
        if (tag == currentLanguage) return
        val result = tts.setLanguage(Locale.forLanguageTag(tag))
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (missingWarned.add(tag)) onWarning("Máy chưa có giọng đọc cho \"$tag\", đọc bằng giọng tiếng Việt.")
            tts.setLanguage(Locale("vi", "VN"))
            currentLanguage = "vi"
        } else {
            currentLanguage = tag
        }
    }

    /** Đọc [text] bằng giọng [language] và chờ đọc xong. */
    fun say(text: String, language: String = "vi") {
        if (text.isBlank()) return
        if (!usable) {
            onWarning("Không khởi động được bộ đọc văn bản của máy.")
            return
        }
        useLanguage(language)
        tts.setSpeechRate(rate)
        val latch = CountDownLatch(1)
        done = latch
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "reply")
        latch.await(120, TimeUnit.SECONDS)
    }

    /** Tổng hợp [text] thành âm thanh 16 kHz, dùng cho chế độ tự kiểm tra. */
    fun synthesize(text: String, file: java.io.File): FloatArray {
        check(usable) { "Không khởi động được bộ đọc văn bản của máy." }
        val latch = CountDownLatch(1)
        done = latch
        file.delete()
        tts.synthesizeToFile(text, Bundle(), file, "synth")
        check(latch.await(60, TimeUnit.SECONDS) && file.length() > 44) { "Máy không tạo được giọng đọc" }
        return readAnyWav(file.readBytes())
    }

    fun stop() {
        tts.stop()
        done?.countDown()
    }

    fun shutdown() {
        stop()
        tts.shutdown()
    }
}

/**
 * Xử lý từng lượt nói đã chốt: gửi chatbot (hoặc chỉ dò tên "Duy" khi đang tạm dừng), rồi đọc trả lời.
 * Các lượt được xử lý lần lượt trên một luồng riêng để không chặn luồng tách giọng.
 */
class Assistant(
    /** Bộ đọc dùng chung của phiên kết nối, đã khởi động sẵn. */
    private val speaker: Speaker,
    private val client: GeminiClient,
    private val emit: (Map<String, Any?>) -> Unit,
    private val onBusyChanged: () -> Unit,
    /** Gọi khi xong hẳn một lượt (đã trả lời và đọc xong, hoặc bỏ qua): lúc này mới bật lại micro. */
    private val onTurnDone: () -> Unit = {},
    /** Kho học tập: chọn từ luyện tập, đếm số lần AI dùng từ. Null thì không dùng. */
    private val learning: com.example.project_1.learning.LearningStore? = null,
    /** Lệnh Kho học tập cho Gemini (thêm/xóa từ, câu bằng giọng nói). */
    private val tools: com.example.project_1.learning.LearningTools? = null,
) {
    private val net = Executors.newSingleThreadExecutor()
    private var nextId = 0

    /** true: gửi thẳng âm thanh giọng đã tách cho Gemini; false: gửi văn bản ASR. */
    @Volatile var sendAudio = false

    @Volatile var paused = false
        private set
    private val pending = AtomicInteger()
    private val submitted = AtomicInteger()

    /** Số lượt đã nhận để xử lý. */
    val received get() = submitted.get()
    val working get() = pending.get() > 0
    @Volatile var speaking = false
        private set

    /** Nhận một lượt vừa chốt: [text] là bản ASR (có thể rỗng), [audio] là giọng đã tách của lượt đó. */
    fun submit(text: String, audio: FloatArray) {
        pending.incrementAndGet()
        submitted.incrementAndGet()
        onBusyChanged()
        net.execute {
            try {
                handle(text, audio)
            } catch (e: Exception) {
                // Bị ngắt vì người dùng bấm Kết thúc thì không phải lỗi.
                if (net.isShutdown) return@execute
                Log.w(TAG, "Lỗi khi gọi Gemini: ${e.javaClass.simpleName}")
                emit(mapOf("type" to "conversationError", "message" to (e.message ?: "Lỗi mạng")))
            } finally {
                pending.decrementAndGet()
                onBusyChanged()
                if (!net.isShutdown && pending.get() == 0) onTurnDone()
            }
        }
    }

    private fun handle(text: String, audio: FloatArray) {
        val id = nextId++
        val voice = sendAudio
        Log.i(TAG, "Chép lời: $text")
        // Chế độ văn bản cần có chữ; chế độ giọng nói vẫn gửi được dù ASR không ra chữ (ví dụ thứ tiếng khác).
        if (text.isBlank() && (!voice || paused)) return
        if (paused) {
            if (!WakeWord.matches(text)) {
                emit(utterance(id, text, sent = false, voice = false))
                return
            }
            paused = false
            onBusyChanged()
        }
        emit(utterance(id, text.ifBlank { "(giọng nói)" }, sent = true, voice = voice))
        val started = System.nanoTime()
        // Chỉ vài từ đang học được chọn ngẫu nhiên cho lượt này, không gửi cả kho.
        val practiceWords = learning?.read { it.pickPractice() }.orEmpty()
        if (practiceWords.isNotEmpty()) Log.i(TAG, "Từ luyện tập: ${practiceWords.joinToString { it.text }}")
        val reply = client.chat(text, if (voice) audio else null, tools, tools?.practiceInstruction(practiceWords))
        val said = reply.text.ifBlank { if (reply.pause) "Mình tạm dừng nhé. Khi cần, hãy gọi Duy." else "" }
        if (reply.pause) {
            paused = true
            onBusyChanged()
        }
        Log.i(TAG, "Trả lời (${ms(started)} ms, ${if (voice) "giọng nói" else "văn bản"}, [${reply.language}], pause=${reply.pause}): $said")
        val replyId = java.util.UUID.randomUUID().toString()
        emit(mapOf("type" to "reply", "text" to said, "pause" to reply.pause, "language" to reply.language, "replyId" to replyId))
        // Câu trả lời dùng để thao tác Kho học tập (xác nhận đã lưu/xóa...) không tính là AI dùng từ.
        if (!reply.usedTools) countLearning(replyId, reply.text)
        speak(said, reply.language)
    }

    /**
     * Đếm từ đang học trong câu trả lời AI vừa gửi thành công (chỉ chữ do AI tạo ra, không tính câu
     * app tự chèn). Mỗi câu trả lời có mã riêng nên không bao giờ bị tính lại.
     */
    private fun countLearning(replyId: String, aiText: String) {
        val store = learning ?: return
        if (aiText.isBlank()) return
        val hit = store.read { b ->
            b.words.any { it.status == com.example.project_1.learning.WordStatus.LEARNING && com.example.project_1.learning.LearningBook.contains(aiText, it.text) }
        }
        if (!hit) return
        val result = store.edit { it.countReply(replyId, aiText) }
        val target = store.read { it.settings.usesToLearn }
        for (w in result.counted) {
            Log.i(TAG, "AI đã dùng từ ${w.text}: ${w.uses}/$target")
            val message = if (w in result.learned) "Từ \"${w.text}\" đủ ${w.uses}/$target câu trả lời, đã chuyển sang Từ đã học"
            else "AI vừa dùng từ \"${w.text}\" (${w.uses}/$target)"
            emit(mapOf("type" to "learningNote", "message" to message))
        }
    }

    private fun utterance(id: Int, text: String, sent: Boolean, voice: Boolean) =
        mapOf("type" to "utterance", "id" to id, "text" to text, "sent" to sent, "voice" to voice)

    private fun speak(text: String, language: String) {
        if (text.isBlank()) return
        speaking = true
        onBusyChanged()
        try {
            speaker.say(text, language)
        } finally {
            speaking = false
            onBusyChanged()
        }
    }

    /** Kết thúc cuộc trò chuyện; bộ đọc vẫn giữ cho lần sau. */
    fun shutdown() {
        net.shutdownNow()
        client.close()
        speaker.stop()
    }

    private fun ms(since: Long) = (System.nanoTime() - since) / 1_000_000

    private companion object {
        const val TAG = "Assistant"
    }
}
