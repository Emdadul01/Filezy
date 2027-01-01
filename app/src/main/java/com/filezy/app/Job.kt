package com.filezy.app

class CancelledException : Exception("Cancelled")

/** Shared state between a worker thread and the progress dialog. */
class Job {
    @Volatile
    var cancelled = false

    @Volatile
    var paused = false

    @Volatile
    var listener: ((String, Int) -> Unit)? = null

    private var last = 0L

    /** Speed / time left line of the running copy, empty for other jobs. */
    @Volatile
    var stats = ""

    var pauses = 0
        private set

    fun check() {
        if (paused) pauses++
        while (paused && !cancelled) {
            try {
                Thread.sleep(150)
            } catch (e: InterruptedException) {
                break
            }
        }
        if (cancelled) throw CancelledException()
    }

    /** total <= 0 means indeterminate. */
    fun report(text: String, done: Long, total: Long, info: String = "") {
        val now = System.currentTimeMillis()
        if (now - last < 120) return
        last = now
        val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1
        stats = info
        listener?.invoke(text, pct)
    }
}
