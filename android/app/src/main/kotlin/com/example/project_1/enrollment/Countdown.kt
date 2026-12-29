package com.example.project_1.enrollment

/**
 * Đếm ngược trước khi mở micro. [post] hẹn chạy một việc sau số mili giây cho trước, trên CÙNG luồng
 * với [start] và [cancel], nên sau [cancel] chắc chắn không còn lần gọi nào có tác dụng.
 */
class Countdown(private val post: (Long, () -> Unit) -> Unit) {
    private var run = 0

    var running = false
        private set

    /** [onTick] nhận số giây còn lại (3, 2, 1); [onDone] gọi đúng một lần khi hết đủ [seconds] giây. */
    fun start(seconds: Int, onTick: (Int) -> Unit, onDone: () -> Unit) {
        val mine = ++run
        running = true
        fun step(left: Int) {
            if (mine != run) return
            if (left == 0) {
                running = false
                onDone()
                return
            }
            onTick(left)
            post(1000) { step(left - 1) }
        }
        step(seconds)
    }

    fun cancel() {
        run++
        running = false
    }
}
