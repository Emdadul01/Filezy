package com.filezy.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object JobNotifier {
    private const val CHANNEL = "filezy_jobs"
    const val ID = 4242

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, ctx.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun openApp(ctx: Context): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun actionIntent(ctx: Context, action: String): PendingIntent {
        val intent = Intent(ctx, JobActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            ctx, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    fun build(ctx: Context): Notification {
        ensureChannel(ctx)
        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx))
        val t = JobQueue.current()
        if (t == null) {
            b.setContentTitle(ctx.getString(R.string.app_name)).setContentText(ctx.getString(R.string.notif_working))
        } else {
            val paused = t.job.paused
            b.setContentTitle(if (paused) t.title + " (" + ctx.getString(R.string.paused) + ")" else t.title)
            b.setContentText(t.stats.ifEmpty { t.text })
            if (t.stats.isNotEmpty()) b.setStyle(NotificationCompat.BigTextStyle().bigText(t.text + "\n" + t.stats))
            if (t.percent >= 0) b.setProgress(100, t.percent, false) else b.setProgress(0, 0, !paused)
            if (t.canPause) {
                b.addAction(
                    0,
                    ctx.getString(if (paused) R.string.resume else R.string.pause),
                    actionIntent(ctx, JobActionReceiver.ACTION_TOGGLE)
                )
            }
            b.addAction(0, ctx.getString(R.string.cancel), actionIntent(ctx, JobActionReceiver.ACTION_CANCEL))
            val queued = JobQueue.queuedCount()
            if (queued > 0) b.setSubText("+$queued")
        }
        return b.build()
    }

    @SuppressLint("MissingPermission")
    fun update(ctx: Context) {
        try {
            val nm = NotificationManagerCompat.from(ctx)
            if (JobQueue.current() == null || !JobQueue.serviceOn) {
                // no running job / no foreground service: make sure no stale "ongoing" notification stays
                nm.cancel(ID)
                return
            }
            nm.notify(ID, build(ctx))
        } catch (e: Exception) {
            // notifications are optional
        }
    }

    @SuppressLint("MissingPermission")
    fun done(ctx: Context, task: JobQueue.Task) {
        if (task.state == 4) return
        ensureChannel(ctx)
        val failed = task.state == 3
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(task.title)
            .setContentText(
                if (failed) ctx.getString(R.string.task_failed) + ": " + (task.error?.message ?: "") else ctx.getString(R.string.task_done)
            )
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(5000 + task.id, n)
        } catch (e: Exception) {
            // notifications are optional
        }
    }
}
