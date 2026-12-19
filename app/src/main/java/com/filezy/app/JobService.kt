package com.filezy.app

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat

/** Keeps the process alive (and shows the notification) while [JobQueue] is working. */
class JobService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(
            this,
            JobNotifier.ID,
            JobNotifier.build(this),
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
        if (!goForeground()) stopSelf()
        return START_NOT_STICKY
    }
}
