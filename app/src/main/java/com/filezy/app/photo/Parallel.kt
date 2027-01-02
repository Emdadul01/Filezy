package com.filezy.app.photo

import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Splits pixel work by rows over the processor cores, so sliders can keep up with the finger. */
object Parallel {
    private val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
    private val pool = Executors.newFixedThreadPool(threads) { r -> Thread(r, "photo-rows").apply { isDaemon = true } }

    /** Calls [block] with row ranges that together cover 0 until [count], and waits for all of them. */
    fun rows(count: Int, block: (Int, Int) -> Unit) {
        if (threads == 1 || count < 32) {
            block(0, count)
            return
        }
        val size = (count + threads - 1) / threads
        val jobs = (0 until count step size).map { from -> Callable { block(from, minOf(count, from + size)) } }
        pool.invokeAll(jobs).forEach { it.get() }
    }
}
