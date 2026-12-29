package com.filezy.app

import android.app.Application

class FilezyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Appearance.applyNightMode(Prefs(this))
        SmoothDisplay.install(this)
        kotlin.concurrent.thread(name = "startup-sync") {
            DriveBackupScheduler.sync(this)
            UpdateWatch.sync(this)
        }
    }
}
