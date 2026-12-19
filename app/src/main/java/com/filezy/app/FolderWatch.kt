package com.filezy.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.filezy.app.drive.DriveTokenStore
import java.io.File
import kotlin.concurrent.thread
import android.app.job.JobService as AndroidJobService

/**
 * "Back up this folder when something in it changes" (Google Drive backup). A folder with this switch on is watched:
 * a new, changed, moved or deleted file or folder anywhere inside starts a backup of that folder a little later (after
 * things have been quiet for a minute and a half, so a copy of 500 files makes one backup, not 500).
 *
 * Two parts work together: a small foreground service that listens to the file system (instant, while it runs), and a job
 * that checks every ~15 minutes whether a watched folder changed (catches everything the service missed, for example after
 * a reboot or when the system stopped the service).
 */
object FolderWatch {

    const val POLL_JOB_ID = 7202
    const val QUIET_MS = 90_000L
    const val MIN_GAP_MS = 5 * 60_000L

    /** Watched folders that are still in the backup list. */
    fun watched(ctx: Context): List<File> {
        val p = Prefs(ctx)
        val inList = p.drvFolderList.map { it.absolutePath }.toSet()
        return p.drvWatchList.filter { it.absolutePath in inList }
    }

    fun isWatched(ctx: Context, f: File): Boolean = Prefs(ctx).drvWatchList.any { it.absolutePath == f.absolutePath }

    fun setWatched(ctx: Context, f: File, on: Boolean) {
        val p = Prefs(ctx)
        val rest = p.drvWatchList.map { it.absolutePath }.filter { it != f.absolutePath }
        p.drvWatch = (if (on) rest + f.absolutePath else rest).joinToString("\n")
        if (on) {
            val dir = f
            val app = ctx.applicationContext
            // the state right now is the starting point: only later changes count
            thread { writeSig(app, dir, signature(dir)) }
        } else {
            writeSig(ctx, f, null)
        }
        sync(ctx)
    }

    /** Makes the service and the checking job match the settings. Safe to call at any time. */
    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        val list = watched(app)
        val on = list.isNotEmpty() && DriveTokenStore.signedIn(app)
        try {
            val js = app.getSystemService(JobScheduler::class.java)
            if (on) {
                if (js != null && js.getPendingJob(POLL_JOB_ID) == null) {
                    js.schedule(
                        JobInfo.Builder(POLL_JOB_ID, ComponentName(app, FolderWatchJobService::class.java))
                            .setPeriodic(maxOf(15 * 60_000L, JobInfo.getMinPeriodMillis()))
                            .setPersisted(true)
                            .build()
                    )
                }
            } else {
                js?.cancel(POLL_JOB_ID)
            }
        } catch (e: Exception) {
            // the service below still works while the app is open
        }
        try {
            if (on) {
                ContextCompat.startForegroundService(app, Intent(app, FolderWatchService::class.java))
            } else {
                app.stopService(Intent(app, FolderWatchService::class.java))
            }
        } catch (e: Exception) {
            // not allowed to start from the background right now: the job covers it
        }
    }

    // ------------------------------------------------------------------ "did anything change?"

    /** One short text that changes when a file or folder is added, removed, renamed or changed anywhere inside [dir]. */
    fun signature(dir: File, budgetMs: Long = 25_000L): String {
        val end = System.currentTimeMillis() + budgetMs
        var count = 0L
        var size = 0L
        var newest = 0L
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            if (System.currentTimeMillis() > end) break
            val d = stack.removeLast()
            newest = maxOf(newest, d.lastModified())
            val kids = d.listFiles() ?: continue
            for (k in kids) {
                count++
                if (k.isDirectory) {
                    if (!FileOps.isLink(k)) stack.add(k)
                } else {
                    size += k.length()
                    newest = maxOf(newest, k.lastModified())
                }
            }
        }
        return "$count:$size:$newest"
    }

    private fun readMap(raw: String): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        for (line in raw.lines()) {
            val i = line.indexOf('\t')
            if (i > 0) m[line.substring(0, i)] = line.substring(i + 1)
        }
        return m
    }

    private fun writeMap(m: Map<String, String>): String = m.entries.joinToString("\n") { it.key + "\t" + it.value }

    @Synchronized
    private fun writeSig(ctx: Context, f: File, sig: String?) {
        val p = Prefs(ctx)
        val m = readMap(p.drvWatchSigs)
        if (sig == null) m.remove(f.absolutePath) else m[f.absolutePath] = sig
        p.drvWatchSigs = writeMap(m)
    }

    fun changedSinceBackup(ctx: Context, f: File): Boolean {
        val old = readMap(Prefs(ctx).drvWatchSigs)[f.absolutePath] ?: return false
        return signature(f) != old
    }

    fun lastBackupAt(ctx: Context, f: File): Long =
        readMap(Prefs(ctx).drvWatchLast)[f.absolutePath]?.toLongOrNull() ?: 0L

    /** Call after a change-triggered backup was started: remembers the state and the time. */
    @Synchronized
    fun markBacked(ctx: Context, f: File) {
        val p = Prefs(ctx)
        val last = readMap(p.drvWatchLast)
        last[f.absolutePath] = System.currentTimeMillis().toString()
        p.drvWatchLast = writeMap(last)
        writeSig(ctx, f, signature(f))
    }

    /** Wi-Fi only / charging, as chosen for the normal automatic backup. */
    fun allowedNow(ctx: Context): Boolean = DriveBackupScheduler.conditionsMet(ctx.applicationContext)
}

/** Listens to the file system in every watched folder (including the folders inside) and starts the backup when it is quiet again. */
class FolderWatchService : Service() {

    companion object {
        private const val CHANNEL = "filezy_watch"
        private const val ID = 4352
        private const val MAX_WATCHES = 3500
        private const val MASK = FileObserver.CREATE or FileObserver.DELETE or FileObserver.CLOSE_WRITE or
            FileObserver.MOVED_FROM or FileObserver.MOVED_TO or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF
    }

    private val handler = Handler(Looper.getMainLooper())
    private val observers = HashMap<String, FileObserver>()
    private val dirty = HashMap<String, Long>()            // watched folder -> time of its last change
    private var roots: List<File> = emptyList()
    private val check = Runnable { flush() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!goForeground(0)) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        rebuild()
        if (roots.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground(roots.size)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(check)
        stopAll()
        super.onDestroy()
    }

    private fun goForeground(n: Int): Boolean = try {
        ServiceCompat.startForeground(this, ID, notification(n), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        true
    } catch (e: Exception) {
        false
    }

    private fun notification(n: Int): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.watch_channel), NotificationManager.IMPORTANCE_LOW))
            }
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, DriveBackupActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.watch_notif_title))
            .setContentText(getString(R.string.watch_notif_text, n))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    // ------------------------------------------------------------------ observers

    private fun stopAll() {
        for (o in observers.values) {
            try {
                o.stopWatching()
            } catch (e: Exception) {
                // ignore
            }
        }
        observers.clear()
    }

    private fun rebuild() {
        stopAll()
        roots = FolderWatch.watched(this).filter { it.isDirectory }
        for (r in roots) addTree(r, r)
    }

    private fun addTree(root: File, dir: File) {
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            val d = stack.removeLast()
            if (!addOne(root, d)) return
            val kids = d.listFiles() ?: continue
            for (k in kids) if (k.isDirectory && !FileOps.isLink(k)) stack.add(k)
        }
    }

    @Suppress("DEPRECATION")
    private fun addOne(root: File, dir: File): Boolean {
        val path = dir.absolutePath
        if (observers.containsKey(path)) return true
        if (observers.size >= MAX_WATCHES) return false     // too many: the 15 minute check covers the rest
        val o = object : FileObserver(path, MASK) {
            override fun onEvent(event: Int, name: String?) {
                val e = event and FileObserver.ALL_EVENTS
                if (e == 0) return
                if (e and (FileObserver.DELETE_SELF or FileObserver.MOVE_SELF) != 0) {
                    handler.post {
                        observers.remove(path)?.stopWatching()
                    }
                } else if (name != null && (e and (FileObserver.CREATE or FileObserver.MOVED_TO)) != 0) {
                    val child = File(path, name)
                    if (child.isDirectory) handler.post { addTree(root, child) }
                }
                handler.post { changed(root) }
            }
        }
        o.startWatching()
        observers[path] = o
        return true
    }

    // ------------------------------------------------------------------ after the quiet time

    private fun changed(root: File) {
        dirty[root.absolutePath] = System.currentTimeMillis()
        handler.removeCallbacks(check)
        handler.postDelayed(check, FolderWatch.QUIET_MS)
    }

    private fun flush() {
        val now = System.currentTimeMillis()
        var again = Long.MAX_VALUE
        val it = dirty.entries.iterator()
        while (it.hasNext()) {
            val en = it.next()
            val root = File(en.key)
            val quiet = en.value + FolderWatch.QUIET_MS - now
            if (quiet > 0) {
                again = minOf(again, quiet)
                continue
            }
            if (!DriveTokenStore.signedIn(this) || !FolderWatch.isWatched(this, root)) {
                it.remove()
                continue
            }
            val gap = FolderWatch.lastBackupAt(this, root) + FolderWatch.MIN_GAP_MS - now
            when {
                DriveBackupRunner.running -> again = minOf(again, 60_000L)
                !FolderWatch.allowedNow(this) -> again = minOf(again, 5 * 60_000L)
                gap > 0 -> again = minOf(again, gap)
                else -> {
                    if (DriveBackupRunner.startBackup(this, root)) {
                        it.remove()
                        val app = applicationContext
                        thread { FolderWatch.markBacked(app, root) }
                    } else {
                        again = minOf(again, 60_000L)
                    }
                }
            }
        }
        if (dirty.isNotEmpty() && again != Long.MAX_VALUE) {
            handler.removeCallbacks(check)
            handler.postDelayed(check, again.coerceAtLeast(5_000L))
        }
    }
}

/** Every ~15 minutes: back up the watched folders that changed while the live watching was not running. */
class FolderWatchJobService : AndroidJobService() {

    @Volatile
    private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val app = applicationContext
        thread {
            var retry = false
            try {
                if (DriveTokenStore.signedIn(app) && FolderWatch.allowedNow(app)) {
                    for (f in FolderWatch.watched(app)) {
                        if (stopped) break
                        if (!f.isDirectory) continue
                        if (System.currentTimeMillis() - FolderWatch.lastBackupAt(app, f) < FolderWatch.MIN_GAP_MS) continue
                        if (!FolderWatch.changedSinceBackup(app, f)) continue
                        when (DriveBackupRunner.runScheduledFolder(app, f) { stopped }) {
                            DriveBackupRunner.DONE -> FolderWatch.markBacked(app, f)
                            DriveBackupRunner.RETRY -> retry = true
                            else -> {
                                // busy with another backup: the next check tries again
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // next check
            }
            if (!stopped) jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return true
    }
}
