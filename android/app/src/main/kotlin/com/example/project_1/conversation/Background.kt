package com.example.project_1.conversation

import com.example.project_1.MainActivity
import com.example.project_1.R
import com.example.project_1.VoiceEngine
import com.example.project_1.audio.readWav
import com.example.project_1.models.ModelStore
import com.example.project_1.separation.SAMPLE_RATE

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import io.flutter.plugin.common.EventChannel

/**
 * Giữ VoiceEngine sống suốt vòng đời tiến trình (không theo Activity), để cuộc trò chuyện
 * vẫn chạy khi app xuống nền hoặc Activity bị tạo lại.
 */
object VoiceHost {
    private val main = Handler(Looper.getMainLooper())

    @Volatile var sink: EventChannel.EventSink? = null
    var engine: VoiceEngine? = null
        private set

    fun engine(context: Context): VoiceEngine =
        engine ?: VoiceEngine(context.applicationContext) { event -> main.post { sink?.success(event) } }
            .also { engine = it }

    /** Thoát app: dừng mọi thứ và đóng kết nối. */
    fun shutdown() {
        engine?.close()
        engine = null
    }
}

/** Thông báo của app: một thông báo cố định khi đang trò chuyện, và thông báo nổi khi nhường/lấy lại micro. */
object Notices {
    const val STATUS_ID = 1
    private const val ALERT_ID = 2
    private const val STATUS_CHANNEL = "conversation"
    private const val ALERT_CHANNEL = "microphone"
    const val ACTION_STOP = "com.example.project_1.STOP_CONVERSATION"

    private fun manager(context: Context) =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun channels(context: Context) {
        val m = manager(context)
        m.createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL, "Đang trò chuyện", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Trạng thái trò chuyện khi app chạy nền"
            },
        )
        m.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL, "Micro", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Báo khi app nhường micro cho ứng dụng khác hoặc lấy lại micro"
            },
        )
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun status(context: Context, text: String, title: String = "Trò chuyện đang chạy"): Notification {
        channels(context)
        val stop = PendingIntent.getService(
            context, 1,
            Intent(context, ConversationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(context, STATUS_CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(context))
            .addAction(Notification.Action.Builder(null, "Kết thúc", stop).build())
            .build()
    }

    fun updateStatus(context: Context, text: String, title: String = "Trò chuyện đang chạy") {
        if (!canPost(context)) return
        manager(context).notify(STATUS_ID, status(context, text, title))
    }

    fun alert(context: Context, title: String, text: String) {
        if (!canPost(context)) return
        channels(context)
        manager(context).notify(
            ALERT_ID,
            Notification.Builder(context, ALERT_CHANNEL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(openApp(context))
                .build(),
        )
    }

    fun clearAll(context: Context) {
        manager(context).cancel(ALERT_ID)
        manager(context).cancel(STATUS_ID)
    }

    private fun canPost(context: Context) = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

/**
 * Foreground service loại micro: cho phép tiếp tục ghi âm và trò chuyện khi app chạy nền.
 * Chỉ chạy trong lúc đang trò chuyện.
 */
class ConversationService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Notices.ACTION_STOP) {
            VoiceHost.engine?.stopConversation()
            return START_NOT_STICKY
        }
        val notification = Notices.status(this, "Đang nghe")
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(Notices.STATUS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(Notices.STATUS_ID, notification)
            }
        } catch (e: Exception) {
            // Ví dụ: chưa có quyền micro. Vẫn trò chuyện được khi app đang mở.
            Log.w(TAG, "Không chạy nền được: ${e.javaClass.simpleName}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Người dùng vuốt tắt app trong danh sách gần đây: coi như thoát app. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        VoiceHost.shutdown()
        stopSelf()
    }

    companion object {
        private const val TAG = "ConversationService"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, ConversationService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ConversationService::class.java))
        }
    }
}

/**
 * Theo dõi micro của cả máy: khi ứng dụng khác bắt đầu ghi âm, đang gọi điện, hoặc hệ thống
 * làm im micro của app, thì báo [onYield]; khi micro rảnh trở lại thì báo [onAvailable].
 */
class MicArbiter(
    context: Context,
    private val ownSession: () -> Int?,
    private val onYield: () -> Unit,
    private val onAvailable: () -> Unit,
) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    @Volatile var yielded = false
        private set

    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) = check(configs)
    }

    private val poll = object : Runnable {
        override fun run() {
            check(audio.activeRecordingConfigurations)
            if (yielded) main.postDelayed(this, POLL_MS)
        }
    }

    fun start() = main.post { audio.registerAudioRecordingCallback(callback, main) }

    fun stop() = main.post {
        audio.unregisterAudioRecordingCallback(callback)
        main.removeCallbacks(poll)
        yielded = false
    }

    /** Có ứng dụng khác đang dùng micro (ghi âm hoặc gọi điện) không. */
    fun busyElsewhere(configs: List<AudioRecordingConfiguration> = audio.activeRecordingConfigurations): Boolean {
        val own = ownSession()
        val inCall = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
        return inCall || configs.any { it.clientAudioSessionId != own }
    }

    private fun check(configs: List<AudioRecordingConfiguration>) {
        val own = ownSession()
        val silenced = own != null && configs.any { it.clientAudioSessionId == own && it.isClientSilenced }
        if (!yielded && (silenced || (own != null && busyElsewhere(configs)))) {
            yielded = true
            Log.i(TAG, "Nhường micro (bị làm im: $silenced)")
            onYield()
            main.removeCallbacks(poll)
            main.postDelayed(poll, POLL_MS)
        } else if (yielded && !busyElsewhere(configs)) {
            yielded = false
            Log.i(TAG, "Micro rảnh, lấy lại")
            main.removeCallbacks(poll)
            onAvailable()
        }
    }

    /** Gọi trước khi mở micro: nếu đang có app khác dùng thì nhường luôn, không mở. */
    fun yieldIfBusy(): Boolean {
        if (yielded) return true
        if (!busyElsewhere()) return false
        yielded = true
        onYield()
        main.removeCallbacks(poll)
        main.postDelayed(poll, POLL_MS)
        return true
    }

    private companion object {
        const val TAG = "MicArbiter"
        const val POLL_MS = 2000L
    }
}
