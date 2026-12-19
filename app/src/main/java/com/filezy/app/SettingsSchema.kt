package com.filezy.app

import kotlin.reflect.KMutableProperty1

sealed class Pref

class SwitchPref(
    val title: String,
    val summary: String,
    val prop: KMutableProperty1<Prefs, Boolean>,
    val rootCheck: Boolean = false
) : Pref()

class ChoicePref(
    val title: String,
    val summary: String,
    val options: List<String>,
    val prop: KMutableProperty1<Prefs, Int>,
    val appearance: Boolean = false,
    val night: Boolean = false
) : Pref()

class FolderPref(
    val title: String,
    val summary: String,
    val prop: KMutableProperty1<Prefs, String>,
    val emptyText: String
) : Pref()

/** A row that does something when tapped (id tells the settings page what). */
class ActionPref(
    val title: String,
    val summary: String,
    val id: String
) : Pref()

class Page(val id: String, val title: String, val prefs: List<Pref>)

object SettingsSchema {

    val ZIP_CHARSETS = listOf(
        "UTF-8", "GBK", "Big5", "Shift_JIS", "EUC-KR", "windows-1251", "windows-1252", "ISO-8859-1"
    )

    private val levels = listOf("No compression", "Fastest", "Fast", "Normal", "Maximum", "Ultra")

    val pages: List<Page> = listOf(
        Page(
            "general", "General", listOf(
                ChoicePref(
                    "Homepage", "How the app looks when it opens: one list, or two lists (side by side, top and bottom, or two pages you swipe between)",
                    listOf("Single page", "Two panes: side by side", "Two panes: top and bottom", "Two pages: swipe left / right"),
                    Prefs::homeLayout
                ),
                FolderPref("Home folder", "The folder that opens when the app starts", Prefs::homeFolder, "/storage/emulated/0"),
                ChoicePref(
                    "Archive opening action", "",
                    listOf("Show menu with available actions", "View contents", "Extract here", "Extract to archive name"),
                    Prefs::archiveAction
                ),
                ChoicePref(
                    "File opening action", "",
                    listOf("Open the file", "Show menu with available actions"),
                    Prefs::fileAction
                ),
                SwitchPref("Abort confirmation", "Ask for confirmation before aborting a running process", Prefs::abortConfirm),
                SwitchPref(
                    "Overwrite confirmation",
                    "Ask what to do (replace / rename / skip) when a pasted file or folder already exists, and before extracting into a folder that already has files",
                    Prefs::overwriteConfirm
                ),
                ChoicePref(
                    "Back button action", "",
                    listOf("Go to parent folder", "Close the app"),
                    Prefs::backAction
                ),
                SwitchPref("Delete after compression", "Tick \"Delete source files\" by default when creating an archive", Prefs::deleteAfterCompress),
                SwitchPref(
                    "Use a folder to store archives",
                    "New archives will be created in the specified folder",
                    Prefs::useArchiveFolder
                ),
                FolderPref("Archives folder", "Where new archives are saved", Prefs::archiveFolder, "Not set")
            )
        ),
        Page(
            "interface", "Interface", listOf(
                ChoicePref(
                    "Interface style", "The look of the whole app: colors, shapes, spacing and file rows",
                    listOf(
                        "Calm\nSoft rounded cards, roomy rows, violet",
                        "Bold\nDeep green header, big colorful icon tiles, coral button",
                        "Pro\nCompact rows with thin lines, graphite and cobalt",
                        "ZArchiver\nSame look as ZArchiver: system colors, flat bar, orange folders"
                    ),
                    Prefs::uiStyle, appearance = true
                ),
                ChoicePref(
                    "Color theme", "",
                    listOf("Follow system", "Light", "Dark"),
                    Prefs::themeMode, appearance = true, night = true
                ),
                ChoicePref(
                    "Toolbar color", "",
                    listOf("From interface style", "Blue", "Teal", "Green", "Orange", "Purple", "Red", "Gray"),
                    Prefs::toolbarColor, appearance = true
                ),
                ChoicePref(
                    "Folder icon color", "",
                    listOf("Default (yellow)", "Orange", "Blue", "Green", "Red", "Gray"),
                    Prefs::folderColor, appearance = true
                ),
                SwitchPref("Floating action button", "Show floating action button", Prefs::fabEnabled),
                SwitchPref("Semi-transparent FAB", "Semi-transparent floating action button", Prefs::fabTransparent),
                ChoicePref("List item size", "Size of list items", listOf("Small", "Normal", "Large"), Prefs::itemSize),
                ChoicePref("Font size", "Font size of list items", listOf("Small", "Normal", "Large", "Extra large"), Prefs::fontSize),
                SwitchPref("Animations", "Use animated transitions", Prefs::animations),
                SwitchPref("Smooth display", "Use the highest refresh rate of the screen (90 / 120 Hz) while Filezy is open", Prefs::smoothDisplay)
            )
        ),
        Page(
            "filelist", "File list", listOf(
                ChoicePref("Sort files by", "", listOf("Name", "Size", "Date", "Type"), Prefs::sortMode),
                SwitchPref("Sort order", "Sort in descending order", Prefs::sortDesc),
                SwitchPref("Show \"..\"", "Click \"..\" to navigate up in the directory tree", Prefs::showUpEntry),
                SwitchPref("Show hidden files", "Show files and folders whose names start with \".\"", Prefs::showHidden),
                ChoicePref("List mode", "", listOf("Detailed", "Compact", "Grid"), Prefs::listMode),
                SwitchPref("Show size", "Show file size", Prefs::showSize),
                SwitchPref("Show date", "Show file last modification date", Prefs::showDate),
                SwitchPref("Show time", "Show file last modification time", Prefs::showTime),
                SwitchPref("Thumbnails", "Show image thumbnails", Prefs::thumbImages),
                SwitchPref("PDF thumbnails", "Show thumbnails of PDF documents (may cause errors on some devices)", Prefs::thumbPdf),
                SwitchPref("Video thumbnails", "Show thumbnails of video files", Prefs::thumbVideos),
                SwitchPref("Album art", "Show album cover art of music files", Prefs::albumArt),
                SwitchPref("APK file icons", "Show APK file icons", Prefs::apkIcons),
                SwitchPref("App icons on folders", "Show the app icon and name on app data folders (Android/data, Android/obb, root /data/data ...)", Prefs::appFolderIcons),
                SwitchPref("Lock icon on protected archives", "Show a padlock on password-protected ZIP, 7z and RAR files", Prefs::archiveLockIcons),
                SwitchPref("Square thumbnails", "Crop thumbnails to a square", Prefs::squareThumbs)
            )
        ),
        Page(
            "compression", "Compression", listOf(
                ChoicePref("ZIP compression level", "Default ZIP compression level", levels, Prefs::zipLevel),
                ChoicePref("7z compression level", "Default 7z compression level", levels, Prefs::sevenZLevel),
                ChoicePref("7z compression method", "Set LZMA/LZMA2 method", listOf("LZMA2", "LZMA"), Prefs::sevenZMethod),
                ChoicePref(
                    "Default character encoding",
                    "Character encoding for non-unicode ZIP archives",
                    ZIP_CHARSETS,
                    Prefs::zipCharset
                )
            )
        ),
        Page(
            "tools", "Viewers and editor", listOf(
                SwitchPref("Built-in viewers", "Open images, audio, video, PDF and Markdown files inside Filezy", Prefs::builtInViewers),
                SwitchPref("Quick peek", "Long press the icon of a file to see a floating preview", Prefs::quickPeek),
                SwitchPref("Editor: line numbers", "Show line numbers in the text editor", Prefs::editorLines),
                SwitchPref("Editor: syntax highlighting", "Color keywords, strings and comments", Prefs::editorHighlight),
                SwitchPref("Editor: word wrap", "Wrap long lines", Prefs::editorWrap),
                SwitchPref("Editor: classic engine", "Use the old text editor (slower on big files, no auto language detection)", Prefs::editorClassic),
                ChoicePref("Editor text size", "", listOf("Small", "Normal", "Large", "Extra large"), Prefs::editorSize),
                FolderPref("APK backup folder", "Where APK manager saves backups", Prefs::apkBackupFolder, "Filezy/APK on internal storage"),
                FolderPref("Wi-Fi Direct receive folder", "Where files received from another phone are saved", Prefs::p2pFolder, "Download/Filezy")
            )
        ),
        Page(
            "updates", "Updates", listOf(
                SwitchPref(
                    "Check for updates automatically",
                    "When Filezy opens, at most every 6 hours. You are only asked when a newer version exists",
                    Prefs::updateAuto
                ),
                ChoicePref(
                    "Update type",
                    "",
                    listOf(
                        "Release (stable): GitHub Releases",
                        "CI (newest, for testing): latest build of \"Build Filezy CI\""
                    ),
                    Prefs::updateChannel
                ),
                ActionPref("Check for updates now", "", "check_updates")
            )
        ),
        Page(
            "root", "ROOT", listOf(
                SwitchPref(
                    "Root access",
                    "Use su to browse and change protected folders (needs a rooted device)",
                    Prefs::rootMode, rootCheck = true
                ),
                SwitchPref("Show ROOT in locations", "Show the ROOT entry in the location dropdown", Prefs::showRootPlace),
                SwitchPref("Use for Android/[data|obb]", "Operations are faster compared to SAF access", Prefs::rootAndroidData),
                SwitchPref("File operations", "Support file operations as the root user", Prefs::rootFileOps),
                SwitchPref(
                    "Fix SELinux context",
                    "Restore default SELinux context after copying to /data, /system or /sys",
                    Prefs::rootSelinux
                )
            )
        )
    )

    fun page(id: String): Page = pages.firstOrNull { it.id == id } ?: pages[0]
}
