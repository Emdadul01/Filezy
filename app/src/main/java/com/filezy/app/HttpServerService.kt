package com.filezy.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.File

/** State of the one running web server, shared by the screen, the website preview and the service. */
object WebHost {

    @Volatile
    var server: LocalServer? = null
        private set

    @Volatile
    var root: File? = null
        private set

    @Volatile
    var port = 0
        private set

    @Volatile
    var lan = false
        private set

    val running: Boolean get() = server?.running == true

    /** Starts (or restarts) the server. Throws when the port is already used. */
    @Synchronized
    fun start(root: File, port: Int, lan: Boolean, password: String) {
        stop()
        val s = LocalServer(root, port, lan, password)
        s.start()
        server = s
        this.root = root
        this.port = port
        this.lan = lan
    }

    @Synchronized
    fun stop() {
        server?.stop()
        server = null
        root = null
    }

    fun localUrl(): String = "http://127.0.0.1:$port/"

    /** Addresses another device can use (only when the server is open to the network). */
    fun networkUrls(): List<String> = if (lan) LocalServer.addresses().map { "http://$it:$port/" } else emptyList()

    /** Starts the server and the notification service. Returns an error text or null. */
    fun launch(ctx: Context, root: File, port: Int, lan: Boolean, password: String): String? {
        return try {
            start(root, port, lan, password)
            try {
                ContextCompat.startForegroundService(ctx.applicationContext, Intent(ctx.applicationContext, HttpServerService::class.java))
            } catch (e: Exception) {
                // the server keeps running while the app is open even without the notification
            }
            null
        } catch (e: java.net.BindException) {
            ctx.getString(R.string.web_port_busy, port)
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    fun shutdown(ctx: Context) {
        stop()
        try {
            ctx.applicationContext.stopService(Intent(ctx.applicationContext, HttpServerService::class.java))
        } catch (e: Exception) {
            // already stopped
        }
    }
}

/** Keeps the process alive and shows a notification (with Stop) while the web server runs. */
class HttpServerService : Service() {

    companion object {
        const val ACTION_STOP = "com.filezy.app.WEB_STOP"
        private const val CHANNEL = "filezy_web"
        private const val ID = 4351

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                if (nm.getNotificationChannel(CHANNEL) == null) {
                    val ch = NotificationChannel(CHANNEL, ctx.getString(R.string.web_channel), NotificationManager.IMPORTANCE_LOW)
                    nm.createNotificationChannel(ch)
                }
            }
        }

        fun build(ctx: Context): Notification {
            ensureChannel(ctx)
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, HttpServerActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val stop = PendingIntent.getService(
                ctx, 1, Intent(ctx, HttpServerService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val urls = WebHost.networkUrls()
            val text = if (urls.isNotEmpty()) urls.joinToString("  ") else WebHost.localUrl()
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(ctx.getString(R.string.web_notif_title, WebHost.root?.name ?: ""))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .addAction(0, ctx.getString(R.string.web_stop), stop)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(this, ID, build(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        true
    } catch (e: Exception) {
        false
    }

    override fun onCreate() {
        super.onCreate()
        goForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            WebHost.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!goForeground() || !WebHost.running) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // the system ended the service: do not leave a server running that nobody can see or stop
        if (WebHost.running) WebHost.stop()
        super.onDestroy()
    }
}
