package com.example.project_1

import com.example.project_1.audio.*
import com.example.project_1.conversation.*
import com.example.project_1.enrollment.*
import com.example.project_1.models.*
import com.example.project_1.separation.*

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val main = Handler(Looper.getMainLooper())
    private var engine: VoiceEngine? = null
    private var permissionResult: MethodChannel.Result? = null
    private var pickResult: MethodChannel.Result? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        // Engine sống theo tiến trình (không theo Activity) để trò chuyện tiếp được khi chạy nền.
        val voice = VoiceHost.engine(this)
        engine = voice
        runBenchIfAsked(intent)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        EventChannel(messenger, "voice_extractor/events").setStreamHandler(
            object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, sink: EventChannel.EventSink) {
                    VoiceHost.sink = sink
                }

                override fun onCancel(arguments: Any?) {
                    VoiceHost.sink = null
                }
            },
        )
        MethodChannel(messenger, "voice_extractor").setMethodCallHandler { call, result ->
            if (call.method == "requestMicrophone") {
                request(Manifest.permission.RECORD_AUDIO, MICROPHONE_REQUEST, result)
            } else if (call.method == "pickAudio") {
                pickAudio(result)
            } else if (call.method == "requestNotifications") {
                if (android.os.Build.VERSION.SDK_INT < 33) result.success(true)
                else request(Manifest.permission.POST_NOTIFICATIONS, NOTIFICATION_REQUEST, result)
            } else {
                try {
                    handle(voice, call, result)
                } catch (e: Exception) {
                    result.error("engine", e.message, null)
                }
            }
        }
    }

    private fun handle(voice: VoiceEngine, call: MethodCall, result: MethodChannel.Result) {
        // Bản release gọn chỉ có INT8 trong gói: luôn dùng INT8, bỏ qua yêu cầu FP32.
        fun model() = if (AppDefaults.RELEASE_LITE) AppDefaults.RELEASE_SEPARATOR_MODEL
        else call.argument<String>("model") ?: AppDefaults.SEPARATOR_MODEL
        fun listen() = call.argument<Boolean>("listen") ?: false
        when (call.method) {
            "isEnrolled" -> return result.success(voice.isEnrolled)
            "geminiStatus" -> return result.success(voice.geminiStatus())
            "saveGemini" -> return voice.saveGemini(call.argument("key"), call.argument("model")) { status, error ->
                main.post { if (error == null) result.success(status) else result.error("gemini", error, null) }
            }
            "forgetGemini" -> voice.forgetGemini()
            "setSpeechRate" -> voice.setSpeechRate((call.argument<Double>("value") ?: 1.0).toFloat())
            "startConversation" -> voice.startConversation(
                model(),
                call.argument<Int>("silenceMs") ?: AppDefaults.SILENCE_MS,
                call.argument<Boolean>("selfTest") ?: false,
                call.argument<Boolean>("sendAudio") ?: AppDefaults.SEND_AUDIO,
                call.argument<String>("script"),
            )
            "stopConversation" -> voice.stopConversation()
            "connectChat" -> voice.connectChat(call.argument<Boolean>("force") ?: false)
            "chatStatus" -> return result.success(voice.chatStatus())
            "setSendAudio" -> voice.setSendAudio(call.argument<Boolean>("value") ?: false)
            "prepare" -> voice.prepare(model())
            "startEnroll" -> voice.startEnroll(call.argument<String>("name"), EnrollConfig.fromMap(call.argument<Map<*, *>>("config")))
            "cancelEnroll" -> voice.cancelEnroll()
            "closeEnroll" -> voice.closeEnroll()
            "appSettings" -> return result.success(voice.appSettings())
            "setEnrollSeconds" -> voice.setEnrollRecordSeconds(call.argument<Int>("seconds") ?: AppDefaults.ENROLL_RECORD_SECONDS)
            "setModelThreads" -> voice.setModelThreads(
                call.argument<Int>("separator") ?: AppDefaults.SEPARATOR_THREADS,
                call.argument<Int>("encoder") ?: AppDefaults.ENCODER_THREADS,
            )
            "resetModelThreads" -> voice.resetModelThreads()
            "setSegmentProbe" -> voice.setSegmentProbe(call.argument<Boolean>("on") ?: false)
            "setDeveloper" -> voice.setDeveloper(call.argument<Boolean>("on") ?: true)
            "setEnrollConfig" -> voice.saveEnrollConfig(EnrollConfig.fromMap(call.argument<Map<*, *>>("config")))
            "openEnrollment" -> voice.openEnrollment(call.argument<String>("id")!!)
            "reprocessEnroll" -> voice.reprocessEnroll(EnrollConfig.fromMap(call.argument<Map<*, *>>("config")))
            "debugEnroll" -> voice.debugEnroll()
            "setEnrollAnswer" -> voice.setEnrollAnswer(call.argument<String>("text") ?: "")
            "playEnroll" -> return result.success(voice.playEnroll(call.argument<Boolean>("processed") ?: false))
            "saveEnroll" -> voice.saveEnroll()
            "profiles" -> return result.success(voice.profilesStatus())
            "selectProfile" -> voice.selectProfile(call.argument<String>("id")!!)
            "deleteProfile" -> voice.deleteProfile(call.argument<String>("id")!!)
            "listSessions" -> return result.success(voice.listSessions())
            "loadSession" -> voice.loadSession(call.argument<String>("id")!!)
            "replaySession" -> voice.replaySession(call.argument<String>("id")!!, model())
            "setAnswer" -> voice.setAnswer(call.argument<String>("id")!!, call.argument<String>("text") ?: "")
            "renameSession" -> voice.renameSession(call.argument<String>("id")!!, call.argument<String>("name") ?: "")
            "deleteSession" -> voice.deleteSession(call.argument<String>("id")!!)
            "filters" -> return result.success(voice.filterSettings().toMap())
            "inputGain" -> return result.success(voice.inputGainSettings().toMap())
            "setInputGain" -> voice.setInputGain(
                call.argument<Boolean>("on") ?: false,
                call.argument<Int>("db") ?: AppDefaults.INPUT_GAIN_DB,
                call.argument<Boolean>("limiter") ?: false,
                call.argument<Boolean>("restore") ?: AppDefaults.INPUT_GAIN_RESTORE,
            )
            "setFilters" -> voice.setFilters(call.argument<Boolean>("highPass") ?: false, call.argument<Boolean>("rnnoise") ?: false)
            "learningSnapshot" -> return result.success(voice.learningSnapshot())
            "learningAddWord" -> return voice.learningAddWord(call.argument<String>("word")!!, call.argument<String>("sentence") ?: "") { r, e ->
                main.post { if (e == null) result.success(r) else result.error("learning", e, null) }
            }
            "learningAddSentences" -> return voice.learningAddSentences(call.argument<List<String>>("sentences").orEmpty(), call.argument<String>("context") ?: "") { r, e ->
                main.post { if (e == null) result.success(r) else result.error("learning", e, null) }
            }
            "learningUpdateWord" -> voice.learningUpdateWord(id(call), call.argument<String>("text")!!, call.argument<List<Map<String, Any?>>>("meanings").orEmpty())
            "learningDeleteWord" -> voice.learningDeleteWord(id(call))
            "learningSetStatus" -> voice.learningSetStatus(id(call), call.argument<Boolean>("learned") ?: false)
            "learningUpdateSentence" -> voice.learningUpdateSentence(id(call), call.argument<String>("text")!!, call.argument<String>("translation") ?: "")
            "learningDeleteSentence" -> voice.learningDeleteSentence(id(call))
            "learningSetSettings" -> voice.learningSetSettings(call.argument<Int>("wordsPerReply") ?: AppDefaults.WORDS_PER_REPLY, call.argument<Int>("usesToLearn") ?: AppDefaults.USES_TO_LEARN)
            "leakGate" -> return result.success(voice.leakGateEnabled())
            "setLeakGate" -> voice.setLeakGate(call.argument<Boolean>("on") ?: true)
            "playClip" -> return result.success(voice.playClip(call.argument<Int>("from") ?: 0, call.argument<Int>("to") ?: 0, call.argument<Boolean>("original") ?: false))
            "segmentWords" -> return result.success(com.example.project_1.learning.WordSegmenter.split(call.argument<String>("text") ?: ""))
            "speakText" -> voice.speakText(call.argument<String>("text")!!, call.argument<String>("language") ?: "en")
            "audioFiles" -> return result.success(voice.audioFileList())
            "playFile" -> voice.playFile(call.argument<String>("path")!!)
            "stopFile" -> voice.stopFile()
            "shareFile" -> voice.shareFile(call.argument<String>("path")!!, call.argument<Boolean>("wholeSession") ?: false)
            "openFile" -> voice.openFile(call.argument<String>("path")!!)
            "watchStats" -> voice.watchStats(call.argument<Boolean>("on") ?: false)
            "testDataDir" -> return result.success(voice.testDataDir.absolutePath)
            "finishEnroll" -> voice.finishEnroll()
            "enrollFromFile" -> voice.enrollFromFile(
                call.argument<String>("name"),
                android.net.Uri.parse(call.argument<String>("uri")!!),
                EnrollConfig.fromMap(call.argument<Map<*, *>>("config")),
            )
            "runFile" -> voice.runFile(android.net.Uri.parse(call.argument<String>("uri")!!), model())
            "forgetVoice" -> voice.forgetVoice()
            "startTake" -> voice.startTake(model(), listen())
            "finishTake" -> voice.finishTake()
            "runDemo" -> voice.runDemo(model(), listen(), call.argument<String>("voice") ?: "male")
            "play" -> voice.play(call.argument<Boolean>("separated") ?: true)
            "stopPlayback" -> voice.stopPlayback()
            else -> return result.notImplemented()
        }
        result.success(null)
    }

    /**
     * Bài đo, chỉ cho bản debug: adb shell am start -n <app>/.MainActivity với
     * --ez leakBench true|false (lọc tiếng lọt), --es enrollBench configs|store|sessions:8,9 (đăng ký),
     * --es fakeMic enroll (dùng âm thanh dựng sẵn thay micro khi đăng ký; chuỗi rỗng để tắt).
     */
    private fun runBenchIfAsked(intent: android.content.Intent?) {
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) return
        intent?.getStringExtra("fakeMic")?.let { engine?.useFakeMic(it) }
        intent?.getStringExtra("enrollBench")?.let { mode ->
            intent.removeExtra("enrollBench")
            main.postDelayed({ runCatching { engine?.runEnrollBench(mode) }.onFailure { android.util.Log.w("EnrollBench", "Không chạy được: ${it.message}") } }, 3000)
        }
        if (intent?.hasExtra("leakBench") != true) return
        val on = intent.getBooleanExtra("leakBench", true)
        intent.removeExtra("leakBench")
        main.postDelayed({ runCatching { engine?.runLeakBench(on) }.onFailure { android.util.Log.w("LeakBench", "Không chạy được: ${it.message}") } }, 3000)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        runBenchIfAsked(intent)
    }

    /** id từ Flutter có thể là Int hoặc Long tùy độ lớn. */
    private fun id(call: MethodCall): Long = (call.argument<Any>("id") as Number).toLong()

    private fun request(permission: String, code: Int, result: MethodChannel.Result) {
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            result.success(true)
            return
        }
        permissionResult?.success(false)
        permissionResult = result
        requestPermissions(arrayOf(permission), code)
    }

    /** Mở trình chọn file của Android (không cần quyền đọc bộ nhớ). Trả về {uri, name} hoặc null nếu hủy. */
    private fun pickAudio(result: MethodChannel.Result) {
        pickResult?.success(null)
        pickResult = result
        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(android.content.Intent.CATEGORY_OPENABLE)
            .setType("audio/*")
        try {
            startActivityForResult(intent, PICK_AUDIO_REQUEST)
        } catch (e: Exception) {
            pickResult = null
            result.error("pick", "Máy không có trình chọn file", null)
        }
    }

    @Deprecated("Dùng cho trình chọn file của Android; FlutterActivity không có Activity Result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_AUDIO_REQUEST) return
        val result = pickResult ?: return
        pickResult = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            result.success(null)
            return
        }
        result.success(mapOf("uri" to uri.toString(), "name" to com.example.project_1.audio.AudioFileDecoder.displayName(this, uri)))
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code != MICROPHONE_REQUEST && code != NOTIFICATION_REQUEST) return
        permissionResult?.success(grants.firstOrNull() == PackageManager.PERMISSION_GRANTED)
        permissionResult = null
    }

    override fun onStop() {
        engine?.onBackground()
        super.onStop()
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        VoiceHost.sink = null
        // Chỉ dừng hẳn khi người dùng thoát app; Activity bị tạo lại thì engine vẫn chạy tiếp.
        if (isFinishing) VoiceHost.shutdown()
        engine = null
        super.cleanUpFlutterEngine(flutterEngine)
    }

    private companion object {
        const val MICROPHONE_REQUEST = 1
        const val NOTIFICATION_REQUEST = 2
        const val PICK_AUDIO_REQUEST = 3
    }
}
