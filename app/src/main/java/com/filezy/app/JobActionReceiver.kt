package com.filezy.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class JobActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_TOGGLE = "com.filezy.app.JOB_TOGGLE"
        const val ACTION_CANCEL = "com.filezy.app.JOB_CANCEL"
        const val ACTION_GH_CANCEL = "com.filezy.app.GH_CANCEL"
        const val ACTION_DRIVE_CANCEL = "com.filezy.app.DRIVE_CANCEL"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TOGGLE -> JobQueue.togglePause()
            ACTION_CANCEL -> JobQueue.cancelCurrent()
            ACTION_GH_CANCEL -> GitHubPushRunner.cancel()
            ACTION_DRIVE_CANCEL -> DriveBackupRunner.cancel()
        }
    }
}
