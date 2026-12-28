package com.example.project_1.monitoring

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * Đo RAM và CPU của tiến trình app so với cả máy.
 *
 * Mọi phần tách âm (ONNX Runtime, sherpa-onnx, ghi âm, VAD) chạy bằng nhiều luồng trong
 * cùng một tiến trình, không có tiến trình con, nên số đo của /proc/self đã gồm tất cả.
 * Giọng đọc (TTS) chạy trong tiến trình của Google TTS nên không tính vào đây.
 */
class SystemStats(context: Context) {
    private val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val ticksPerSecond = Os.sysconf(OsConstants._SC_CLK_TCK).toDouble()
    private val cores = Runtime.getRuntime().availableProcessors()

    private var lastTicks = -1L
    private var lastWall = 0L
    private var lastDeviceBusy = -1L
    private var lastDeviceTotal = -1L

    @Synchronized
    fun sample(): Map<String, Any?> {
        val memory = ActivityManager.MemoryInfo().also { activity.getMemoryInfo(it) }
        val status = readStatus()
        val rssMb = (status["VmRSS"] ?: 0L) / 1024.0
        val totalMb = memory.totalMem / MB
        val usedMb = (memory.totalMem - memory.availMem) / MB

        // CPU của app = (utime + stime) tăng thêm / thời gian thực / số lõi.
        val ticks = readProcessTicks()
        val wall = SystemClock.elapsedRealtimeNanos()
        var appCpu: Double? = null
        if (ticks >= 0 && lastTicks >= 0) {
            val busySeconds = (ticks - lastTicks) / ticksPerSecond
            val wallSeconds = (wall - lastWall) / 1e9
            if (wallSeconds > 0) appCpu = 100.0 * busySeconds / wallSeconds / cores
        }
        lastTicks = ticks
        lastWall = wall

        return mapOf(
            "type" to "stats",
            "appRamMb" to rssMb,
            "systemRamTotalMb" to totalMb,
            "systemRamUsedMb" to usedMb,
            "appRamPercent" to 100.0 * rssMb / totalMb,
            "appCpuPercent" to appCpu,
            "deviceCpuPercent" to deviceCpu(),
            "cores" to cores,
            "threads" to status["Threads"],
        )
    }

    /** VmRSS (kB) và số luồng từ /proc/self/status. */
    private fun readStatus(): Map<String, Long> = try {
        File("/proc/self/status").readLines().mapNotNull { line ->
            val key = line.substringBefore(':')
            if (key != "VmRSS" && key != "Threads") return@mapNotNull null
            line.substringAfter(':').trim().split(Regex("\\s+")).first().toLongOrNull()?.let { key to it }
        }.toMap()
    } catch (_: Exception) {
        emptyMap()
    }

    /** utime + stime của cả tiến trình (mọi luồng), đơn vị clock tick. */
    private fun readProcessTicks(): Long = try {
        val fields = File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ')
        // Sau tên tiến trình: state là trường 3, utime là 14, stime là 15 (đếm từ 1).
        fields[11].toLong() + fields[12].toLong()
    } catch (_: Exception) {
        -1
    }

    /**
     * CPU của cả máy từ /proc/stat. Từ Android 8, app thường không được đọc file này,
     * khi đó trả về null và giao diện ghi rõ là không đo được.
     */
    private fun deviceCpu(): Double? = try {
        val parts = File("/proc/stat").readLines().first().split(Regex("\\s+")).drop(1).map { it.toLong() }
        val idle = parts[3] + parts.getOrElse(4) { 0 }
        val total = parts.sum()
        val busy = total - idle
        val result = if (lastDeviceTotal >= 0 && total > lastDeviceTotal) {
            100.0 * (busy - lastDeviceBusy) / (total - lastDeviceTotal)
        } else null
        lastDeviceBusy = busy
        lastDeviceTotal = total
        result
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val MB = 1024.0 * 1024.0
    }
}
