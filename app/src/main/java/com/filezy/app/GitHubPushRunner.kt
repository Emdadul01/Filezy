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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.filezy.app.github.GhCancelled
import com.filezy.app.github.GitHubApi
import com.filezy.app.github.PushMode
import com.filezy.app.github.PushPlan
import com.filezy.app.github.PushResult
import com.filezy.app.github.PushStore
import com.filezy.app.github.Pusher
import kotlin.concurrent.thread

/**
 * Runs a GitHub push on its own thread inside a foreground service ([GitHubPushService]), so it keeps going when the
 * screen is closed or the app is left. [GitHubPushActivity] only shows what happens here.
 */
object GitHubPushRunner {

    class Outcome(
        val repoFull: String,
        val branch: String,
        val result: PushResult?,
        val error: Exception?,
        val cancelled: Boolean
    )

    interface Listener {
        fun onProgress()
        fun onFinished(outcome: Outcome)
    }

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    var running = false
        private set

    @Volatile
    var title = ""
        private set

    @Volatile
    var text = ""
        private set

    @Volatile
    var done = 0
        private set

    @Volatile
    var total = 0
        private set

    @Volatile
    private var cancelFlag = false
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

    fun cancel() {
        cancelFlag = true
    }

    /** Main thread only. */
    fun start(ctx: Context, token: String, plan: PushPlan, message: String) {
        if (running) return
        val app = ctx.applicationContext
        running = true
        cancelFlag = false
        pendingOutcome = null
        title = plan.repo.fullName
        text = ""
        done = 0
        total = 0
        try {
            ContextCompat.startForegroundService(app, Intent(app, GitHubPushService::class.java))
        } catch (e: Exception) {
            // without the service the push still runs while the app stays open
        }
        thread {
            val outcome: Outcome = try {
                val api = GitHubApi(token, isCancelled = { cancelFlag })
                val r = Pusher(api) { cancelFlag }.execute(plan, message) { t, d, n -> progress(app, t, d, n) }
                remember(app, plan, r)
                Outcome(plan.repo.fullName, plan.branch, r, null, false)
            } catch (e: GhCancelled) {
                Outcome(plan.repo.fullName, plan.branch, null, null, true)
            } catch (e: Exception) {
                Outcome(plan.repo.fullName, plan.branch, null, e, false)
            }
            running = false
            try {
                app.stopService(Intent(app, GitHubPushService::class.java))
            } catch (e: Exception) {
                // already stopped
            }
            GitHubPushNotifier.done(app, outcome)
            main.post {
                val l = listener
                if (l != null) l.onFinished(outcome) else pendingOutcome = outcome
            }
        }
    }

    /** Writes the push into the history and remembers which folder belongs to this repository. Never fails the push. */
    private fun remember(app: Context, plan: PushPlan, r: PushResult) {
        try {
            val now = System.currentTimeMillis()
            PushStore.addHistory(
                app,
                PushStore.Entry(now, plan.repo.fullName, plan.branch, r.commitSha, r.commitUrl, r.uploaded, r.deleted, plan.rootPath)
            )
            PushStore.saveLink(
                app,
                plan.repo.fullName,
                PushStore.Link(
                    plan.rootPath,
                    if (plan.branch == plan.repo.defaultBranch) "" else plan.branch,
                    plan.subdir,
                    if (plan.mode == PushMode.MIRROR) 1 else 0,
                    now
                )
            )
            PushStore.touchProject(
                app, plan.rootPath, plan.repo.fullName,
                if (plan.branch == plan.repo.defaultBranch) "" else plan.branch,
                plan.subdir, if (plan.mode == PushMode.MIRROR) 1 else 0, now
            )
        } catch (e: Exception) {
            // the notebook is optional
        }
    }

    private fun progress(app: Context, t: String, d: Int, n: Int) {
        text = t
        done = d
        total = n
        val now = System.currentTimeMillis()
        if (now - lastNotify < 400) return
        lastNotify = now
        GitHubPushNotifier.update(app)
        main.post { listener?.onProgress() }
    }
}

object GitHubPushNotifier {
    private const val CHANNEL = "filezy_github"
    const val ID = 4343
    private const val DONE_ID = 4344

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, ctx.getString(R.string.tool_github), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun openScreen(ctx: Context): PendingIntent {
        val intent = Intent(ctx, GitHubPushActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(ctx, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun build(ctx: Context): Notification {
        ensureChannel(ctx)
        val cancel = PendingIntent.getBroadcast(
            ctx, 2, Intent(ctx, JobActionReceiver::class.java).setAction(JobActionReceiver.ACTION_GH_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(ctx.getString(R.string.gh_pushing) + " " + GitHubPushRunner.title)
            .setContentText(GitHubPushRunner.text)
            .setContentIntent(openScreen(ctx))
            .addAction(0, ctx.getString(R.string.cancel), cancel)
        val total = GitHubPushRunner.total
        if (total > 0) b.setProgress(total, GitHubPushRunner.done, false) else b.setProgress(0, 0, true)
        return b.build()
    }

    @SuppressLint("MissingPermission")
    fun update(ctx: Context) {
        try {
            if (GitHubPushRunner.running) NotificationManagerCompat.from(ctx).notify(ID, build(ctx))
        } catch (e: Exception) {
            // notifications are optional
        }
    }

    @SuppressLint("MissingPermission")
    fun done(ctx: Context, o: GitHubPushRunner.Outcome) {
        try {
            ensureChannel(ctx)
            val text = when {
                o.result != null -> ctx.getString(R.string.gh_pushed) + ": " + o.branch + "  (" + o.result.commitSha.take(7) + ")"
                o.cancelled -> ctx.getString(R.string.cancelled)
                else -> ctx.getString(R.string.task_failed) + ": " + (o.error?.message ?: "")
            }
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(o.repoFull)
                .setContentText(text)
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
