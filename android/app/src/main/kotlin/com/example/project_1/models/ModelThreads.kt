package com.example.project_1.models

import com.example.project_1.AppDefaults

/**
 * Số luồng ONNX của từng model. REAL-TSE và ECAPA chỉnh được (chế độ nhà phát triển),
 * Silero VAD luôn 1 luồng; STT (sherpa-onnx) đặt riêng trong StreamingAsr, không qua đây.
 */
data class ThreadPlan(val separator: Int = AppDefaults.SEPARATOR_THREADS, val encoder: Int = AppDefaults.ENCODER_THREADS) {
    /** Giới hạn trong 1..[cores]. */
    fun clamped(cores: Int) = ThreadPlan(separator.coerceIn(1, maxOf(1, cores)), encoder.coerceIn(1, maxOf(1, cores)))

    fun threadsFor(model: String): Int = when {
        model.startsWith(SEPARATOR) -> separator
        model == ENCODER -> encoder
        model == VAD -> 1
        else -> OTHER
    }

    companion object {
        const val SEPARATOR = "separator_"
        const val ENCODER = "speaker_encoder.onnx"
        const val VAD = "silero_vad.onnx"
        private const val OTHER = 4
    }
}

/** Các tác vụ ONNX chạy tuần tự trên worker. Chỉ đổi cấu hình tại ranh giới giữa hai tác vụ.
 * Giải phóng model hết dùng trước khi nạp bản thay thế để tránh giữ hai bộ trọng số và luồng. */
class SessionCache<S>(
    private val cores: Int,
    private val create: (name: String, threads: Int) -> S,
    private val close: (S) -> Unit,
) {
    private class Loaded<S>(val session: S, val threads: Int)

    private val loaded = HashMap<String, Loaded<S>>()

    var plan = ThreadPlan().clamped(cores)
        private set

    @Synchronized
    fun get(name: String, threads: Int? = null): S {
        loaded[name]?.let { return it.session }
        if (name.startsWith(ThreadPlan.SEPARATOR)) {
            loaded.keys.filter { it.startsWith(ThreadPlan.SEPARATOR) }.forEach { close(loaded.remove(it)!!.session) }
        }
        val n = (threads ?: plan.threadsFor(name)).coerceIn(1, maxOf(1, cores))
        return create(name, n).also { loaded[name] = Loaded(it, n) }
    }

    /** Chỉ gọi khi tác vụ trước đã trả về, không gọi trực tiếp từ giao diện. */
    @Synchronized
    fun useThreads(next: ThreadPlan) {
        plan = next.clamped(cores)
        for ((name, l) in loaded.entries.toList()) {
            // VAD được gọi với số luồng cố định, không theo cài đặt.
            if (name != ThreadPlan.VAD && l.threads != plan.threadsFor(name).coerceIn(1, maxOf(1, cores))) {
                loaded.remove(name)
                close(l.session)
            }
        }
    }

    @Synchronized
    fun closeAll() {
        loaded.values.forEach { close(it.session) }
        loaded.clear()
    }
}
