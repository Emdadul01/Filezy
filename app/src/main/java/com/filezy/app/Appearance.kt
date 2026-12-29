package com.filezy.app

import androidx.appcompat.app.AppCompatDelegate

/** Filezy has one design; the only choice left is light, dark or the system setting. */
object Appearance {

    /** Changes whenever something that needs the activity to be recreated changes. */
    fun key(p: Prefs): String = p.themeMode.toString()

    fun applyNightMode(p: Prefs) {
        AppCompatDelegate.setDefaultNightMode(
            when (p.themeMode) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }
}
