package com.example.project_1.separation

/**
 * Hàng đợi mẫu âm thanh: thêm vào cuối, lấy ra ở đầu, giữ đúng thứ tự.
 * Dùng thay cho `mảng += khối` và `copyOfRange(n, size)` trong luồng realtime: mỗi lần lấy không phải
 * chép lại phần còn lại. Chỉ dồn mảng về đầu khi cần chỗ, nên chi phí trung bình mỗi mẫu là hằng số.
 * Không an toàn đa luồng: mỗi luồng xử lý dùng một hàng đợi riêng.
 */
class SampleFifo(initialCapacity: Int = 4096) {
    private var buffer = FloatArray(maxOf(16, initialCapacity))
    private var start = 0
    private var end = 0

    val size get() = end - start

    operator fun get(i: Int): Float {
        if (i < 0 || i >= size) throw IndexOutOfBoundsException("$i / $size")
        return buffer[start + i]
    }

    fun append(samples: FloatArray) {
        if (samples.isEmpty()) return
        ensureRoom(samples.size)
        samples.copyInto(buffer, end)
        end += samples.size
    }

    /** Bỏ [n] mẫu đầu (nhiều hơn số đang có thì bỏ hết). */
    fun drop(n: Int) {
        start += n.coerceIn(0, size)
        if (start == end) {
            start = 0
            end = 0
        }
    }

    /** Lấy ra [n] mẫu đầu thành mảng mới. Phải có đủ [n] mẫu. */
    fun take(n: Int): FloatArray {
        require(n in 0..size) { "Cần $n mẫu, chỉ có $size" }
        val out = buffer.copyOfRange(start, start + n)
        drop(n)
        return out
    }

    fun clear() {
        start = 0
        end = 0
    }

    private fun ensureRoom(extra: Int) {
        if (end + extra <= buffer.size) return
        val live = size
        if (live + extra <= buffer.size && start >= buffer.size / 2) {
            buffer.copyInto(buffer, 0, start, end)
        } else {
            val grown = FloatArray(maxOf(buffer.size * 2, live + extra))
            buffer.copyInto(grown, 0, start, end)
            buffer = grown
        }
        start = 0
        end = live
    }
}
