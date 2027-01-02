package com.filezy.app

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.io.File

class ExtractMeta(
    val arc: File,
    val type: ArchiveType,
    val dest: File,
    val existed: Boolean,
    val joined: Boolean
)

class CompressMeta(val items: List<FileEntry>)

/**
 * Runs file jobs one after another on a worker thread, with a foreground service and a notification
 * (pause / resume / cancel) so that they keep running when the app is in the background.
 */
object JobQueue {

    class Task(
        val id: Int,
        val title: String,
        val kind: String,
        val meta: Any?,
        val work: (Job) -> Any?
    ) {
        val job = Job()

        /** A running FFmpeg conversion can be cancelled but not paused. */
        val canPause: Boolean get() = kind != KIND_CONVERT

        @Volatile
        var state = 0 // 0 queued, 1 running, 2 done, 3 failed, 4 cancelled

        @Volatile
        var text = ""

        @Volatile
        var percent = -1

        @Volatile
        var stats = ""

        @Volatile
        var result: Any? = null

        @Volatile
        var error: Throwable? = null
    }

    interface Listener {
        fun onChanged()
        fun onFinished(task: Task)
    }

    const val KIND_CONVERT = "convert"

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val queue = ArrayList<Task>()
    private val pending = ArrayList<Task>()
    private var nextId = 1
    private var worker: Thread? = null
    private var listener: Listener? = null
    private var appCtx: Context? = null
    private var lastNotify = 0L

    /** Must be called on the main thread. Finished tasks that nobody saw are delivered right away. */
    fun setListener(l: Listener?) {
        listener = l
        if (l != null) {
            val toDeliver = synchronized(lock) {
                val copy = ArrayList(pending)
                pending.clear()
                copy
            }
            toDeliver.forEach { l.onFinished(it) }
            l.onChanged()
        }
    }

    fun current(): Task? = synchronized(lock) { queue.firstOrNull() }

    fun queuedCount(): Int = synchronized(lock) { maxOf(0, queue.size - 1) }

    fun enqueue(ctx: Context, title: String, kind: String, meta: Any? = null, work: (Job) -> Any?): Task {
        val app = ctx.applicationContext
        appCtx = app
        val task: Task
        var toStart: Thread? = null
        synchronized(lock) {
            task = Task(nextId++, title, kind, meta, work)
            queue.add(task)
            if (worker == null) {
                val t = createWorker()
                worker = t
                toStart = t
            }
        }
        toStart?.let {
            it.start()
            // Only promote to a foreground service if the job is still running after a moment.
            // Quick jobs (e.g. deleting one file) would otherwise stop the service before it could call
            // startForeground(), which crashes the app.
            main.postDelayed({ startServiceIfBusy(app) }, 800)
        }
        notifyChanged(true)
        return task
    }

    private fun createWorker(): Thread = Thread {
        while (true) {
            val task: Task? = synchronized(lock) {
                val first = queue.firstOrNull()
                if (first == null) worker = null
                first
            }
            if (task == null) break
            runTask(task)
        }
        scheduleServiceStop()
    }

    // touched on the main thread only
    var serviceOn = false
        private set

    private fun startServiceIfBusy(app: Context) {
        val busy = synchronized(lock) { worker != null && queue.isNotEmpty() }
        if (!busy || serviceOn) return
        try {
            ContextCompat.startForegroundService(app, Intent(app, JobService::class.java))
            serviceOn = true
        } catch (e: Exception) {
            // the work still runs, just without the foreground service
        }
    }

    private fun scheduleServiceStop() {
        main.postDelayed({
            val ctx = appCtx
            val idle = synchronized(lock) { queue.isEmpty() && worker == null }
            if (ctx != null && idle && serviceOn) {
                serviceOn = false
                try {
                    ctx.stopService(Intent(ctx, JobService::class.java))
                } catch (e: Exception) {
                }
            }
        }, 1500)
    }

    private fun runTask(task: Task) {
        task.state = 1
        task.job.listener = { text, pct ->
            task.text = text
            task.percent = pct
            task.stats = task.job.stats
            notifyChanged(false)
        }
        notifyChanged(true)
        try {
            task.result = task.work(task.job)
            task.state = 2
        } catch (e: CancelledException) {
            task.error = e
            task.state = 4
        } catch (e: Throwable) {
            task.error = e
            task.state = 3
        }
        synchronized(lock) { queue.remove(task) }
        appCtx?.let { JobNotifier.done(it, task) }
        main.post {
            val l = listener
            if (l != null) {
                l.onFinished(task)
                l.onChanged()
            } else {
                synchronized(lock) { pending.add(task) }
            }
        }
        notifyChanged(true)
    }

    private fun notifyChanged(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotify < 250) return
        lastNotify = now
        main.post {
            listener?.onChanged()
            appCtx?.let { JobNotifier.update(it) }
        }
    }

    fun togglePause() {
        current()?.takeIf { it.canPause }?.job?.let { it.paused = !it.paused }
        notifyChanged(true)
    }

    fun cancelCurrent() {
        current()?.job?.cancelled = true
    }
}
