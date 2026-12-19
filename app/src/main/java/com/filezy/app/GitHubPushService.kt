package com.filezy.app

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat

/** Keeps the process alive (and shows the notification) while [GitHubPushRunner] is pushing. */
class GitHubPushService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(
            this,
            GitHubPushNotifier.ID,
            GitHubPushNotifier.build(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        true
    } catch (e: Exception) {
        false
    }

    override fun onCreate() {
        super.onCreate()
        // must happen as early as possible after startForegroundService()
        goForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground() || !GitHubPushRunner.running) stopSelf()
        return START_NOT_STICKY
    }
}
