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

    fun check() {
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
    fun report(text: String, done: Long, total: Long) {
        val now = System.currentTimeMillis()
        if (now - last < 120) return
        last = now
        val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1
        listener?.invoke(text, pct)
    }
}
