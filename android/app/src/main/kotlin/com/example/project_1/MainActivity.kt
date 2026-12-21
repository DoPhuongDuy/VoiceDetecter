package com.example.project_1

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
    private var events: EventChannel.EventSink? = null
    private var engine: VoiceEngine? = null
    private var permissionResult: MethodChannel.Result? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val voice = VoiceEngine(applicationContext) { event -> main.post { events?.success(event) } }
        engine = voice
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        EventChannel(messenger, "voice_extractor/events").setStreamHandler(
            object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, sink: EventChannel.EventSink) {
                    events = sink
                }

                override fun onCancel(arguments: Any?) {
                    events = null
                }
            },
        )
        MethodChannel(messenger, "voice_extractor").setMethodCallHandler { call, result ->
            if (call.method == "requestMicrophone") {
                requestMicrophone(result)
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
        fun model() = call.argument<String>("model") ?: "int8"
        fun listen() = call.argument<Boolean>("listen") ?: false
        when (call.method) {
            "isEnrolled" -> return result.success(voice.isEnrolled)
            "geminiStatus" -> return result.success(voice.geminiStatus())
            "saveGemini" -> return voice.saveGemini(call.argument("key"), call.argument("model")) { status, error ->
                main.post { if (error == null) result.success(status) else result.error("gemini", error, null) }
            }
            "forgetGemini" -> voice.forgetGemini()
            "startConversation" -> voice.startConversation(
                model(),
                call.argument<Int>("silenceMs") ?: 700,
                call.argument<Boolean>("selfTest") ?: false,
                call.argument<Boolean>("sendAudio") ?: false,
            )
            "stopConversation" -> voice.stopConversation()
            "connectChat" -> voice.connectChat(call.argument<Boolean>("force") ?: false)
            "chatStatus" -> return result.success(voice.chatStatus())
            "setSendAudio" -> voice.setSendAudio(call.argument<Boolean>("value") ?: false)
            "prepare" -> voice.prepare(model())
            "startEnroll" -> voice.startEnroll()
            "finishEnroll" -> voice.finishEnroll()
            "forgetVoice" -> voice.forgetVoice()
            "startTake" -> voice.startTake(model(), listen())
            "finishTake" -> voice.finishTake()
            "runDemo" -> voice.runDemo(model(), listen())
            "play" -> voice.play(call.argument<Boolean>("separated") ?: true)
            "stopPlayback" -> voice.stopPlayback()
            else -> return result.notImplemented()
        }
        result.success(null)
    }

    private fun requestMicrophone(result: MethodChannel.Result) {
        val permission = Manifest.permission.RECORD_AUDIO
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            result.success(true)
            return
        }
        permissionResult?.success(false)
        permissionResult = result
        requestPermissions(arrayOf(permission), MICROPHONE_REQUEST)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code != MICROPHONE_REQUEST) return
        permissionResult?.success(grants.firstOrNull() == PackageManager.PERMISSION_GRANTED)
        permissionResult = null
    }

    override fun onStop() {
        engine?.onBackground()
        super.onStop()
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        events = null
        engine?.close()
        engine = null
        super.cleanUpFlutterEngine(flutterEngine)
    }

    private companion object {
        const val MICROPHONE_REQUEST = 1
    }
}
