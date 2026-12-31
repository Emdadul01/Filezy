package com.filezy.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.filezy.app.drive.BackupEngine
import com.filezy.app.drive.BackupSettings
import com.filezy.app.drive.Ctl
import com.filezy.app.drive.DriveApi
import com.filezy.app.drive.DriveCancelled
import com.filezy.app.drive.DriveException
import com.filezy.app.drive.DriveSignInNeeded
import com.filezy.app.drive.DriveTokenStore
import com.filezy.app.drive.FolderResult
import com.filezy.app.drive.GoogleAuth
import com.filezy.app.drive.RemoteBackup
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Runs one Google Drive backup or restore at a time on its own thread, for the "Back up now" button, for a restore, and for
 * the scheduled job. Manual runs live in a foreground service ([DriveBackupService]) so they go on when the screen is
 * off; [DriveBackupActivity] only shows what happens here.
 */
object DriveBackupRunner {

    const val KIND_BACKUP = 0
    const val KIND_RESTORE = 1

    /** Results of [runScheduled] for the job scheduler. */
    const val DONE = 0
    const val RETRY = 1
    const val BUSY = 2

    class Outcome(
        val kind: Int,
        val title: String,
        val message: String,
        val ok: Boolean,
        val cancelled: Boolean,
        val signInNeeded: Boolean,
        val retry: Boolean,
        /** Finished, but something could not be backed up: said even when success messages are switched off. */
        val partial: Boolean = false
    )

    interface Listener {
        fun onProgress()
        fun onFinished(outcome: Outcome)
    }

    private val main = Handler(Looper.getMainLooper())
    private val gate = AtomicBoolean(false)

    @Volatile
    var running = false
        private set

    @Volatile
    var kind = KIND_BACKUP
        private set

    @Volatile
    var title = ""
        private set

    @Volatile
    var text = ""
        private set

    @Volatile
    var done = 0L
        private set

    @Volatile
    var total = -1L
        private set

    @Volatile
    private var ctl: Ctl? = null
    private var listener: Listener? = null
    private var pendingOutcome: Outcome? = null
    private var lastNotify = 0L

    /** Main thread only. A result that arrived while nobody was listening is delivered right away. */
    fun setListener(l: Listener?) {
        listener = l
        if (l != null) {
            val o = pendingOutcome
            if (o != null) {
                pendingOutcome = null
                l.onFinished(o)
            } else if (running) {
                l.onProgress()
            }
        }
    }

    /** The user pressed Cancel: stop, and throw away the half-finished upload. */
    fun cancel() {
        ctl?.let {
            it.discard = true
            it.cancelled = true
        }
    }

    /** The system ends the scheduled job: stop but keep the half-finished upload so the next run continues it. */
    fun stopForSystem() {
        ctl?.cancelled = true
    }

    // ------------------------------------------------------------------ entry points

    /** Main thread. [only] = back up just this folder. Returns false when something is already running. */
    fun startBackup(ctx: Context, only: File?): Boolean {
        val app = ctx.applicationContext
        if (!gate.compareAndSet(false, true)) return false
        val c = begin(KIND_BACKUP, app.getString(R.string.drv_backup_running))
        startService(app)
        thread {
            finish(app, guarded(KIND_BACKUP, c) { runBackup(app, only, c) }, false)
        }
        return true
    }

    /** Main thread. */
    fun startRestore(ctx: Context, b: RemoteBackup, dest: File, overwrite: Boolean): Boolean {
        val app = ctx.applicationContext
        if (!gate.compareAndSet(false, true)) return false
        val c = begin(KIND_RESTORE, app.getString(R.string.drv_restore_running))
        startService(app)
        thread {
            finish(app, guarded(KIND_RESTORE, c) { runRestore(app, b, dest, overwrite, c) }, false)
        }
        return true
    }

    /** Called on a worker thread by the job service. Blocks until the backup is over. */
    fun runScheduled(ctx: Context, isStopped: () -> Boolean = { false }): Int {
        val app = ctx.applicationContext
        if (!gate.compareAndSet(false, true)) return BUSY
        val c = begin(KIND_BACKUP, app.getString(R.string.drv_backup_running))
        if (isStopped()) c.cancelled = true   // the system stopped the job before the work had started
        startService(app)
        val o = guarded(KIND_BACKUP, c) { runBackup(app, null, c) }
        finish(app, o, true)
        return if (o.retry) RETRY else DONE
    }

    /** Like [runScheduled] but for one folder only (the "back up when this folder changes" check). Worker thread. */
    fun runScheduledFolder(ctx: Context, only: File, isStopped: () -> Boolean = { false }): Int {
        val app = ctx.applicationContext
        if (!gate.compareAndSet(false, true)) return BUSY
        val c = begin(KIND_BACKUP, app.getString(R.string.drv_backup_running))
        if (isStopped()) c.cancelled = true
        startService(app)
        val o = guarded(KIND_BACKUP, c) { runBackup(app, only, c) }
        finish(app, o, true)
        return if (o.retry) RETRY else DONE
    }

    /** Whatever goes wrong inside the work (even an Error), the result is reported and the lock is released by finish(). */
    private fun guarded(k: Int, c: Ctl, work: () -> Outcome): Outcome = try {
        work()
    } catch (t: Throwable) {
        Outcome(k, title, t.message ?: t.javaClass.simpleName, false, c.cancelled, false, false)
    }

    // ------------------------------------------------------------------ work

    private fun begin(k: Int, t: String): Ctl {
        val c = Ctl()
        ctl = c
        kind = k
        title = t
        text = ""
        done = 0
        total = -1
        pendingOutcome = null
        running = true
        return c
    }

    private fun startService(app: Context) {
        try {
            ContextCompat.startForegroundService(app, Intent(app, DriveBackupService::class.java))
        } catch (e: Exception) {
            // not allowed from the background on this Android version: the work still runs without the service
        }
    }

    private fun finish(app: Context, o: Outcome, scheduled: Boolean) {
        try {
            running = false
            ctl = null
            try {
                app.stopService(Intent(app, DriveBackupService::class.java))
            } catch (e: Exception) {
                // already stopped
            }
            val prefs = Prefs(app)
            if (o.kind == KIND_BACKUP && !(o.cancelled && o.retry)) {
                prefs.drvLastTime = System.currentTimeMillis().toString()
                prefs.drvLastText = if (o.ok) o.message else if (o.cancelled) app.getString(R.string.cancelled) else app.getString(R.string.task_failed) + ": " + o.message
            }
            // the next automatic backup is one interval after this one (sooner after a temporary failure)
            if (o.kind == KIND_BACKUP) DriveBackupScheduler.afterRun(app, o.retry)
            DriveBackupNotifier.done(app, o, scheduled, prefs.drvNotify)
            main.post {
                val l = listener
                if (l != null) l.onFinished(o) else if (!scheduled) pendingOutcome = o
            }
        } finally {
            gate.set(false)
        }
    }

    private fun progress(app: Context, t: String, d: Long, n: Long) {
        text = t
        done = d
        total = n
        val now = System.currentTimeMillis()
        if (now - lastNotify < 500) return
        lastNotify = now
        DriveBackupNotifier.update(app)
        main.post { listener?.onProgress() }
    }

    private fun errorOutcome(app: Context, k: Int, c: Ctl, e: Exception): Outcome {
        val t = title
        return when (e) {
            is DriveCancelled -> Outcome(k, t, "", false, true, false, !c.discard)
            is DriveSignInNeeded -> Outcome(k, t, e.message ?: "", false, false, true, false)
            is DriveException -> Outcome(
                k, t, e.message ?: "", false, false, false,
                // only problems that may go away by themselves are tried again by the scheduler
                (e.status == 0 && (e.message ?: "").startsWith("Network")) || e.status == 429 || e.status >= 500
            )
            else -> Outcome(k, t, e.message ?: e.javaClass.simpleName, false, false, false, false)
        }
    }

    private fun makeApi(app: Context, c: Ctl): DriveApi {
        val prefs = Prefs(app)
        val clientId = prefs.drvClientId.ifEmpty { GoogleAuth.DEFAULT_CLIENT_ID }
        if (clientId.isEmpty() || !DriveTokenStore.signedIn(app)) throw DriveSignInNeeded(app.getString(R.string.drv_sign_in_first))
        return DriveApi(app, clientId) { c.cancelled }
    }

    private fun runBackup(app: Context, only: File?, c: Ctl): Outcome {
        val prefs = Prefs(app)
        return try {
            val api = makeApi(app, c)
            val folders = if (only != null) listOf(only) else prefs.drvFolderList
            if (folders.isEmpty()) throw DriveException(app.getString(R.string.drv_no_folders))
            progress(app, app.getString(R.string.drv_checking), 0, -1)
            val rootId = api.rootFolder(prefs.drvRootId)
            prefs.drvRootId = rootId
            val keep = DriveBackupScheduler.KEEP[prefs.drvKeep.coerceIn(0, DriveBackupScheduler.KEEP.size - 1)]
            val results = BackupEngine.backup(
                app, api, BackupSettings(
                    folders, keep, prefs.drvSkipUnchanged, rootId,
                    prefs.drvFolderList.map { BackupEngine.sourceKey(it) }.toSet()
                ), c
            ) { t, d, n -> progress(app, t, d, n) }
            val ok = results.none { it.status == FolderResult.FAILED }
            Outcome(
                KIND_BACKUP, title, summarize(app, results), ok, false, false,
                !ok && results.any { it.message.startsWith("Network") }, results.any { it.skipped > 0 }
            )
        } catch (e: Exception) {
            errorOutcome(app, KIND_BACKUP, c, e)
        }
    }

    private fun summarize(app: Context, rs: List<FolderResult>): String {
        val ok = rs.filter { it.status == FolderResult.OK }
        val same = rs.count { it.status == FolderResult.UNCHANGED }
        val empty = rs.count { it.status == FolderResult.EMPTY }
        val bad = rs.filter { it.status == FolderResult.FAILED }
        val parts = ArrayList<String>()
        // first, so the one-line notification shows it
        for (r in rs.filter { it.skipped > 0 }) {
            val id = if (r.status == FolderResult.UNCHANGED) R.string.drv_sum_still_skipped else R.string.drv_sum_skipped
            parts.add(app.getString(id, r.dir.name, r.skipped))
        }
        if (ok.isNotEmpty()) {
            parts.add(app.getString(R.string.drv_sum_done, ok.size, Formatter.formatShortFileSize(app, ok.sumOf { it.bytes })))
        }
        if (same > 0) parts.add(app.getString(R.string.drv_sum_same, same))
        if (empty > 0) parts.add(app.getString(R.string.drv_sum_empty, empty))
        for (b in bad) parts.add(b.dir.name + ": " + b.message)
        return parts.joinToString("\n").ifEmpty { app.getString(R.string.drv_sum_nothing) }
    }

    private fun runRestore(app: Context, b: RemoteBackup, dest: File, overwrite: Boolean, c: Ctl): Outcome {
        return try {
            val api = makeApi(app, c)
            val r = BackupEngine.restore(api, b, dest, overwrite, c) { t, d, n -> progress(app, t, d, n) }
            var msg = app.getString(R.string.drv_restored, r.files, Formatter.formatShortFileSize(app, r.bytes), dest.absolutePath)
            if (r.skipped > 0) msg += "\n" + app.getString(R.string.drv_restored_skipped, r.skipped)
            Outcome(KIND_RESTORE, title, msg, true, false, false, false)
        } catch (e: Exception) {
            errorOutcome(app, KIND_RESTORE, c, e)
        }
    }
}

object DriveBackupNotifier {
    private const val CHANNEL = "filezy_drive"
    const val ID = 4347
    private const val DONE_ID = 4348

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, ctx.getString(R.string.drv_title), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun openScreen(ctx: Context): PendingIntent {
        val intent = Intent(ctx, DriveBackupActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(ctx, 3, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun build(ctx: Context): Notification {
        ensureChannel(ctx)
        val cancel = PendingIntent.getBroadcast(
            ctx, 4, Intent(ctx, JobActionReceiver::class.java).setAction(JobActionReceiver.ACTION_DRIVE_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(DriveBackupRunner.title.ifEmpty { ctx.getString(R.string.drv_title) })
            .setContentText(DriveBackupRunner.text)
            .setContentIntent(openScreen(ctx))
            .addAction(0, ctx.getString(R.string.cancel), cancel)
        val total = DriveBackupRunner.total
        if (total > 0) {
            // the notification bar takes Int values: scale big sizes down
            val shift = if (total > Int.MAX_VALUE) 10 else 0
            b.setProgress((total shr shift).toInt(), (DriveBackupRunner.done shr shift).toInt(), false)
        } else {
            b.setProgress(0, 0, true)
        }
        return b.build()
    }

    @SuppressLint("MissingPermission")
    fun update(ctx: Context) {
        try {
            if (DriveBackupRunner.running) NotificationManagerCompat.from(ctx).notify(ID, build(ctx))
        } catch (e: Exception) {
            // notifications are optional
        }
    }

    @SuppressLint("MissingPermission")
    fun done(ctx: Context, o: DriveBackupRunner.Outcome, scheduled: Boolean, notifyOnSuccess: Boolean) {
        try {
            NotificationManagerCompat.from(ctx).cancel(ID)
            // a quiet success of a scheduled run, or a cancel, needs no message
            if (o.cancelled || (scheduled && o.ok && !o.partial && !notifyOnSuccess)) return
            ensureChannel(ctx)
            val head = when {
                o.signInNeeded -> ctx.getString(R.string.drv_notif_signin)
                o.ok && o.partial -> ctx.getString(R.string.drv_notif_partial)
                o.ok -> ctx.getString(if (o.kind == DriveBackupRunner.KIND_RESTORE) R.string.drv_notif_restored else R.string.drv_notif_done)
                else -> ctx.getString(R.string.task_failed)
            }
            val text = if (o.message.isEmpty()) head else o.message
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(head)
                .setContentText(text.lineSequence().firstOrNull() ?: text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openScreen(ctx))
                .build()
            NotificationManagerCompat.from(ctx).notify(DONE_ID, n)
        } catch (e: Exception) {
            // notifications are optional
        }
    }
}
