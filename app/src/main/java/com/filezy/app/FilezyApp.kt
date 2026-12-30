package com.filezy.app

import android.app.Application

class FilezyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Appearance.applyNightMode(Prefs(this))
        SmoothDisplay.install(this)
        val started = System.currentTimeMillis()
        kotlin.concurrent.thread(name = "startup-sync") {
            RootFiles.purge(this, started - 1000)
            DriveBackupScheduler.sync(this)
            UpdateWatch.sync(this)
        }
    }
}
