package com.filezy.app

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * Two tabs:
 *  - Backup : installed apps. Backup APK (split APKs are saved as .apks), share, or "Backup with app data (Root)".
 *  - Restore: the backups found in the backup folder (.apk, .apks, and .fzb = APK + app data) with restore / delete.
 */
class ApkManagerActivity : AppCompatActivity() {

    private class AppItem(
        val label: String,
        val pkg: String,
        val versionName: String,
        val versionCode: Long,
        val size: Long,
        val system: Boolean,
        val sourceDir: String,
        val splits: List<String>,
        val updated: Long
    )

    private class BackupItem(
        val file: File,
        val label: String,
        val pkg: String,
        val info: String,
        val kind: Int,
        val meta: AppDataBackup.Meta?,
        val archive: ApplicationInfo?
    )

    private companion object {
        const val K_APK = 0
        const val K_BUNDLE = 1
        const val K_DATA = 2
        const val K_BROKEN = 3
        val EXTS = setOf("apk", "apks", "xapk", "apkm", AppDataBackup.EXT)
    }

    private var all: List<AppItem> = emptyList()
    private var shown: List<AppItem> = emptyList()
    private var backups: List<BackupItem> = emptyList()
    private var backupsShown: List<BackupItem> = emptyList()
    private var query = ""
    private var showSystem = false
    private var mode = 0 // 0 = Backup tab, 1 = Restore tab
    private var systemItem: MenuItem? = null
    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var adapter: AppAdapter
    private lateinit var backupAdapter: BackupAdapter
    private lateinit var list: RecyclerView

    private class VH(v: android.view.View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.appIcon)
        val name: TextView = v.findViewById(R.id.appName)
        val info: TextView = v.findViewById(R.id.appInfo)
    }

    private inner class AppAdapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val app = shown[position]
            holder.name.text = app.label
            holder.info.text = app.pkg + "  |  " + app.versionName + "  |  " +
                Formatter.formatShortFileSize(this@ApkManagerActivity, app.size) +
                (if (app.splits.isNotEmpty()) "  |  split" else "")
            holder.icon.tag = app.pkg
            holder.icon.setImageResource(R.drawable.ic_file)
            val key = "app:" + app.pkg + ":" + app.updated
            val cached = IconLoader.cached(key)
            if (cached != null) {
                holder.icon.setImageBitmap(cached)
            } else if (!IconLoader.isFailed(key)) {
                IconLoader.load(key, { loadIcon(app.pkg) }) { bmp ->
                    if (bmp != null && holder.icon.tag == app.pkg) holder.icon.setImageBitmap(bmp)
                }
            }
            holder.itemView.setOnClickListener { showActions(app) }
        }
    }

    private inner class BackupAdapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount(): Int = backupsShown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val b = backupsShown[position]
            holder.name.text = b.label
            holder.info.text = b.info
            val tag = b.file.path
            holder.icon.tag = tag
            holder.icon.setImageResource(R.drawable.ic_file)
            if (b.pkg.isNotEmpty() || b.archive != null) {
                val key = "bk:" + b.file.path + ":" + b.file.lastModified()
                val cached = IconLoader.cached(key)
                if (cached != null) {
                    holder.icon.setImageBitmap(cached)
                } else if (!IconLoader.isFailed(key)) {
                    IconLoader.load(key, {
                        loadIcon(b.pkg) ?: try {
                            b.archive?.loadIcon(packageManager)?.toBitmap(96, 96)
                        } catch (e: Throwable) {
                            null
                        }
                    }) { bmp ->
                        if (bmp != null && holder.icon.tag == tag) holder.icon.setImageBitmap(bmp)
                    }
                }
            }
            holder.itemView.setOnClickListener { showRestoreActions(b) }
        }
    }

    private fun loadIcon(pkg: String): Bitmap? = try {
        packageManager.getApplicationIcon(pkg).toBitmap(96, 96)
    } catch (e: Throwable) {
        null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_apk_manager)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.tool_apk)
        status = findViewById(R.id.apkStatus)
        adapter = AppAdapter()
        backupAdapter = BackupAdapter()
        list = findViewById(R.id.apkList)
        list.adapter = adapter
        findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.apkSwipe).setOnRefreshListener {
            findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.apkSwipe).isRefreshing = false
            reload()
        }
        val tabs = findViewById<TabLayout>(R.id.apkTabs)
        tabs.addTab(tabs.newTab().setText(R.string.apk_tab_backup))
        tabs.addTab(tabs.newTab().setText(R.string.apk_tab_restore))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                mode = tab.position
                list.adapter = if (mode == 0) adapter else backupAdapter
                invalidateOptionsMenu()
                reload()
                Motion.enter(list, dx = if (mode == 0) -60f else 60f)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        if (mode == 0) load() else loadBackups()
    }

    private fun backupDir(): File {
        val custom = prefs.apkBackupFolder
        return if (custom.isNotEmpty()) File(custom) else File(Environment.getExternalStorageDirectory(), "Filezy/APK")
    }

    private fun load() {
        status.text = getString(R.string.apk_loading)
        thread {
            val pm = packageManager
            val list = ArrayList<AppItem>()
            for (ai in pm.getInstalledApplications(0)) {
                try {
                    val pi = pm.getPackageInfo(ai.packageName, 0)
                    val splits = ai.splitSourceDirs?.toList() ?: emptyList()
                    var size = File(ai.sourceDir).length()
                    splits.forEach { size += File(it).length() }
                    val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                    list.add(
                        AppItem(
                            pm.getApplicationLabel(ai).toString(),
                            ai.packageName,
                            pi.versionName ?: "?",
                            PackageInfoCompat.getLongVersionCode(pi),
                            size,
                            isSystem,
                            ai.sourceDir,
                            splits,
                            pi.lastUpdateTime
                        )
                    )
                } catch (e: Exception) {
                    // skip apps that cannot be read
                }
            }
            list.sortBy { it.label.lowercase() }
            runOnUiThread {
                all = list
                applyFilter()
            }
        }
    }

    private fun applyFilter() {
        if (mode == 0) {
            shown = all.filter {
                (showSystem || !it.system) && (query.isBlank() ||
                    it.label.contains(query, true) || it.pkg.contains(query, true))
            }
            status.text = getString(R.string.apk_count, shown.size)
            adapter.notifyDataSetChanged()
        } else {
            backupsShown = backups.filter {
                query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) ||
                    it.file.name.contains(query, true)
            }
            status.text = if (backupsShown.isEmpty() && query.isBlank()) {
                getString(R.string.apk_no_backups, backupDir().absolutePath)
            } else {
                getString(R.string.apk_backup_count, backupsShown.size, backupDir().absolutePath)
            }
            backupAdapter.notifyDataSetChanged()
        }
    }

    /** Reads the backup folder (top level only): label / package / version for every backup file. */
    private fun loadBackups() {
        status.text = getString(R.string.apk_loading)
        thread {
            val pm = packageManager
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            val res = ArrayList<BackupItem>()
            val files = backupDir().listFiles()?.filter { it.isFile && it.extension.lowercase() in EXTS } ?: emptyList()
            for (f in files) {
                val size = Formatter.formatShortFileSize(this, f.length())
                val date = fmt.format(Date(f.lastModified()))
                val ext = f.extension.lowercase()
                when {
                    ext == AppDataBackup.EXT -> {
                        val m = AppDataBackup.readMeta(f)
                        if (m == null) {
                            res.add(BackupItem(f, f.name, "", getString(R.string.apk_kind_broken) + "  |  " + size, K_BROKEN, null, null))
                        } else {
                            val info = m.pkg + "  |  " + m.versionName + "  |  " + size + "  |  " +
                                m.summary() + "  |  " + fmt.format(Date(m.time))
                            res.add(BackupItem(f, m.label, m.pkg, info, K_DATA, m, null))
                        }
                    }
                    ext == "apk" -> {
                        val pi = try {
                            pm.getPackageArchiveInfo(f.path, 0)
                        } catch (e: Exception) {
                            null
                        }
                        val ai = pi?.applicationInfo
                        if (pi != null && ai != null) {
                            ai.sourceDir = f.path
                            ai.publicSourceDir = f.path
                            val label = try {
                                pm.getApplicationLabel(ai).toString()
                            } catch (e: Exception) {
                                f.name
                            }
                            val info = pi.packageName + "  |  " + (pi.versionName ?: "?") + "  |  " + size +
                                "  |  " + getString(R.string.apk_kind_apk) + "  |  " + date
                            res.add(BackupItem(f, label, pi.packageName, info, K_APK, null, ai))
                        } else {
                            res.add(BackupItem(f, f.name, "", size + "  |  " + getString(R.string.apk_kind_apk) + "  |  " + date, K_APK, null, null))
                        }
                    }
                    else -> res.add(
                        BackupItem(
                            f, f.nameWithoutExtension, "",
                            size + "  |  " + getString(R.string.apk_kind_bundle) + "  |  " + date, K_BUNDLE, null, null
                        )
                    )
                }
            }
            res.sortByDescending { it.file.lastModified() }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                backups = res
                applyFilter()
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_apk, menu)
        systemItem = menu.findItem(R.id.action_system)
        systemItem?.isVisible = mode == 0
        val sv = menu.findItem(R.id.action_search).actionView as SearchView
        menu.findItem(R.id.action_search).setOnActionExpandListener(object : android.view.MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: android.view.MenuItem): Boolean {
                Motion.enter(sv, dx = 180f)
                return true
            }

            override fun onMenuItemActionCollapse(item: android.view.MenuItem): Boolean = true
        })
        sv.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(q: String?): Boolean = true

            override fun onQueryTextChange(newText: String?): Boolean {
                query = newText ?: ""
                applyFilter()
                return true
            }
        })
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_system)?.let {
            it.isVisible = mode == 0
            it.isChecked = showSystem
        }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_system -> {
            showSystem = !showSystem
            item.isChecked = showSystem
            applyFilter()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ---------------------------------------------------------------- actions

    private fun showActions(app: AppItem) {
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        labels.add(getString(R.string.apk_backup)); acts.add { backup(app, false) }
        labels.add(getString(R.string.apk_backup_data)); acts.add { backupWithData(app) }
        labels.add(getString(R.string.apk_share)); acts.add { backup(app, true) }
        if (packageManager.getLaunchIntentForPackage(app.pkg) != null) {
            labels.add(getString(R.string.apk_launch))
            acts.add { startActivity(packageManager.getLaunchIntentForPackage(app.pkg)) }
        }
        labels.add(getString(R.string.apk_info))
        acts.add {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.pkg)))
        }
        labels.add(getString(R.string.apk_uninstall))
        acts.add { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.pkg))) }
        MaterialAlertDialogBuilder(this)
            .setTitle(app.label)
            .setItems(labels.toTypedArray()) { _, i -> acts[i]() }
            .show()
    }

    private fun safeName(s: String): String = s.replace(Regex("[^A-Za-z0-9._ -]"), "_")

    /** Copies the APK (or all split APKs into one .apks file) to the backup folder, or to the cache when sharing. */
    private fun backup(app: AppItem, share: Boolean) {
        val bar = ProgressBar(this).apply { isIndeterminate = true }
        val box = LinearLayout(this).apply {
            setPadding(48, 32, 48, 16)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.apk_backup)
            .setView(box)
            .setCancelable(false)
            .create()
        dialog.show()
        val folder = if (share) {
            File(cacheDir, "share").also { it.mkdirs() }
        } else {
            backupDir().also { it.mkdirs() }
        }
        thread {
            val result: File? = try {
                val base = safeName(app.label) + "_" + safeName(app.versionName)
                if (app.splits.isEmpty()) {
                    val out = FileOps.uniqueTarget(folder, "$base.apk") { it.exists() }
                    FileInputStream(app.sourceDir).use { ins -> FileOutputStream(out).use { os -> ins.copyTo(os) } }
                    out
                } else {
                    val out = FileOps.uniqueTarget(folder, "$base.apks") { it.exists() }
                    ZipOutputStream(FileOutputStream(out)).use { zos ->
                        zos.setLevel(Deflater.NO_COMPRESSION)
                        val files = listOf(app.sourceDir) + app.splits
                        for ((idx, path) in files.withIndex()) {
                            val f = File(path)
                            zos.putNextEntry(ZipEntry(if (idx == 0) "base.apk" else f.name))
                            FileInputStream(f).use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }
                    out
                }
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                dialog.dismiss()
                if (result == null) {
                    Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
                } else if (share) {
                    try {
                        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", result)
                        val mime = if (result.extension == "apk") "application/vnd.android.package-archive" else "application/zip"
                        val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        startActivity(Intent.createChooser(i, getString(R.string.share)))
                    } catch (e: Exception) {
                        Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(this, getString(R.string.apk_backed_up, result.absolutePath), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ------------------------------------------------------- backup with app data (root)

    /** Progress dialog with a spinner and a line of text that the worker thread updates. */
    private fun busy(title: Int): Pair<androidx.appcompat.app.AlertDialog, (String) -> Unit> {
        val bar = ProgressBar(this).apply { isIndeterminate = true }
        val msg = TextView(this).apply {
            text = getString(R.string.apk_working)
            setPadding(32, 0, 0, 0)
            textSize = 14f
        }
        val box = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(48, 32, 48, 16)
            addView(bar, LinearLayout.LayoutParams(96, 96))
            addView(msg, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(box)
            .setCancelable(false)
            .create()
        dialog.show()
        return dialog to { text: String -> runOnUiThread { msg.text = text } }
    }

    private fun message(title: Int, text: String) {
        if (isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** Reads the size of every part first (needs root), then shows the checklist: APK, user, user_de, data, obb, media, permissions, SSAID. */
    private fun backupWithData(app: AppItem) {
        val (busyDlg, progress) = busy(R.string.apk_backup_data)
        progress(getString(R.string.apk_step_sizes))
        val src = AppDataBackup.Source(app.label, app.pkg, app.versionName, app.versionCode, app.sourceDir, app.splits)
        thread {
            val sizes = AppDataBackup.liveSizes(this, src)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busyDlg.dismiss()
                if (sizes == null) {
                    message(R.string.apk_backup_data, getString(R.string.apk_root_needed))
                } else {
                    showBackupOptions(app, sizes)
                }
            }
        }
    }

    private fun showBackupOptions(app: AppItem, sizes: Map<String, Long>) {
        val keys = AppDataBackup.ALL_PARTS
        val chosen = BooleanArray(keys.size) { keys[it] in AppDataBackup.parseParts(prefs.apkBackupParts) }
        val names = keys.map { AppDataBackup.labelWithSize(this, it, sizes) }.toTypedArray()
        fun title(): String {
            val total = keys.filterIndexed { i, _ -> chosen[i] }.sumOf { (sizes[it] ?: 0L).coerceAtLeast(0L) }
            return getString(R.string.apk_backup_data) + "\n" +
                getString(R.string.apk_total_size, Formatter.formatShortFileSize(this, total))
        }
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(title())
            .setMultiChoiceItems(names, chosen) { d, i, on ->
                chosen[i] = on
                val ad = d as androidx.appcompat.app.AlertDialog
                ad.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled = chosen.any { it }
                ad.setTitle(title())
            }
            .setPositiveButton(R.string.apk_start_backup) { _, _ ->
                val parts = keys.filterIndexed { i, _ -> chosen[i] }.toSet()
                prefs.apkBackupParts = AppDataBackup.joinParts(parts)
                runBackupWithData(app, parts)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dlg.show()
        dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled = chosen.any { it }
    }

    /** Checks root, empty / missing folders, SSAID, permissions and free space first and asks before going on. */
    private fun runBackupWithData(app: AppItem, parts: Set<String>) {
        val (dialog, progress) = busy(R.string.apk_backup_data)
        progress(getString(R.string.apk_step_check))
        val src = AppDataBackup.Source(app.label, app.pkg, app.versionName, app.versionCode, app.sourceDir, app.splits)
        thread {
            val pf = AppDataBackup.preflight(this, src, parts)
            val free = backupDir().also { it.mkdirs() }.usableSpace
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                dialog.dismiss()
                if (!pf.rootOk) {
                    message(R.string.apk_backup_data, getString(R.string.apk_root_needed))
                    return@runOnUiThread
                }
                val issues = ArrayList<String>()
                val skip = HashSet<String>()
                for (c in pf.checks) {
                    if (c.state == AppDataBackup.Check.OK) continue
                    skip.add(c.part)
                    val name = getString(AppDataBackup.labelRes(c.part))
                    if (c.state == AppDataBackup.Check.EMPTY) {
                        issues.add(getString(R.string.apk_issue_empty, name))
                    } else {
                        issues.add(getString(R.string.apk_issue_missing, name, c.path))
                        if (c.part == AppDataBackup.P_USER) issues.add(getString(R.string.apk_hint_namespace))
                    }
                }
                if (AppDataBackup.P_USER !in parts) issues.add(getString(R.string.apk_issue_no_user))
                if (pf.perms == 0) issues.add(getString(R.string.apk_issue_perms))
                if (!pf.ssaidFound) issues.add(getString(R.string.apk_issue_ssaid))
                if (pf.needBytes > free) {
                    issues.add(
                        getString(
                            R.string.apk_issue_space,
                            Formatter.formatShortFileSize(this, pf.needBytes), Formatter.formatShortFileSize(this, free)
                        )
                    )
                }
                val effective = parts - skip
                val useful = effective.any { it != AppDataBackup.P_PERMS && it != AppDataBackup.P_SSAID } ||
                    (AppDataBackup.P_PERMS in effective && pf.perms > 0) ||
                    (AppDataBackup.P_SSAID in effective && pf.ssaidFound)
                if (!useful) {
                    message(R.string.apk_backup_data, getString(R.string.apk_nothing_to_save) + "\n\n" + issues.joinToString("\n") { "• $it" })
                } else if (issues.isEmpty()) {
                    startBackup(app, effective)
                } else {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.apk_check_title)
                        .setMessage(issues.joinToString("\n") { "• $it" } + "\n\n" + getString(R.string.apk_continue_q))
                        .setPositiveButton(R.string.apk_continue) { _, _ -> startBackup(app, effective) }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    private fun startBackup(app: AppItem, parts: Set<String>) {
        val (dialog, progress) = busy(R.string.apk_backup_data)
        val folder = backupDir().also { it.mkdirs() }
        thread {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val name = safeName(app.label) + "_" + safeName(app.versionName) + "_" + stamp + "." + AppDataBackup.EXT
            val out = FileOps.uniqueTarget(folder, name) { it.exists() }
            val src = AppDataBackup.Source(app.label, app.pkg, app.versionName, app.versionCode, app.sourceDir, app.splits)
            val r = AppDataBackup.backup(this, src, parts, out, progress)
            var saved = ""
            if (r.error == null) {
                AppDataBackup.readMeta(out)?.let { m ->
                    saved = AppDataBackup.describe(this, m, m.parts, AppDataBackup.partSizes(out, m))
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                dialog.dismiss()
                if (r.error == null) {
                    var text = getString(R.string.apk_backed_up_data, out.absolutePath)
                    if (saved.isNotEmpty()) text += "\n\n" + getString(R.string.apk_saved_parts) + "\n" + saved
                    if (r.note != null) text += "\n\n" + r.note
                    message(R.string.apk_backup_data, text)
                } else {
                    message(R.string.apk_backup_data, getString(R.string.apk_backup_failed, r.error))
                }
            }
        }
    }

    // ------------------------------------------------------------- restore tab

    private fun showRestoreActions(b: BackupItem) {
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        when (b.kind) {
            K_DATA -> {
                labels.add(getString(R.string.apk_restore_data)); acts.add { confirmRestoreData(b) }
                if (b.meta?.apks?.isNotEmpty() == true) {
                    labels.add(getString(R.string.apk_restore_only)); acts.add { installBundle(b.file) }
                }
            }
            K_APK -> {
                labels.add(getString(R.string.apk_install_apk)); acts.add { FileOpener.openWith(this, b.file, false) }
            }
            K_BUNDLE -> {
                labels.add(getString(R.string.apk_install_apk)); acts.add { installBundle(b.file) }
            }
        }
        labels.add(getString(R.string.share)); acts.add { shareFile(b.file) }
        labels.add(getString(R.string.delete)); acts.add { confirmDelete(b) }
        MaterialAlertDialogBuilder(this)
            .setTitle(b.label)
            .setItems(labels.toTypedArray()) { _, i -> acts[i]() }
            .show()
    }

    private fun installBundle(f: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, R.string.install_allow, Toast.LENGTH_LONG).show()
            startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName"))
            )
            return
        }
        thread {
            val err = ApkInstaller.installBundle(this, f)
            if (err != null) {
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.install_failed, err), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Lists what is inside the backup so single parts can be left out, then asks for confirmation. */
    private fun confirmRestoreData(b: BackupItem) {
        val m = b.meta ?: return
        val keys = m.parts
        if (keys.isEmpty()) {
            Toast.makeText(this, R.string.apk_nothing_saved, Toast.LENGTH_SHORT).show()
            return
        }
        val chosen = BooleanArray(keys.size) { true }
        val sizes = AppDataBackup.partSizes(b.file, m)
        val names = keys.map { AppDataBackup.labelWithSize(this, it, sizes) }.toTypedArray()
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.apk_restore_data) + "\n" + b.label)
            .setMultiChoiceItems(names, chosen) { d, i, on ->
                chosen[i] = on
                (d as androidx.appcompat.app.AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled =
                    chosen.any { it }
            }
            .setPositiveButton(R.string.apk_restore) { _, _ ->
                val parts = keys.filterIndexed { i, _ -> chosen[i] }.toSet()
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.apk_restore_data)
                    .setMessage(getString(R.string.apk_confirm_restore, b.label))
                    .setPositiveButton(R.string.apk_restore) { _, _ -> restoreData(b.file, m, parts) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dlg.show()
    }

    private fun restoreData(f: File, m: AppDataBackup.Meta, parts: Set<String>) {
        val (dialog, progress) = busy(R.string.apk_restore_data)
        thread {
            val r = AppDataBackup.restore(this, f, m, parts, progress)
            val done = AppDataBackup.describe(this, m, parts, AppDataBackup.partSizes(f, m))
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                dialog.dismiss()
                if (r.error == null) {
                    var text = getString(R.string.apk_restored, m.label) + "\n\n" + getString(R.string.apk_restored_parts) + "\n" + done
                    if (r.note != null) text += "\n\n" + r.note
                    message(R.string.apk_restore_data, text)
                } else {
                    message(R.string.apk_restore_data, getString(R.string.apk_restore_failed, r.error))
                }
            }
        }
    }

    private fun confirmDelete(b: BackupItem) {
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.apk_confirm_delete, b.file.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                if (b.file.delete()) {
                    Toast.makeText(this, R.string.apk_deleted, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
                }
                loadBackups()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun shareFile(f: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            val mime = when (f.extension.lowercase()) {
                "apk" -> "application/vnd.android.package-archive"
                else -> "application/octet-stream"
            }
            val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, getString(R.string.share)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
        }
    }
}
