package com.filezy.app

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import java.util.ArrayDeque
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Small background loader + memory cache for APK icons, PDF pages and album art.
 *
 * Newest request first: while the user flings through a long list, the rows that are on screen now are loaded before
 * the ones that were scrolled past. Requests whose row has been recycled ([wanted] returns false) are dropped without
 * doing any work. Worker threads run at background priority so they never compete with the UI thread.
 */
object IconLoader {
    private class Task(
        val key: String,
        val producer: () -> Bitmap?,
        val wanted: () -> Boolean,
        val onDone: (Bitmap?) -> Unit
    )

    private const val WORKERS = 2
    private const val MAX_QUEUE = 256

    private val lock = Object()
    private val queue = ArrayDeque<Task>()
    private var started = false
    private val main = Handler(Looper.getMainLooper())
    private val cache = LruCache<String, Bitmap>(200)
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet<String>())
    private val extras = ConcurrentHashMap<String, String>()

    fun cached(key: String): Bitmap? = cache.get(key)

    fun isFailed(key: String): Boolean = failed.contains(key)

    fun extraOf(key: String): String? = extras[key]

    fun putExtra(key: String, value: String) {
        extras[key] = value
    }

    private fun startWorkers() {
        if (started) return
        started = true
        for (i in 0 until WORKERS) {
            val t = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                while (true) {
                    val task: Task
                    synchronized(lock) {
                        while (queue.isEmpty()) lock.wait()
                        task = queue.pollLast()!!
                    }
                    run(task)
                }
            }, "icon-loader-$i")
            t.isDaemon = true
            t.start()
        }
    }

    private fun run(task: Task) {
        if (!task.wanted()) return
        val cachedNow = cache.get(task.key)
        val bmp = cachedNow ?: try {
            task.producer()
        } catch (e: Throwable) {
            null
        }
        if (cachedNow == null) {
            if (bmp != null) cache.put(task.key, bmp) else failed.add(task.key)
        }
        main.post { task.onDone(bmp) }
    }

    fun load(key: String, producer: () -> Bitmap?, onDone: (Bitmap?) -> Unit) = load(key, producer, { true }, onDone)

    fun load(key: String, producer: () -> Bitmap?, wanted: () -> Boolean, onDone: (Bitmap?) -> Unit) {
        synchronized(lock) {
            startWorkers()
            // a long fling can queue far more than will ever be visible: the oldest requests are the ones to drop
            while (queue.size >= MAX_QUEUE) queue.pollFirst()
            queue.addLast(Task(key, producer, wanted, onDone))
            lock.notify()
        }
    }
}
