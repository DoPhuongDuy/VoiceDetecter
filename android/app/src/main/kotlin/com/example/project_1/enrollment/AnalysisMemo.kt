package com.example.project_1.enrollment

/**
 * Nhớ kết quả VAD và ECAPA của phần đăng ký theo NỘI DUNG đầu vào: chạy lại với cấu hình khác,
 * bấm Debug hay chấm cả bản gốc lẫn bản sau xử lý mà đầu vào giống hệt thì không tính lại.
 * VAD (Silero tạo mới mỗi lần) và ECAPA cho cùng đầu vào luôn ra cùng kết quả, nên dùng lại an toàn.
 * Giữ bản sao đầu vào để so từng mẫu, không dựa riêng vào mã băm. Xóa khi bỏ hoặc lưu bản nháp.
 */
class AnalysisMemo(private val capacity: Int = 12) {
    enum class Kind { VAD, EMBED }

    private class Entry(val kind: Kind, val hash: Int, val input: FloatArray, val result: FloatArray)

    private val entries = ArrayDeque<Entry>()

    var hits = 0
        private set
    var misses = 0
        private set

    @Synchronized
    fun get(kind: Kind, x: FloatArray, compute: (FloatArray) -> FloatArray): FloatArray {
        val hash = x.contentHashCode()
        val found = entries.indexOfFirst { it.kind == kind && it.hash == hash && it.input.contentEquals(x) }
        if (found >= 0) {
            hits++
            val e = entries.removeAt(found)
            entries.addFirst(e)
            return e.result.copyOf()
        }
        misses++
        val result = compute(x)
        entries.addFirst(Entry(kind, hash, x.copyOf(), result.copyOf()))
        while (entries.size > capacity) entries.removeLast()
        return result
    }

    fun vad(x: FloatArray, compute: (FloatArray) -> FloatArray) = get(Kind.VAD, x, compute)

    fun embed(x: FloatArray, compute: (FloatArray) -> FloatArray) = get(Kind.EMBED, x, compute)

    @Synchronized
    fun clear() = entries.clear()
}
