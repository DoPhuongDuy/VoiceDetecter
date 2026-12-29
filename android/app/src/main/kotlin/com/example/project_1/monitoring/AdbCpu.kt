package com.example.project_1.monitoring

import java.io.File

/** Debug only. The ADB helper writes uptime in seconds and aggregate CPU in hundredths of a percent. */
internal object AdbCpu {
    fun read(file: File, elapsedMs: Long): Double? {
        if (!file.isFile || file.length() !in 1L..64L) return null
        return try {
            parse(file.readText(), elapsedMs)
        } catch (_: java.io.IOException) {
            null
        }
    }

    fun parse(line: String, elapsedMs: Long): Double? {
        val parts = line.trim().split(' ')
        if (parts.size != 2) return null
        val seconds = parts[0].toDoubleOrNull() ?: return null
        val hundredths = parts[1].toIntOrNull() ?: return null
        if (!seconds.isFinite() || seconds < 0 || hundredths !in 0..10000) return null
        val age = elapsedMs - (seconds * 1000).toLong()
        return if (age in -100L..3000L) hundredths / 100.0 else null
    }
}
