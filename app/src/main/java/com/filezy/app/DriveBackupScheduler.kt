package com.filezy.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.filezy.app.drive.DriveTokenStore
import kotlin.concurrent.thread
import android.app.job.JobService as AndroidJobService

/**
 * The automatic part. A plain periodic JobScheduler job is NOT reliable for "every hour": Android may postpone it by many
 * hours (Doze, app standby buckets, battery saver, the flex window), so a backup set for every hour could simply never
 * run. So the timing now comes from an AlarmManager alarm that fires at the exact time the backup is due, even in Doze.
 * The alarm starts the backup (or, when the phone is not on the right network / charger, a one-off job that waits for
 * it). The old periodic job stays as a safety net, and the app re-arms everything after a reboot or an update.
 */
object DriveBackupScheduler {

    const val JOB_ID = 7101
    const val ONE_OFF_JOB_ID = 7102
    private const val ALARM_CODE = 7103
    const val ACTION_ALARM = "com.filezy.app.DRIVE_BACKUP_ALARM"

    /** Interval choices (hours); 0 = automatic backup is off. Same order as [INTERVAL_LABELS]. */
    val HOURS = intArrayOf(0, 1, 3, 6, 12, 24, 48, 168)
    val INTERVAL_LABELS = listOf(
        "Off (only when I press Back up now)", "Every hour", "Every 3 hours", "Every 6 hours",
        "Every 12 hours", "Every 24 hours", "Every 2 days", "Every week"
    )

    /** Backups kept per folder (0 = all). Same order as [KEEP_LABELS]. */
    val KEEP = intArrayOf(1, 3, 5, 10, 20, 0)
    val KEEP_LABELS = listOf("Newest 1", "Newest 3", "Newest 5", "Newest 10", "Newest 20", "All (never delete)")

    /** After a failure that may go away by itself (no network...) the next try comes this soon. */
    private const val RETRY_MS = 15 * 60_000L

    fun enabled(ctx: Context): Boolean {
        val p = Prefs(ctx)
        return HOURS[p.drvInterval.coerceIn(0, HOURS.size - 1)] > 0 &&
            p.drvFolderList.isNotEmpty() && DriveTokenStore.signedIn(ctx)
    }

    private fun intervalMs(p: Prefs): Long = HOURS[p.drvInterval.coerceIn(0, HOURS.size - 1)] * 3600_000L

    /** When the next automatic backup is due (ms since 1970), or null when automatic backup is off. */
    fun nextDue(ctx: Context): Long? {
        if (!enabled(ctx)) return null
        return Prefs(ctx).drvNextDue.toLongOrNull()
    }

    /**
     * Makes the alarm and the safety-net job match the settings. [force] = start the countdown again even when nothing
     * changed (a new interval, a new account...).
     */
    fun sync(ctx: Context, force: Boolean = false) {
        val app = ctx.applicationContext
        try {
            val js = app.getSystemService(JobScheduler::class.java)
            val p = Prefs(app)
            if (!enabled(app)) {
                js?.cancel(JOB_ID)
                js?.cancel(ONE_OFF_JOB_ID)
                cancelAlarm(app)
                p.drvNextDue = ""
                return
            }
            val interval = intervalMs(p)
            val now = System.currentTimeMillis()

            // ---- the alarm: the thing that really starts the backup on time
            var due = p.drvNextDue.toLongOrNull()
            if (force || due == null || due - now > interval) due = now + interval
            p.drvNextDue = due.toString()
            // already overdue (the phone was off, the alarm got lost): run very soon
            setAlarm(app, maxOf(due, now + 3_000L))

            // ---- the periodic job: safety net only
            if (js == null) return
            val net = if (p.drvWifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            val old = js.getPendingJob(JOB_ID)
            if (!force && old != null && old.intervalMillis == interval && old.networkType == net &&
                old.isRequireCharging == p.drvCharging
            ) return
            val flex = maxOf(JobInfo.getMinFlexMillis(), interval / 4)
            val job = JobInfo.Builder(JOB_ID, ComponentName(app, DriveBackupJobService::class.java))
                .setPeriodic(interval, flex)
                .setRequiredNetworkType(net)
                .setRequiresCharging(p.drvCharging)
                .setPersisted(true)
                .build()
            js.schedule(job)
        } catch (e: Exception) {
            // the system refused something (rare); the manual button still works
        }
    }

    /** A backup has just ended: the next one is one interval from now (or soon, when it failed for a temporary reason). */
    fun afterRun(ctx: Context, retrySoon: Boolean) {
        val app = ctx.applicationContext
        try {
            if (!enabled(app)) return
            val p = Prefs(app)
            arm(app, System.currentTimeMillis() + if (retrySoon) RETRY_MS else intervalMs(p))
        } catch (e: Exception) {
            // ignore
        }
    }

    /** Called by the alarm. Sets the next alarm FIRST so the chain never breaks, then starts the backup. */
    fun onAlarm(ctx: Context) {
        val app = ctx.applicationContext
        if (!enabled(app)) return
        arm(app, System.currentTimeMillis() + intervalMs(Prefs(app)))
        runNow(app)
    }

    /**
     * Job service guard: the periodic safety-net job may be started by the system up to a quarter of an interval BEFORE the
     * backup is due (its flex window), so it must never back up early. It only runs when the alarm is clearly late: the
     * stored due time passed a few minutes ago and no backup has happened since.
     */
    fun dueForSafetyNet(ctx: Context): Boolean {
        val p = Prefs(ctx)
        val due = p.drvNextDue.toLongOrNull() ?: return true
        val grace = minOf(5 * 60_000L, intervalMs(p) / 10)
        return System.currentTimeMillis() >= due + grace
    }

    /** True when the phone is in the state the user asked for (Wi-Fi only / charging). */
    fun conditionsMet(app: Context): Boolean {
        val p = Prefs(app)
        return try {
            val cm = app.getSystemService(ConnectivityManager::class.java) ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
            if (p.drvWifiOnly && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return false
            if (p.drvCharging) {
                val bm = app.getSystemService(BatteryManager::class.java)
                if (bm != null && !bm.isCharging) return false
            }
            true
        } catch (e: Exception) {
            true
        }
    }

    private fun runNow(app: Context) {
        if (DriveBackupRunner.running) return
        if (conditionsMet(app)) {
            try {
                ContextCompat.startForegroundService(
                    app, Intent(app, DriveBackupService::class.java).setAction(DriveBackupService.ACTION_RUN)
                )
                return
            } catch (e: Exception) {
                // Android does not allow a foreground service from the background here: use a job instead
            }
        }
        scheduleOneOff(app)
    }

    /** A one-off job that waits for the right network / charger and then backs up. */
    private fun scheduleOneOff(app: Context) {
        try {
            val js = app.getSystemService(JobScheduler::class.java) ?: return
            val p = Prefs(app)
            val net = if (p.drvWifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            js.schedule(
                JobInfo.Builder(ONE_OFF_JOB_ID, ComponentName(app, DriveBackupJobService::class.java))
                    .setRequiredNetworkType(net)
                    .setRequiresCharging(p.drvCharging)
                    .setPersisted(true)
                    .build()
            )
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun arm(app: Context, at: Long) {
        Prefs(app).drvNextDue = at.toString()
        setAlarm(app, at)
    }

    private fun alarmIntent(app: Context): PendingIntent = PendingIntent.getBroadcast(
        app, ALARM_CODE,
        Intent(app, DriveBackupAlarmReceiver::class.java).setAction(ACTION_ALARM),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun setAlarm(app: Context, at: Long) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmIntent(app)
        try {
            val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: SecurityException) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } catch (e2: Exception) {
                // ignore: the safety-net job still exists
            }
        }
    }

    private fun cancelAlarm(app: Context) {
        try {
            app.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(app))
        } catch (e: Exception) {
            // ignore
        }
    }

    /** True while a job or an alarm is waiting. */
    fun scheduled(ctx: Context): Boolean = try {
        val app = ctx.applicationContext
        app.getSystemService(JobScheduler::class.java)?.getPendingJob(JOB_ID) != null || nextDue(app) != null
    } catch (e: Exception) {
        false
    }
}

/** The alarm that says "a backup is due now". */
class DriveBackupAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DriveBackupScheduler.onAlarm(context)
    }
}

/** Alarms are forgotten when the phone restarts or the app is updated: set them up again. */
class DriveBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                DriveBackupScheduler.sync(context)
                FolderWatch.sync(context)
                AutomationScheduler.sync(context)
                if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) UpdateWatch.clear(context)
                UpdateWatch.sync(context)
                UpdateWatch.checkSoon(context)
            }
        }
    }
}

class DriveBackupJobService : AndroidJobService() {

    @Volatile
    private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val app = applicationContext
        // the periodic job is only a safety net: nothing to do when the alarm already backed up recently
        if (params.jobId == DriveBackupScheduler.JOB_ID && !DriveBackupScheduler.dueForSafetyNet(app)) return false
        thread {
            val r = DriveBackupRunner.runScheduled(app) { stopped }
            if (!stopped) jobFinished(params, r == DriveBackupRunner.RETRY)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        // the system wants the job to end (time limit, no network any more): stop at once, keep the unfinished upload
        stopped = true
        DriveBackupRunner.stopForSystem()
        return true
    }
}
