package com.filezy.app

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle

/**
 * Asks the system for the highest refresh rate the screen supports at its current resolution (90 / 120 Hz phones
 * otherwise often stay at 60 Hz for apps that do not ask). Harmless where the screen has a single mode.
 */
object SmoothDisplay {

    fun apply(a: Activity, prefs: Prefs) {
        if (!prefs.smoothDisplay || Build.VERSION.SDK_INT < 23) return
        try {
            @Suppress("DEPRECATION")
            val d = if (Build.VERSION.SDK_INT >= 30) a.display else a.windowManager.defaultDisplay
            if (d == null) return
            val cur = d.mode
            var best = cur
            for (m in d.supportedModes) {
                if (m.physicalWidth == cur.physicalWidth && m.physicalHeight == cur.physicalHeight &&
                    m.refreshRate > best.refreshRate + 1f
                ) {
                    best = m
                }
            }
            val lp = a.window.attributes
            if (lp.preferredDisplayModeId != best.modeId) {
                lp.preferredDisplayModeId = best.modeId
                a.window.attributes = lp
            }
        } catch (e: Exception) {
            // not available on this device: ignore
        }
    }

    fun install(app: Application) {
        val prefs = Prefs(app)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) = apply(activity, prefs)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
