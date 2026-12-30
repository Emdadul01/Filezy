package com.filezy.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.filezy.app.drive.BackupEngine
import com.filezy.app.drive.DriveApi
import com.filezy.app.drive.DriveException
import com.filezy.app.drive.DriveTokenStore
import com.filezy.app.drive.GoogleAuth
import com.filezy.app.drive.RemoteBackup
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/**
 * Google Drive backup: add a Google account, choose folders, set how often (every 1 / 3 / 6 / 12 / 24 hours, ...),
 * see the backups that are on Drive and restore or delete them. The work itself is in [DriveBackupRunner].
 */
class DriveBackupActivity : AppCompatActivity(), DriveBackupRunner.Listener {

    private lateinit var prefs: Prefs
    private lateinit var accountText: TextView
    private lateinit var signInBtn: Button
    private lateinit var signOutBtn: Button
    private lateinit var folderList: LinearLayout
    private lateinit var addFolderBtn: Button
    private lateinit var settings: LinearLayout
    private lateinit var backupNowBtn: Button
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var cancelBtn: Button
    private lateinit var lastText: TextView
    private lateinit var refreshBtn: Button
    private lateinit var listStatus: TextView
    private lateinit var backupList: LinearLayout

    private var backups: List<RemoteBackup> = emptyList()
    private var loadingList = false
    private var listMessage = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_drive_backup)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.drv_title)

        accountText = findViewById(R.id.drvAccount)
        signInBtn = findViewById(R.id.drvSignIn)
        signOutBtn = findViewById(R.id.drvSignOut)
        folderList = findViewById(R.id.drvFolderList)
        addFolderBtn = findViewById(R.id.drvAddFolder)
        settings = findViewById(R.id.drvSettings)
        backupNowBtn = findViewById(R.id.drvBackupNow)
        statusText = findViewById(R.id.drvStatus)
        progress = findViewById(R.id.drvProgress)
        cancelBtn = findViewById(R.id.drvCancel)
        lastText = findViewById(R.id.drvLast)
        refreshBtn = findViewById(R.id.drvRefresh)
        listStatus = findViewById(R.id.drvListStatus)
        backupList = findViewById(R.id.drvBackupList)

        signInBtn.setOnClickListener { startSignIn() }
        signOutBtn.setOnClickListener { confirmSignOut() }
        addFolderBtn.setOnClickListener { pickFolder() }
        backupNowBtn.setOnClickListener { backupNow() }
        cancelBtn.setOnClickListener {
            DriveBackupRunner.cancel()
            toast(R.string.gh_back_cancel)
        }
        refreshBtn.setOnClickListener { loadBackups() }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 21)
        }

        updateUi()
        handleRedirect(intent)
        loadBackups()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleRedirect(intent)
    }

    override fun onStart() {
        super.onStart()
        DriveBackupRunner.setListener(this)
        updateUi()
    }

    override fun onStop() {
        DriveBackupRunner.setListener(null)
        super.onStop()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.drv_client_menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) {
            askClientId(false)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    // ------------------------------------------------------------------ small helpers

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun attrColors(attr: Int): ColorStateList {
        val tv = TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) ContextCompat.getColorStateList(this, tv.resourceId) ?: ColorStateList.valueOf(tv.data)
        else ColorStateList.valueOf(tv.data)
    }

    private fun clientId(): String = prefs.drvClientId.ifEmpty { GoogleAuth.DEFAULT_CLIENT_ID }

    private fun signedIn(): Boolean = DriveTokenStore.signedIn(this)

    private fun showMessage(title: Int, message: String) {
        MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message)
            .setPositiveButton(android.R.string.ok, null).show()
    }

    /** A tappable two-line row. */
    private fun row(title: String, sub: String, onClick: () -> Unit): View {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(2), dp(10), dp(2), dp(10))
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        box.setBackgroundResource(tv.resourceId)
        val t = TextView(this)
        t.text = title
        t.textSize = 15f
        t.setTextColor(attrColors(android.R.attr.textColorPrimary))
        box.addView(t)
        if (sub.isNotEmpty()) {
            val s = TextView(this)
            s.text = sub
            s.textSize = 12f
            s.setTextColor(attrColors(android.R.attr.textColorSecondary))
            box.addView(s)
        }
        box.setOnClickListener { onClick() }
        return box
    }

    // ------------------------------------------------------------------ screen

    private fun updateUi() {
        val signed = signedIn()
        val email = DriveTokenStore.email(this)
        accountText.text = when {
            !signed -> getString(R.string.drv_not_signed)
            email.isNotEmpty() -> getString(R.string.drv_signed_as, email)
            else -> getString(R.string.drv_signed_unknown)
        }
        signInBtn.text = getString(if (signed) R.string.drv_switch_account else R.string.drv_add_account)
        signOutBtn.visibility = if (signed) View.VISIBLE else View.GONE
        buildFolders()
        buildSettings()
        updateRunning()
        val last = prefs.drvLastTime.toLongOrNull()
        lastText.text = if (last == null) {
            getString(R.string.drv_never)
        } else {
            getString(
                R.string.drv_last,
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last)),
                prefs.drvLastText
            )
        }
        renderList()
    }

    private fun updateRunning() {
        val running = DriveBackupRunner.running
        val signed = signedIn()
        backupNowBtn.isEnabled = signed && prefs.drvFolderList.isNotEmpty() && !running
        statusText.visibility = if (running) View.VISIBLE else View.GONE
        progress.visibility = if (running) View.VISIBLE else View.GONE
        cancelBtn.visibility = if (running) View.VISIBLE else View.GONE
        if (running) {
            statusText.text = DriveBackupRunner.title + "\n" + DriveBackupRunner.text + "\n" + getString(R.string.drv_keep_open)
            val total = DriveBackupRunner.total
            if (total > 0) {
                progress.isIndeterminate = false
                progress.max = 1000
                progress.progress = ((DriveBackupRunner.done.coerceIn(0, total) * 1000) / total).toInt()
            } else {
                progress.isIndeterminate = true
            }
        }
    }

    private fun buildFolders() {
        folderList.removeAllViews()
        for (f in prefs.drvFolderList) {
            var sub = if (f.isDirectory) f.absolutePath else f.absolutePath + "  (" + getString(R.string.drv_folder_missing) + ")"
            if (FolderWatch.isWatched(this, f)) sub += "\n" + getString(R.string.watch_row_on)
            folderList.addView(row(f.name.ifEmpty { f.absolutePath }, sub) { folderMenu(f) })
        }
    }

    private fun prefRow(title: String, summary: String): View {
        val v = layoutInflater.inflate(R.layout.item_pref, settings, false)
        v.findViewById<TextView>(R.id.prefTitle).text = title
        val s = v.findViewById<TextView>(R.id.prefSummary)
        if (summary.isEmpty()) s.visibility = View.GONE else s.text = summary
        return v
    }

    private fun addChoice(title: String, summary: String, onClick: () -> Unit) {
        val v = prefRow(title, summary)
        v.setOnClickListener { onClick() }
        settings.addView(v)
    }

    private fun addSwitch(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        val v = prefRow(title, summary)
        val sw = v.findViewById<SwitchCompat>(R.id.prefSwitch)
        sw.visibility = View.VISIBLE
        sw.isChecked = checked
        v.setOnClickListener { sw.toggle() }
        sw.setOnCheckedChangeListener { _, c -> onChange(c) }
        settings.addView(v)
    }

    private fun buildSettings() {
        settings.removeAllViews()
        val iv = prefs.drvInterval.coerceIn(0, DriveBackupScheduler.HOURS.size - 1)
        var intervalSummary = DriveBackupScheduler.INTERVAL_LABELS[iv]
        if (iv > 0 && !DriveBackupScheduler.enabled(this)) intervalSummary += "\n" + getString(R.string.drv_auto_needs)
        DriveBackupScheduler.nextDue(this)?.let {
            intervalSummary += "\n" + getString(
                R.string.drv_next, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))
            )
        }
        addChoice(getString(R.string.drv_interval), intervalSummary) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.drv_interval)
                .setSingleChoiceItems(DriveBackupScheduler.INTERVAL_LABELS.toTypedArray(), iv) { d, which ->
                    prefs.drvInterval = which
                    d.dismiss()
                    DriveBackupScheduler.sync(this, true)
                    updateUi()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        addSwitch(getString(R.string.drv_wifi_only), getString(R.string.drv_wifi_only_sub), prefs.drvWifiOnly) {
            prefs.drvWifiOnly = it
            DriveBackupScheduler.sync(this)
        }
        addSwitch(getString(R.string.drv_charging), getString(R.string.drv_charging_sub), prefs.drvCharging) {
            prefs.drvCharging = it
            DriveBackupScheduler.sync(this)
        }
        val pm = getSystemService(PowerManager::class.java)
        if (iv > 0 && pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
            addChoice(getString(R.string.drv_battery), getString(R.string.drv_battery_sub)) {
                try {
                    startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                    )
                } catch (e: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (e2: Exception) {
                        // no such screen on this phone
                    }
                }
            }
        }
        val kv = prefs.drvKeep.coerceIn(0, DriveBackupScheduler.KEEP.size - 1)
        addChoice(getString(R.string.drv_keep), DriveBackupScheduler.KEEP_LABELS[kv]) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.drv_keep)
                .setSingleChoiceItems(DriveBackupScheduler.KEEP_LABELS.toTypedArray(), kv) { d, which ->
                    prefs.drvKeep = which
                    d.dismiss()
                    updateUi()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        addSwitch(getString(R.string.drv_skip_unchanged), getString(R.string.drv_skip_unchanged_sub), prefs.drvSkipUnchanged) {
            prefs.drvSkipUnchanged = it
        }
        addSwitch(getString(R.string.drv_notify), getString(R.string.drv_notify_sub), prefs.drvNotify) {
            prefs.drvNotify = it
        }
    }

    private fun renderList() {
        backupList.removeAllViews()
        val signed = signedIn()
        val msg = when {
            !signed -> getString(R.string.drv_list_signin)
            loadingList -> getString(R.string.drv_loading)
            listMessage.isNotEmpty() -> listMessage
            backups.isEmpty() -> getString(R.string.drv_list_empty)
            else -> ""
        }
        listStatus.text = msg
        listStatus.visibility = if (msg.isEmpty()) View.GONE else View.VISIBLE
        refreshBtn.isEnabled = signed && !loadingList
        if (!signed) return
        val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        for (b in backups) {
            var sub = Formatter.formatShortFileSize(this, b.size) + "  ·  " + fmt.format(Date(b.createdMs))
            if (b.fileCount > 0) sub += "  ·  " + b.fileCount + " items"
            if (b.sourcePath.isNotEmpty()) sub += "\n" + b.sourcePath
            backupList.addView(row(b.name, sub) { backupMenu(b) })
        }
    }

    // ------------------------------------------------------------------ sign in

    private fun startSignIn() {
        if (DriveBackupRunner.running) {
            toast(R.string.drv_busy)
            return
        }
        val id = clientId()
        if (id.isEmpty()) askClientId(true) else openBrowser(id)
    }

    private fun askClientId(thenSignIn: Boolean) {
        val help = TextView(this)
        help.text = getString(R.string.drv_client_help)
        help.textSize = 13f
        val ids = TextView(this)
        ids.text = getString(R.string.drv_client_ids, packageName, GoogleAuth.signingSha1(this).ifEmpty { "?" })
        ids.textSize = 13f
        ids.setTextIsSelectable(true)
        ids.setPadding(0, dp(10), 0, dp(10))
        val input = EditText(this)
        input.hint = getString(R.string.drv_client_hint)
        input.setSingleLine()
        input.setText(prefs.drvClientId)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(help)
        box.addView(ids)
        box.addView(input)
        val scroll = ScrollView(this)
        scroll.addView(box)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.drv_client_title)
            .setView(scroll)
            .setPositiveButton(R.string.drv_continue) { _, _ ->
                val v = input.text.toString().trim()
                if (v.isEmpty()) return@setPositiveButton
                if (!v.endsWith(".apps.googleusercontent.com")) {
                    toast(R.string.drv_client_hint)
                    return@setPositiveButton
                }
                if (v != prefs.drvClientId && signedIn()) {
                    // a sign-in made with another client does not work with this one
                    DriveTokenStore.clear(this)
                    prefs.drvRootId = ""
                    DriveBackupScheduler.sync(this)
                }
                prefs.drvClientId = v
                updateUi()
                if (thenSignIn) openBrowser(v)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openBrowser(id: String) {
        val state = GoogleAuth.randomToken()
        val verifier = GoogleAuth.randomToken(48)
        prefs.drvAuthState = state
        prefs.drvAuthVerifier = verifier
        val uri = Uri.parse(GoogleAuth.authUrl(id, state, GoogleAuth.challengeOf(verifier)))
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: ActivityNotFoundException) {
            toast(R.string.drv_no_browser)
        }
    }

    /** The browser sent us back with com.filezy.app:/oauth2redirect?code=...&state=... */
    private fun handleRedirect(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != "com.filezy.app") return
        setIntent(Intent(this, DriveBackupActivity::class.java)) // do not handle the same result again
        val state = prefs.drvAuthState
        val verifier = prefs.drvAuthVerifier
        if (state.isEmpty() || data.getQueryParameter("state") != state) {
            // not our sign-in (or too old): the real one, if it is still coming, stays valid
            showMessage(R.string.drv_title, getString(R.string.drv_signin_stale))
            return
        }
        prefs.drvAuthState = ""
        prefs.drvAuthVerifier = ""
        val err = data.getQueryParameter("error")
        if (err != null) {
            if (err == "access_denied") toast(R.string.drv_signin_cancelled)
            else showMessage(R.string.drv_title, getString(R.string.drv_signin_failed, err))
            return
        }
        val code = data.getQueryParameter("code")
        if (code.isNullOrEmpty()) {
            showMessage(R.string.drv_title, getString(R.string.drv_signin_stale))
            return
        }
        val id = clientId()
        val app = applicationContext
        val oldEmail = DriveTokenStore.email(this)
        accountText.text = getString(R.string.drv_loading)
        thread {
            try {
                val t = GoogleAuth.exchange(id, code, verifier)
                if (!DriveTokenStore.save(app, t.refresh, t.email)) {
                    throw DriveException("Could not store the sign-in securely on this phone")
                }
                prefs.drvRootId = ""
                if (t.email != oldEmail) BackupEngine.cleanup(app, emptySet()) // unfinished uploads belong to the old account
                DriveBackupScheduler.sync(app, true)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    toast(R.string.drv_signin_done)
                    updateUi()
                    loadBackups()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    updateUi()
                    showMessage(R.string.drv_title, getString(R.string.drv_signin_failed, e.message ?: e.javaClass.simpleName))
                }
            }
        }
    }

    private fun confirmSignOut() {
        if (DriveBackupRunner.running) {
            toast(R.string.drv_busy)
            return
        }
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.drv_sign_out_confirm)
            .setPositiveButton(R.string.drv_sign_out) { _, _ ->
                DriveTokenStore.clear(this)
                prefs.drvRootId = ""
                DriveBackupScheduler.sync(this)
                val app = applicationContext
                thread { BackupEngine.cleanup(app, emptySet()) }
                backups = emptyList()
                listMessage = ""
                toast(R.string.drv_signed_out)
                updateUi()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ folders

    private fun pickFolder() {
        val start = Environment.getExternalStorageDirectory()
        FolderPicker.show(this, start, prefs.showHidden) { dir -> addFolder(dir) }
    }

    private fun addFolder(dir: File) {
        val p = dir.absolutePath.trimEnd('/')
        if (p.isEmpty() || dir.parentFile == null) {
            toast(R.string.drv_folder_pick_root)
            return
        }
        val current = prefs.drvFolderList
        for (c in current) {
            val cp = c.absolutePath.trimEnd('/')
            when {
                cp == p -> {
                    toast(R.string.drv_folder_dup)
                    return
                }
                p.startsWith("$cp/") -> {
                    toast(getString(R.string.drv_folder_inside, cp))
                    return
                }
                cp.startsWith("$p/") -> {
                    toast(getString(R.string.drv_folder_contains, cp))
                    return
                }
            }
        }
        prefs.drvFolders = (current.map { it.absolutePath } + p).joinToString("\n")
        DriveBackupScheduler.sync(this, true)
        updateUi()
    }

    private fun folderMenu(f: File) {
        val watching = FolderWatch.isWatched(this, f)
        val items = arrayOf(
            getString(R.string.drv_folder_back_now),
            getString(if (watching) R.string.watch_turn_off else R.string.watch_turn_on),
            getString(R.string.drv_folder_remove)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(f.name.ifEmpty { f.absolutePath })
            .setItems(items) { _, i ->
                if (i == 1) {
                    if (!watching && !signedIn()) {
                        toast(R.string.drv_sign_in_first)
                    } else {
                        FolderWatch.setWatched(this, f, !watching)
                        if (!watching) showMessage(R.string.watch_turn_on, getString(R.string.watch_explain))
                        updateUi()
                    }
                } else if (i == 0) {
                    if (!signedIn()) {
                        toast(R.string.drv_sign_in_first)
                    } else if (!DriveBackupRunner.startBackup(this, f)) {
                        toast(R.string.drv_busy)
                    } else {
                        updateRunning()
                    }
                } else {
                    prefs.drvFolders = prefs.drvFolderList.filter { it.absolutePath != f.absolutePath }
                        .joinToString("\n") { it.absolutePath }
                    FolderWatch.setWatched(this, f, false)
                    DriveBackupScheduler.sync(this, true)
                    if (!DriveBackupRunner.running) {
                        val app = applicationContext
                        val keep = prefs.drvFolderList.map { BackupEngine.sourceKey(it) }.toSet()
                        thread { BackupEngine.cleanup(app, keep) }
                    }
                    updateUi()
                }
            }
            .show()
    }

    // ------------------------------------------------------------------ backup now

    private fun backupNow() {
        if (!signedIn()) {
            toast(R.string.drv_sign_in_first)
            return
        }
        if (prefs.drvFolderList.isEmpty()) {
            toast(R.string.drv_no_folders)
            return
        }
        if (!DriveBackupRunner.startBackup(this, null)) {
            toast(R.string.drv_busy)
            return
        }
        updateRunning()
    }

    override fun onProgress() {
        updateRunning()
    }

    override fun onFinished(outcome: DriveBackupRunner.Outcome) {
        updateUi()
        loadBackups()
        if (outcome.cancelled) {
            toast(R.string.cancelled)
            return
        }
        val b = MaterialAlertDialogBuilder(this)
            .setTitle(if (outcome.ok) R.string.drv_result_title else R.string.task_failed)
            .setMessage(outcome.message.ifEmpty { getString(R.string.drv_sum_nothing) })
            .setPositiveButton(android.R.string.ok, null)
        if (outcome.signInNeeded) b.setNeutralButton(R.string.drv_add_account) { _, _ -> startSignIn() }
        b.show()
    }

    // ------------------------------------------------------------------ list on Drive

    private fun loadBackups() {
        if (!signedIn()) {
            backups = emptyList()
            listMessage = ""
            loadingList = false
            renderList()
            return
        }
        val id = clientId()
        if (id.isEmpty()) return
        loadingList = true
        listMessage = ""
        renderList()
        val app = applicationContext
        val known = prefs.drvRootId
        thread {
            try {
                val api = DriveApi(app, id)
                val root = api.rootFolder(known, false)
                val list: List<RemoteBackup> = if (root.isEmpty()) emptyList() else api.listBackups(root)
                if (root.isNotEmpty()) prefs.drvRootId = root
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    backups = list
                    loadingList = false
                    listMessage = ""
                    renderList()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    backups = emptyList()
                    loadingList = false
                    listMessage = getString(R.string.drv_error, e.message ?: e.javaClass.simpleName)
                    renderList()
                }
            }
        }
    }

    private fun backupMenu(b: RemoteBackup) {
        val items = arrayOf(getString(R.string.drv_restore), getString(R.string.drv_delete))
        MaterialAlertDialogBuilder(this)
            .setTitle(b.name)
            .setItems(items) { _, i -> if (i == 0) askRestore(b) else confirmDelete(b) }
            .show()
    }

    private fun confirmDelete(b: RemoteBackup) {
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.drv_delete_confirm, b.name))
            .setPositiveButton(R.string.drv_delete) { _, _ ->
                val id = clientId()
                val app = applicationContext
                thread {
                    try {
                        DriveApi(app, id).delete(b.id)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            toast(R.string.drv_deleted)
                            loadBackups()
                        }
                    } catch (e: Exception) {
                        runOnUiThread { if (!isFinishing && !isDestroyed) showMessage(R.string.drv_title, getString(R.string.drv_error, e.message ?: "")) }
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ restore

    private fun askRestore(b: RemoteBackup) {
        if (DriveBackupRunner.running) {
            toast(R.string.drv_busy)
            return
        }
        val labels = ArrayList<String>()
        val original = if (b.sourcePath.isNotEmpty()) File(b.sourcePath) else null
        if (original != null) labels.add(getString(R.string.drv_restore_orig, original.absolutePath))
        labels.add(getString(R.string.drv_restore_other))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.drv_restore)
            .setItems(labels.toTypedArray()) { _, i ->
                if (original != null && i == 0) {
                    confirmRestore(b, original)
                } else {
                    val start = original?.takeIf { it.isDirectory } ?: Environment.getExternalStorageDirectory()
                    FolderPicker.show(this, start, prefs.showHidden) { dir -> confirmRestore(b, dir) }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmRestore(b: RemoteBackup, dest: File) {
        if (b.rawBytes > 0) {
            var d: File? = dest
            while (d != null && !d.exists()) d = d.parentFile
            val free = d?.usableSpace ?: Long.MAX_VALUE
            if (free < b.rawBytes) {
                showMessage(
                    R.string.drv_restore,
                    getString(
                        R.string.drv_restore_space,
                        Formatter.formatShortFileSize(this, b.rawBytes), Formatter.formatShortFileSize(this, free)
                    )
                )
                return
            }
        }
        var choice = 0
        val options = arrayOf(getString(R.string.drv_restore_replace), getString(R.string.drv_restore_keep))
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.drv_restore_to, dest.absolutePath))
            .setSingleChoiceItems(options, 0) { _, which -> choice = which }
            .setPositiveButton(R.string.drv_restore_btn) { _, _ ->
                if (!DriveBackupRunner.startRestore(this, b, dest, choice == 0)) {
                    toast(R.string.drv_busy)
                } else {
                    updateRunning()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
