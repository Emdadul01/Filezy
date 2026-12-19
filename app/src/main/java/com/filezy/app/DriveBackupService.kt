package com.filezy.app

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import kotlin.concurrent.thread

/** Keeps the process alive (and shows the notification) while [DriveBackupRunner] backs up or restores. */
class DriveBackupService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(
            this,
            DriveBackupNotifier.ID,
            DriveBackupNotifier.build(this),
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
        if (intent?.action == ACTION_RUN) {
            // started by the backup alarm: the service itself starts the backup and keeps the process alive meanwhile
            if (!goForeground()) {
                stopSelf()
                return START_NOT_STICKY
            }
            val app = applicationContext
            thread {
                // BUSY = a backup is already running (its own start of this service keeps it in the foreground)
                val r = DriveBackupRunner.runScheduled(app)
                if (r != DriveBackupRunner.BUSY) stopSelf()
            }
            return START_NOT_STICKY
        }
        if (!goForeground() || !DriveBackupRunner.running) stopSelf()
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_RUN = "com.filezy.app.DRIVE_RUN_SCHEDULED"
    }
}
