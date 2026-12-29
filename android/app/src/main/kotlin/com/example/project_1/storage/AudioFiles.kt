package com.example.project_1.storage

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

/**
 * Các file âm thanh đã lưu trong `test_data`: bản ghi đăng ký của từng mẫu giọng, và bản gốc /
 * bản đã tách của từng phiên test. Cho phép nghe, gửi qua ứng dụng khác, hoặc mở bằng ứng dụng khác.
 */
class AudioFiles(private val context: Context, private val root: File) {
    private val authority = "${context.packageName}.files"

    /** Danh sách file, mới nhất trước. */
    fun list(): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        File(root, "profiles").listFiles()?.forEach { folder ->
            val meta = readJson(File(folder, "profile.json"))
            // Mẫu cũ chỉ có enroll.wav (bản gốc); mẫu mới có thêm phần đã đưa vào ECAPA.
            for ((name, suffix) in listOf("enroll.wav" to "", "enroll_processed.wav" to " · sau xử lý")) {
                val wav = File(folder, name).takeIf { it.isFile } ?: continue
                out += entry(
                    wav, kind = "enroll", group = "Bản ghi đăng ký giọng",
                    title = "${meta?.optString("name") ?: "?"} · ${meta?.optString("label") ?: folder.name}$suffix",
                    folder = folder.name,
                    extra = mapOf("highPass" to (meta?.optBoolean("highPass", false) ?: false)),
                )
            }
        }
        File(root, "sessions").listFiles()?.forEach { folder ->
            val meta = readJson(File(folder, "meta.json"))
            val who = meta?.optJSONObject("profile")?.let { "${it.optString("name")} · ${it.optString("label")}" } ?: "?"
            for ((name, kind, what) in listOf(
                Triple("raw.wav", "raw", "bản gốc"),
                Triple("separated.wav", "separated", "đã tách"),
            )) {
                val wav = File(folder, name).takeIf { it.isFile } ?: continue
                out += entry(
                    wav, kind = kind, group = "Phiên test",
                    title = "$who · $what",
                    folder = folder.name,
                    extra = mapOf("source" to meta?.optString("source"), "model" to meta?.optString("model")),
                )
            }
        }
        return out.sortedByDescending { it["modified"] as Long }
    }

    private fun entry(
        file: File,
        kind: String,
        group: String,
        title: String,
        folder: String,
        extra: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> = mapOf(
        "path" to file.absolutePath,
        "name" to file.name,
        "folder" to folder,
        "kind" to kind,
        "group" to group,
        "title" to title,
        "bytes" to file.length(),
        "seconds" to (file.length() - WAV_HEADER).coerceAtLeast(0) / BYTES_PER_SECOND,
        "modified" to file.lastModified(),
    ) + extra

    /** Gửi một file (hoặc cả phiên: bản gốc, bản đã tách, meta.json) qua ứng dụng khác. */
    fun share(path: String, wholeSession: Boolean) {
        val file = checked(path)
        val files = if (wholeSession && file.parentFile?.parentFile?.name == "sessions") {
            file.parentFile!!.listFiles()!!.filter { it.isFile }.sortedBy { it.name }
        } else listOf(file)
        val uris = ArrayList(files.map { uri(it) })
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.putExtra(Intent.EXTRA_SUBJECT, file.parentFile?.name ?: file.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        context.startActivity(
            Intent.createChooser(send, "Gửi tệp âm thanh").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Mở file bằng ứng dụng nghe nhạc hoặc quản lý file khác trên máy. */
    fun open(path: String) {
        val uri = uri(checked(path))
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/wav")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(
            Intent.createChooser(view, "Mở bằng").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Chỉ chấp nhận file nằm trong thư mục dữ liệu test của app. */
    fun checked(path: String): File {
        val file = File(path).canonicalFile
        check(file.path.startsWith(root.canonicalPath + File.separator) && file.isFile) { "Không có tệp này" }
        return file
    }

    private fun uri(file: File): Uri = FileProvider.getUriForFile(context, authority, file)

    private fun readJson(file: File) = runCatching { JSONObject(file.readText()) }.getOrNull()

    private companion object {
        const val WAV_HEADER = 44L
        const val BYTES_PER_SECOND = 32000.0 // 16 kHz, 16-bit, mono
    }
}

/** Phát một file WAV đã lưu; báo trạng thái qua [emit] (filePlayback). */
class FilePlayer(private val emit: (Map<String, Any?>) -> Unit) {
    private var player: MediaPlayer? = null
    private var path: String? = null

    @Synchronized
    fun play(file: File) {
        stop()
        val next = MediaPlayer()
        try {
            next.setDataSource(file.path)
            next.setOnCompletionListener { finished(next) }
            next.prepare()
            next.start()
        } catch (e: Exception) {
            next.release()
            Log.w("FilePlayer", "Không phát được ${file.name}: ${e.message}")
            throw IllegalStateException("Không phát được tệp này")
        }
        player = next
        path = file.absolutePath
        emit(mapOf("type" to "filePlayback", "path" to path, "playing" to true))
    }

    @Synchronized
    private fun finished(which: MediaPlayer) {
        if (which === player) stop()
    }

    @Synchronized
    fun stop() {
        val old = player ?: return
        player = null
        runCatching { old.stop() }
        old.release()
        emit(mapOf("type" to "filePlayback", "path" to path, "playing" to false))
        path = null
    }
}
