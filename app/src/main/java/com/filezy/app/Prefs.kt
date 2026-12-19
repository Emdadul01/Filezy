package com.filezy.app

import android.content.Context
import android.content.SharedPreferences
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("filezy", Context.MODE_PRIVATE)

    private fun boolPref(key: String, def: Boolean) = object : ReadWriteProperty<Prefs, Boolean> {
        override fun getValue(thisRef: Prefs, property: KProperty<*>): Boolean = sp.getBoolean(key, def)

        override fun setValue(thisRef: Prefs, property: KProperty<*>, value: Boolean) {
            sp.edit().putBoolean(key, value).apply()
        }
    }

    private fun intPref(key: String, def: Int) = object : ReadWriteProperty<Prefs, Int> {
        override fun getValue(thisRef: Prefs, property: KProperty<*>): Int = sp.getInt(key, def)

        override fun setValue(thisRef: Prefs, property: KProperty<*>, value: Int) {
            sp.edit().putInt(key, value).apply()
        }
    }

    private fun strPref(key: String, def: String) = object : ReadWriteProperty<Prefs, String> {
        override fun getValue(thisRef: Prefs, property: KProperty<*>): String = sp.getString(key, def) ?: def

        override fun setValue(thisRef: Prefs, property: KProperty<*>, value: String) {
            sp.edit().putString(key, value).apply()
        }
    }

    // ---- Updates
    var updateAuto by boolPref("update_auto", true)
    var updateChannel by intPref("update_channel", 0)   // 0 Release (GitHub Releases), 1 CI (GitHub Actions)
    var updateLastCheck: Long
        get() = sp.getLong("update_last_check", 0L)
        set(value) {
            sp.edit().putLong("update_last_check", value).apply()
        }

    // ---- General
    var homeFolder by strPref("home", "")
    var archiveAction by intPref("archive_action", 0)   // 0 menu, 1 view, 2 extract here, 3 extract to folder
    var fileAction by intPref("file_action", 0)         // 0 open, 1 menu
    var abortConfirm by boolPref("abort_confirm", true)
    var overwriteConfirm by boolPref("overwrite_confirm", true)
    var backAction by intPref("back_action", 0)         // 0 parent folder, 1 close app
    var deleteAfterCompress by boolPref("delete_after_compress", false)
    var useArchiveFolder by boolPref("use_archive_folder", false)
    var archiveFolder by strPref("archive_folder", "")

    // ---- Interface
    var uiStyle by intPref("ui_style", 3)               // interface style: 0 Calm, 1 Bold, 2 Pro, 3 ZArchiver
    var themeMode by intPref("theme_mode", 0)           // 0 system, 1 light, 2 dark
    var toolbarColor by intPref("toolbar_color", 0)
    var folderColor by intPref("folder_color", 0)
    var fabEnabled by boolPref("fab", true)
    var fabTransparent by boolPref("fab_transparent", false)
    var itemSize by intPref("item_size", 1)
    var fontSize by intPref("font_size", 1)
    var animations by boolPref("animations", true)

    // ---- File list
    var sortMode by intPref("sort", 0)
    var sortDesc by boolPref("sort_desc", false)
    var showUpEntry by boolPref("up", true)
    var showHidden by boolPref("hidden", false)
    var listMode by intPref("list_mode", 0)             // 0 detailed, 1 compact, 2 grid
    var showSize by boolPref("show_size", true)
    var showDate by boolPref("show_date", true)
    var showTime by boolPref("show_time", false)
    var thumbImages by boolPref("thumb_images", true)
    var thumbPdf by boolPref("thumb_pdf", false)
    var thumbVideos by boolPref("thumb_videos", true)
    var albumArt by boolPref("album_art", true)
    var apkIcons by boolPref("apk_icons", true)
    var appFolderIcons by boolPref("app_folder_icons", true)
    var archiveLockIcons by boolPref("archive_lock_icons", true)
    var squareThumbs by boolPref("square_thumbs", true)

    // ---- Compression
    var zipLevel by intPref("zip_level6", 3)
    var sevenZLevel by intPref("sevenz_level6", 3)
    var zipEncryption by intPref("zip_encryption", 3)
    var sevenZMethod by intPref("sevenz_method", 0)     // 0 LZMA2, 1 LZMA
    var zipCharset by intPref("zip_charset", 0)

    // ---- Viewers, editor, tools
    var builtInViewers by boolPref("builtin_viewers", true)
    var quickPeek by boolPref("quick_peek", true)
    var editorLines by boolPref("editor_lines", true)
    var editorHighlight by boolPref("editor_highlight", true)
    var editorWrap by boolPref("editor_wrap", false)
    var editorSize by intPref("editor_size", 1)         // 0 small, 1 normal, 2 large, 3 extra large
    var editorClassic by boolPref("editor_classic", false) // use the old EditText based editor
    var editorTextSp by intPref("editor_text_sp", 0)    // pinch-zoom size in sp (0 = use editorSize)
    var editorTextSpFor by intPref("editor_text_sp_for", -1) // editorSize value this zoom belongs to
    var smoothDisplay by boolPref("smooth_display", true) // ask for the highest refresh rate
    var apkBackupFolder by strPref("apk_backup_folder", "")
    var apkBackupParts by strPref("apk_backup_parts", "apk,user,user_de,data,perms,ssaid") // what "Backup with app data" saves

    // ---- Duplicate finder
    var dupPhotos by boolPref("dup_photos", true)
    var dupText by boolPref("dup_text", true)
    var dupPdf by boolPref("dup_pdf", true)
    var dupApk by boolPref("dup_apk", true)
    var dupSimilar by boolPref("dup_similar", true)
    var dupSensitivity by intPref("dup_sensitivity", 1)  // 0 strict, 1 normal, 2 loose

    // ---- Dual pane
    var dualState by strPref("dual_state", "")
    /** The homepage: 0 single page, 1 two panes side by side, 2 two panes top and bottom, 3 two pages, swipe left / right. */
    var homeLayout by intPref("home_layout", 0)
    var homeDir1 by strPref("home_dir1", "")   // folders of the left / right page of the swipe homepage
    var homeDir2 by strPref("home_dir2", "")
    var dualDrop by intPref("dual_drop", 0)             // 0 ask, 1 copy, 2 move

    // ---- Wi-Fi Direct
    var p2pFolder by strPref("p2p_folder", "")

    // ---- GitHub push (the access token itself is kept encrypted in github/TokenStore)
    var ghClientId by strPref("gh_client_id", "")
    var ghFolder by strPref("gh_folder", "")
    var ghRepo by strPref("gh_repo", "")          // owner/name
    var ghBranch by strPref("gh_branch", "")
    var ghSubdir by strPref("gh_subdir", "")
    var ghMode by intPref("gh_mode", 0)           // 0 add / update only, 1 mirror (delete extra files in the repository)
    var ghProject by strPref("gh_project", "")                 // id of the project shown on the push screen
    var ghUseGitignore by boolPref("gh_use_gitignore", true)   // follow the .gitignore files inside the pushed folder
    var ghSkipJunk by boolPref("gh_skip_junk", true)           // leave out .DS_Store, Thumbs.db ...

    // ---- Google Drive backup
    var drvClientId by strPref("drv_client_id", "")
    var drvFolders by strPref("drv_folders", "")           // folders to back up, one path per line
    var drvInterval by intPref("drv_interval", 5)          // index into DriveBackupScheduler.HOURS (5 = every 24 hours)
    var drvWifiOnly by boolPref("drv_wifi_only", true)
    var drvCharging by boolPref("drv_charging", false)
    var drvKeep by intPref("drv_keep", 2)                  // index into DriveBackupScheduler.KEEP (2 = newest 5)
    var drvSkipUnchanged by boolPref("drv_skip_unchanged", true)
    var drvNotify by boolPref("drv_notify", true)
    var drvRootId by strPref("drv_root_id", "")
    var drvLastTime by strPref("drv_last_time", "")        // ms since 1970 of the last finished run
    var drvNextDue by strPref("drv_next_due", "")          // ms since 1970 when the next automatic backup is due
    var drvLastText by strPref("drv_last_text", "")
    var drvAuthState by strPref("drv_auth_state", "")      // sign-in in progress (survives the app being killed in the browser)
    var drvAuthVerifier by strPref("drv_auth_verifier", "")

    val drvFolderList: List<java.io.File>
        get() = drvFolders.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct().map { java.io.File(it) }

    // ---- Google Drive: back up a folder by itself when something in it changes
    var drvWatch by strPref("drv_watch", "")               // folders with "back up when changed", one path per line
    var drvWatchSigs by strPref("drv_watch_sigs", "")      // path<TAB>signature of each watched folder at its last backup
    var drvWatchLast by strPref("drv_watch_last", "")      // path<TAB>time of the last change-triggered backup, one per line

    val drvWatchList: List<java.io.File>
        get() = drvWatch.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct().map { java.io.File(it) }

    // ---- Local web server
    var webRoot by strPref("web_root", "")
    var webPort by intPref("web_port", 8080)
    var webLan by boolPref("web_lan", false)               // reachable from other devices on the Wi-Fi (PC, phone)
    var webPass by strPref("web_pass", "")                 // optional password (HTTP Basic), empty = none

    // ---- Automation rules
    var autoRules by strPref("auto_rules", "[]")           // JSON array, see Automation.kt
    var autoInterval by intPref("auto_interval", 3)        // index into AutomationScheduler.HOURS
    var autoLastRun by strPref("auto_last_run", "")        // ms since 1970
    var autoLastText by strPref("auto_last_text", "")

    // ---- SD card / USB
    var volNotify by boolPref("vol_notify", true)

    // ---- Root
    var rootMode by boolPref("root", false)
    var showRootPlace by boolPref("show_root_place", false)
    var rootAndroidData by boolPref("root_android_data", true)
    var rootFileOps by boolPref("root_file_ops", true)
    var rootSelinux by boolPref("root_selinux", true)
}
