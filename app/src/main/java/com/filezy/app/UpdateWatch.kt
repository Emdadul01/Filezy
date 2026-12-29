package com.filezy.app

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlin.concurrent.thread

/** Looks for a new version in the background (every 6 hours and after a restart) and posts a notification. */
object UpdateWatch {
    private const val JOB_ID = 7301
    private const val SOON_JOB_ID = 7302
    private const val NOTIF_ID = 4350
    private const val CHANNEL = "filezy_update"
    private const val PERIOD_MS = 6L * 60 * 60 * 1000

    /** Schedules the periodic check, or removes it when automatic checks are off. */
    fun sync(ctx: Context) {
        try {
            val app = ctx.applicationContext
            val js = app.getSystemService(JobScheduler::class.java) ?: return
            if (!Prefs(app).updateAuto) {
                js.cancel(JOB_ID)
                js.cancel(SOON_JOB_ID)
            } else if (js.getPendingJob(JOB_ID) == null) {
                js.schedule(job(app, JOB_ID).setPeriodic(PERIOD_MS).setPersisted(true).build())
            }
        } catch (e: Exception) {
            // scheduling must never crash the app
        }
    }

    /** One extra check about a minute from now (after a restart or an update). */
    fun checkSoon(ctx: Context) {
        try {
            val app = ctx.applicationContext
            if (!Prefs(app).updateAuto) return
            app.getSystemService(JobScheduler::class.java)
                ?.schedule(job(app, SOON_JOB_ID).setMinimumLatency(60_000L).build())
        } catch (e: Exception) {
        }
    }

    private fun job(app: Context, id: Int) =
        JobInfo.Builder(id, ComponentName(app, UpdateJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)

    fun clear(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
    }

    /** Blocking. True = try this one-off check again later. */
    fun run(ctx: Context, jobId: Int): Boolean {
        val prefs = Prefs(ctx)
        if (!prefs.updateAuto) return false
        // updateLastCheck stays untouched, so opening the app still shows the update box
        val r = Updater.lookup(ctx, prefs.updateChannel)
        if (r.error != null) return jobId == SOON_JOB_ID
        val u = r.update ?: return false
        val key = "${u.channel}:${u.version}:${u.build}"
        if (key != prefs.updateNotified && show(ctx, u)) prefs.updateNotified = key
        return false
    }

    private fun show(ctx: Context, u: Updater.Update): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Filezy updates", NotificationManager.IMPORTANCE_DEFAULT))
        if (!nm.areNotificationsEnabled() ||
            nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
        ) return false
        val open = Intent(ctx, SettingsPageActivity::class.java)
            .putExtra(SettingsPageActivity.EXTRA_PAGE, "updates")
            .putExtra(SettingsPageActivity.EXTRA_CHECK, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(
            ctx, NOTIF_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Filezy update available")
            .setContentText("Version ${u.version} is ready. Tap to download.")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_ID, n)
        return true
    }

    /** Android 13+: ask once for the notification permission. */
    fun askPermission(a: Activity, prefs: Prefs) {
        if (Build.VERSION.SDK_INT < 33 || !prefs.updateAuto || prefs.updateAskedNotif) return
        if (a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        prefs.updateAskedNotif = true
        a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 31)
    }
}

class UpdateJobService : android.app.job.JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext
        thread { jobFinished(params, UpdateWatch.run(app, params.jobId)) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
