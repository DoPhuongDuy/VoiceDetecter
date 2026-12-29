package com.example.project_1.monitoring

/**
 * Một lần đo RAM/CPU cho mọi nơi cần: thanh RAM/CPU trên giao diện và thông báo khi chạy nền.
 * Trước đây mỗi nơi tự gọi SystemStats.sample() theo nhịp riêng, làm khoảng đo CPU bị chia nhỏ
 * và đọc /proc hai lần. Giờ chỉ một nhịp gọi [tick]; ai cần số mới nhất ngoài nhịp thì dùng [latest].
 */
class StatsFanout(private val sample: () -> Map<String, Any?>, private val noticeEvery: Int = 2) {
    @Volatile var toUi: ((Map<String, Any?>) -> Unit)? = null
    @Volatile var toNotice: ((Map<String, Any?>) -> Unit)? = null

    val active get() = toUi != null || toNotice != null

    private var ticks = 0L

    @Volatile var latest: Map<String, Any?>? = null
        private set

    /** Đo một lần rồi gửi cho giao diện (mỗi lần) và thông báo (mỗi [noticeEvery] lần). */
    @Synchronized
    fun tick() {
        val ui = toUi
        val notice = toNotice
        if (ui == null && notice == null) return
        val s = sample()
        latest = s
        ui?.invoke(s)
        if (notice != null && ticks % noticeEvery == 0L) notice(s)
        ticks++
    }

    /** Số đo gần nhất; chưa có thì đo ngay một lần. */
    @Synchronized
    fun latestOrSample(): Map<String, Any?> = latest ?: sample().also { latest = it }
}
