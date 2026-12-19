package com.filezy.app

import android.app.Activity
import androidx.appcompat.app.AppCompatDelegate

object Appearance {

    /** Changes whenever something that needs the activity to be recreated changes. */
    fun key(p: Prefs): String = "${p.uiStyle}-${p.themeMode}-${p.toolbarColor}-${p.folderColor}"

    /** The interface style first (colors, shapes, row layouts); the user's own toolbar / folder colors go on top of it. */
    fun apply(a: Activity, p: Prefs) {
        a.theme.applyStyle(
            when (p.uiStyle) {
                1 -> R.style.UiBold
                2 -> R.style.UiPro
                3 -> R.style.UiZar
                else -> R.style.UiCalm
            },
            true
        )
        val folder = when (p.folderColor) {
            1 -> R.style.FolderOrange
            2 -> R.style.FolderBlue
            3 -> R.style.FolderGreen
            4 -> R.style.FolderRed
            5 -> R.style.FolderGray
            else -> 0
        }
        if (folder != 0) a.theme.applyStyle(folder, true)
        val toolbar = when (p.toolbarColor) {
            1 -> R.style.ToolbarBlue
            2 -> R.style.ToolbarTeal
            3 -> R.style.ToolbarGreen
            4 -> R.style.ToolbarOrange
            5 -> R.style.ToolbarPurple
            6 -> R.style.ToolbarRed
            7 -> R.style.ToolbarGray
            else -> 0
        }
        if (toolbar != 0) a.theme.applyStyle(toolbar, true)
    }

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
