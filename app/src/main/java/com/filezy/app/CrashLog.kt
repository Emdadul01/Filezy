package com.filezy.app

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.Date

/** Saves the last Java/Kotlin crash on the phone and offers to copy it on the next start. Nothing is uploaded. */
object CrashLog {
    private var asked = false

    private fun file(c: Context) = File(c.filesDir, "last_crash.txt")

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                file(app).writeText(
                    "Filezy ${Updater.installedName(app)} (build ${Updater.installedCode(app)})\n" +
                        "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\n" +
                        "Time: ${Date()}\nThread: ${thread.name}\n\n" +
                        Log.getStackTraceString(error).take(20000)
                )
            } catch (_: Throwable) {
                // never crash inside the crash handler
            }
            previous?.uncaughtException(thread, error)
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is MainActivity) offer(activity)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun offer(activity: Activity) {
        val f = file(activity)
        if (asked || !f.exists()) return
        asked = true
        val text = try { f.readText() } catch (_: Exception) { return }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Filezy crashed last time")
            .setMessage("Copy the report and send it to the developer. It may contain file names, so check it before sharing.")
            .setPositiveButton("Copy report") { _, _ ->
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Filezy crash report", text))
                f.delete()
                Toast.makeText(activity, "Report copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Delete") { _, _ -> f.delete() }
            .setNegativeButton("Later", null)
            .show()
    }
}
