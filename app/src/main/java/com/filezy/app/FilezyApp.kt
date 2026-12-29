package com.filezy.app

import android.app.Application

class FilezyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Appearance.applyNightMode(Prefs(this))
        SmoothDisplay.install(this)
        DriveBackupScheduler.sync(this)
        UpdateWatch.sync(this)
    }
}
