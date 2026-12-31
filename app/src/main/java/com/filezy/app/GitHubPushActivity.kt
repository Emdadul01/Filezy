package com.filezy.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.format.Formatter
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.filezy.app.github.GhCancelled
import com.filezy.app.github.GhException
import com.filezy.app.github.GitHubApi
import com.filezy.app.github.GitHubAuth
import com.filezy.app.github.GitIgnore
import com.filezy.app.github.IgnoreConfig
import com.filezy.app.github.PushMode
import com.filezy.app.github.PushPlan
import com.filezy.app.github.PushStore
import com.filezy.app.github.Pusher
import com.filezy.app.github.RepoInfo
import com.filezy.app.github.TokenStore
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread

/**
 * Pushes the contents of a folder to a GitHub repository as one commit.
 * Sign in (device flow or token) > choose the repository from the list (cards) > choose the folder > choose
 * what is NOT pushed (checklist, .gitignore files, own rules) > branch and what happens to the files already there
 * (add / update only, or mirror) > Check changes (nothing is sent yet) > Push.
 */
class GitHubPushActivity : AppCompatActivity(), GitHubPushRunner.Listener {

    companion object {
        const val EXTRA_FOLDER = "folder"
        const val EXTRA_PROJECT = "project"          // id of a saved project: open it and check right away
        const val EXTRA_NEW_PROJECT = "new_project"  // start the "New project" steps (name, folder, repository)
        private const val LARGE_PUSH = 500L * 1024 * 1024
        private const val MAX_LIST = 5000
    }

    private lateinit var prefs: Prefs
    private lateinit var accountText: TextView
    private lateinit var signInBtn: Button
    private lateinit var tokenBtn: Button
    private lateinit var signOutBtn: Button
    private lateinit var folderText: TextView
    private lateinit var chooseFolderBtn: Button
    private lateinit var repoText: TextView
    private lateinit var chooseRepoBtn: Button
    private lateinit var branchEt: EditText
    private lateinit var subdirEt: EditText
    private lateinit var modeGroup: RadioGroup
    private lateinit var modeAdd: RadioButton
    private lateinit var modeMirror: RadioButton
    private lateinit var messageEt: EditText
    private lateinit var checkBtn: Button
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var summary: TextView
    private lateinit var actions: View
    private lateinit var viewListBtn: Button
    private lateinit var pushBtn: Button
    private lateinit var openCommitBtn: Button
    private lateinit var historyBtn: Button
    private lateinit var pickBranchBtn: Button
    private lateinit var selectBtn: Button
    private lateinit var rulesBtn: Button
    private lateinit var useGitignoreCb: CheckBox
    private lateinit var skipJunkCb: CheckBox
    private lateinit var rulesInfo: TextView
    private lateinit var excludeSensitiveBtn: Button
    private lateinit var projectText: TextView
    private lateinit var projectsBtn: Button
    private lateinit var saveProjectBtn: Button

    private var token: String? = null
    private var login = ""
    private var folder: File? = null
    private var repoFull: String? = null
    private var plan: PushPlan? = null
    private var commitUrl: String? = null
    private var busy = false
    private var pushMode = false
    private var deviceDialog: AlertDialog? = null
    private var userRules = ""
    private var repoCache: List<RepoInfo>? = null
    private var autoMessage = ""
    private var currentProject: PushStore.Project? = null
    private var newProjectName: String? = null

    @Volatile
    private var cancelFlag = false

    @Volatile
    private var signInCancel = false

    private var lastProgressAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_github)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.tool_github)

        accountText = findViewById(R.id.ghAccount)
        signInBtn = findViewById(R.id.ghSignIn)
        tokenBtn = findViewById(R.id.ghToken)
        signOutBtn = findViewById(R.id.ghSignOut)
        folderText = findViewById(R.id.ghFolder)
        chooseFolderBtn = findViewById(R.id.ghChooseFolder)
        repoText = findViewById(R.id.ghRepo)
        chooseRepoBtn = findViewById(R.id.ghChooseRepo)
        branchEt = findViewById(R.id.ghBranch)
        subdirEt = findViewById(R.id.ghSubdir)
        modeGroup = findViewById(R.id.ghModeGroup)
        modeAdd = findViewById(R.id.ghModeAdd)
        modeMirror = findViewById(R.id.ghModeMirror)
        messageEt = findViewById(R.id.ghMessage)
        checkBtn = findViewById(R.id.ghCheck)
        status = findViewById(R.id.ghStatus)
        progress = findViewById(R.id.ghProgress)
        summary = findViewById(R.id.ghSummary)
        actions = findViewById(R.id.ghActions)
        viewListBtn = findViewById(R.id.ghViewList)
        pushBtn = findViewById(R.id.ghPush)
        openCommitBtn = findViewById(R.id.ghOpenCommit)
        historyBtn = findViewById(R.id.ghHistory)
        pickBranchBtn = findViewById(R.id.ghPickBranch)
        selectBtn = findViewById(R.id.ghSelect)
        rulesBtn = findViewById(R.id.ghRules)
        useGitignoreCb = findViewById(R.id.ghUseGitignore)
        skipJunkCb = findViewById(R.id.ghSkipJunk)
        rulesInfo = findViewById(R.id.ghRulesInfo)
        excludeSensitiveBtn = findViewById(R.id.ghExcludeSensitive)
        projectText = findViewById(R.id.ghProjectName)
        projectsBtn = findViewById(R.id.ghProjects)
        saveProjectBtn = findViewById(R.id.ghSaveProject)

        // restore the last choices
        val given = intent.getStringExtra(EXTRA_FOLDER) ?: prefs.ghFolder
        if (given.isNotEmpty() && File(given).isDirectory) folder = File(given)
        repoFull = prefs.ghRepo.ifEmpty { null }
        branchEt.setText(prefs.ghBranch)
        subdirEt.setText(prefs.ghSubdir)
        if (prefs.ghMode == 1) modeMirror.isChecked = true else modeAdd.isChecked = true
        messageEt.setText(getString(R.string.gh_default_message))
        autoMessage = messageEt.text.toString()
        useGitignoreCb.isChecked = prefs.ghUseGitignore
        skipJunkCb.isChecked = prefs.ghSkipJunk
        token = TokenStore.token(this)
        login = if (token != null) TokenStore.login(this) else ""

        branchEt.doAfterTextChanged { invalidatePlan() }
        subdirEt.doAfterTextChanged { invalidatePlan() }
        modeGroup.setOnCheckedChangeListener { _, _ -> invalidatePlan() }
        useGitignoreCb.setOnCheckedChangeListener { _, _ ->
            invalidatePlan()
            updateRulesInfo()
        }
        skipJunkCb.setOnCheckedChangeListener { _, _ ->
            invalidatePlan()
            updateRulesInfo()
        }
        historyBtn.setOnClickListener { showHistory() }
        projectsBtn.setOnClickListener { showProjects() }
        saveProjectBtn.setOnClickListener { saveProject() }
        pickBranchBtn.setOnClickListener { pickBranch() }
        selectBtn.setOnClickListener { selectItems() }
        rulesBtn.setOnClickListener { editRules() }
        excludeSensitiveBtn.setOnClickListener { excludeSensitive() }

        signInBtn.setOnClickListener { startSignIn() }
        tokenBtn.setOnClickListener { askToken() }
        signOutBtn.setOnClickListener { signOut() }
        chooseFolderBtn.setOnClickListener { chooseFolder() }
        chooseRepoBtn.setOnClickListener { chooseRepo() }
        checkBtn.setOnClickListener {
            if (busy) {
                if (pushMode) GitHubPushRunner.cancel() else cancelFlag = true
                setStatus(getString(R.string.gh_back_cancel))
            } else {
                startCheck()
            }
        }
        viewListBtn.setOnClickListener { showList() }
        pushBtn.setOnClickListener { confirmPush() }
        openCommitBtn.setOnClickListener {
            val url = commitUrl
            if (url != null) openUrl(url)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (busy && !pushMode) {
                    cancelFlag = true
                    setStatus(getString(R.string.gh_back_cancel))
                } else {
                    // a running push is NOT stopped by leaving: it continues in the background
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        updateAccountUi()
        updateFolderUi()
        updateRepoUi()

        // opened from a folder of the file manager that belongs to a saved project: use that project
        val projects = PushStore.projects(this)
        val extra = intent.getStringExtra(EXTRA_FOLDER)
        val match = if (extra != null) projects.firstOrNull { it.folder == extra } else null
        if (match != null) {
            applyProject(match, false)
        } else {
            currentProject = projects.firstOrNull { it.id == prefs.ghProject }
            updateProjectUi()
        }
        if (savedInstanceState == null) {
            val pid = intent.getStringExtra(EXTRA_PROJECT)
            val chosen = if (pid != null) projects.firstOrNull { it.id == pid } else null
            if (chosen != null) {
                applyProject(chosen, true)
            } else if (intent.getBooleanExtra(EXTRA_NEW_PROJECT, false)) {
                newProject(if (extra != null) File(extra) else null)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        GitHubPushRunner.setListener(this)
    }

    override fun onStop() {
        GitHubPushRunner.setListener(null)
        super.onStop()
    }

    override fun onDestroy() {
        cancelFlag = true
        signInCancel = true
        deviceDialog?.dismiss()
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    // ================================================================ small helpers

    private fun ui(block: () -> Unit) {
        runOnUiThread { if (!isFinishing && !isDestroyed) block() }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun errorText(e: Exception) = e.message ?: e.javaClass.simpleName

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            toast(url)
        }
    }

    private fun showError(text: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.tool_github)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun currentMode() = if (modeMirror.isChecked) PushMode.MIRROR else PushMode.ADD

    private fun setStatus(text: String) {
        status.text = text
        status.visibility = View.VISIBLE
    }

    private fun invalidatePlan() {
        plan = null
        summary.visibility = View.GONE
        actions.visibility = View.GONE
        openCommitBtn.visibility = View.GONE
        excludeSensitiveBtn.visibility = View.GONE
    }

    private fun savePrefs() {
        prefs.ghFolder = folder?.absolutePath ?: ""
        prefs.ghRepo = repoFull ?: ""
        prefs.ghBranch = branchEt.text.toString().trim()
        prefs.ghSubdir = subdirEt.text.toString().trim()
        prefs.ghMode = if (modeMirror.isChecked) 1 else 0
        prefs.ghUseGitignore = useGitignoreCb.isChecked
        prefs.ghSkipJunk = skipJunkCb.isChecked
    }

    // ================================================================ account

    private fun updateAccountUi() {
        val signedIn = token != null
        accountText.text = if (signedIn) {
            getString(R.string.gh_signed_in_as, login.ifEmpty { "GitHub" })
        } else {
            getString(R.string.gh_not_signed_in)
        }
        signInBtn.visibility = if (signedIn) View.GONE else View.VISIBLE
        tokenBtn.visibility = if (signedIn) View.GONE else View.VISIBLE
        signOutBtn.visibility = if (signedIn) View.VISIBLE else View.GONE
    }

    private fun signOut() {
        TokenStore.clear(this)
        token = null
        login = ""
        repoCache = null
        updateAccountUi()
        invalidatePlan()
        toast(R.string.gh_signed_out_toast)
    }

    private fun finishSignIn(tok: String, user: String) {
        deviceDialog?.dismiss()
        deviceDialog = null
        status.visibility = View.GONE
        token = tok
        login = user
        if (!TokenStore.save(this, tok, user)) {
            toast("Could not store the token securely; you will have to sign in again next time")
        }
        updateAccountUi()
    }

    private fun startSignIn() {
        val id = prefs.ghClientId.ifEmpty { GitHubAuth.DEFAULT_CLIENT_ID }
        if (id.isEmpty()) askClientId() else runDeviceFlow(id)
    }

    private fun askClientId() {
        val help = TextView(this)
        help.text = getString(R.string.gh_client_id_help)
        help.textSize = 13f
        val input = EditText(this)
        input.hint = getString(R.string.gh_client_id_hint)
        input.setSingleLine()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(help)
        box.addView(input)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gh_sign_in_title)
            .setView(box)
            .setPositiveButton(R.string.gh_continue) { _, _ ->
                val v = input.text.toString().trim()
                if (v.isNotEmpty()) {
                    prefs.ghClientId = v
                    runDeviceFlow(v)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun runDeviceFlow(clientId: String) {
        signInCancel = false
        setStatus(getString(R.string.gh_loading))
        thread {
            try {
                val code = GitHubAuth.requestCode(clientId)
                ui { showDeviceDialog(code) }
                val tok = GitHubAuth.waitForToken(clientId, code, { signInCancel })
                val user = GitHubApi(tok).userLogin()
                ui { finishSignIn(tok, user) }
            } catch (e: GhCancelled) {
                ui { status.visibility = View.GONE }
            } catch (e: Exception) {
                ui {
                    deviceDialog?.dismiss()
                    deviceDialog = null
                    status.visibility = View.GONE
                    showError(getString(R.string.gh_sign_in_failed, errorText(e)))
                }
            }
        }
    }

    private fun showDeviceDialog(code: GitHubAuth.DeviceCode) {
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gh_sign_in_title)
            .setMessage(getString(R.string.gh_device_message, code.userCode))
            .setPositiveButton(R.string.gh_copy_open, null)
            .setNegativeButton(R.string.cancel) { _, _ -> signInCancel = true }
            .setOnCancelListener { signInCancel = true }
            .create()
        deviceDialog = dlg
        dlg.show()
        // keep the dialog open when the button is tapped (the default would close it)
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("GitHub code", code.userCode))
            toast(R.string.gh_copied)
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.verificationUri)))
            } catch (e: ActivityNotFoundException) {
                toast(code.verificationUri)
            }
        }
    }

    private fun askToken() {
        val help = TextView(this)
        help.text = getString(R.string.gh_token_help)
        help.textSize = 13f
        val input = EditText(this)
        input.hint = getString(R.string.gh_token_hint)
        input.setSingleLine()
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(help)
        box.addView(input)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gh_token_title)
            .setView(box)
            .setPositiveButton(R.string.gh_continue) { _, _ ->
                val tok = input.text.toString().trim()
                if (tok.isNotEmpty()) verifyToken(tok)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun verifyToken(tok: String) {
        setStatus(getString(R.string.gh_loading))
        thread {
            try {
                val user = GitHubApi(tok).userLogin()
                ui { finishSignIn(tok, user) }
            } catch (e: Exception) {
                ui {
                    status.visibility = View.GONE
                    showError(getString(R.string.gh_sign_in_failed, errorText(e)))
                }
            }
        }
    }

    // ================================================================ folder and repository

    private fun updateFolderUi() {
        val f = folder
        folderText.text = f?.absolutePath ?: getString(R.string.gh_no_folder)
        userRules = if (f != null) PushStore.rules(this, f.absolutePath) else ""
        updateRulesInfo()
    }

    private fun updateRulesInfo() {
        val n = userRules.lines().count { it.isNotBlank() && !it.trim().startsWith("#") }
        val parts = ArrayList<String>()
        parts.add(if (n == 0) getString(R.string.gh_rules_none) else getString(R.string.gh_rules_count, n))
        val hasFile = folder?.let { File(it, ".gitignore").isFile } == true
        parts.add(getString(if (hasFile) R.string.gh_rules_gitignore_found else R.string.gh_rules_gitignore_missing))
        rulesInfo.text = parts.joinToString("  \u00B7  ")
    }

    private fun updateRepoUi() {
        repoText.text = repoFull ?: getString(R.string.gh_no_repo)
    }

    private fun chooseFolder() {
        val start = folder ?: Environment.getExternalStorageDirectory()
        FolderPicker.show(this, start, prefs.showHidden) { dir ->
            folder = dir
            updateFolderUi()
            invalidatePlan()
        }
    }

    private fun setRepo(full: String) {
        if (full != repoFull) {
            branchEt.setText("")
            subdirEt.setText("")
        }
        repoFull = full
        updateRepoUi()
        invalidatePlan()
    }

    private fun chooseRepo(forceReload: Boolean = false) {
        val tk = token
        if (tk == null) {
            toast(R.string.gh_need_signin)
            return
        }
        val cached = repoCache
        if (cached != null && !forceReload) {
            showRepoSheet(cached)
            return
        }
        setStatus(getString(R.string.gh_loading))
        thread {
            try {
                val list = GitHubApi(tk).repos()
                ui {
                    repoCache = list
                    status.visibility = View.GONE
                    showRepoSheet(list)
                }
            } catch (e: Exception) {
                ui {
                    status.visibility = View.GONE
                    handleFailure(e)
                }
            }
        }
    }

    private fun showRepoSheet(all: List<RepoInfo>) {
        GitHubRepoPicker.show(
            this, all, login, repoFull,
            linkedFolder = { name -> PushStore.link(this, name)?.folder?.takeIf { it.isNotEmpty() } },
            onPick = { onRepoPicked(it) },
            onNew = { askNewRepo() },
            onRefresh = { chooseRepo(true) },
            onCancel = { newProjectName = null }
        )
    }

    /** A repository was tapped in the list: bring back what was used for it last time, then ask which folder to push. */
    private fun onRepoPicked(r: RepoInfo) {
        val pn = newProjectName
        if (pn != null) {
            // "New project": the name and the folder are already chosen, the repository was the last step
            newProjectName = null
            setRepo(r.fullName)
            val dir = folder
            if (dir != null) storeProject(pn, dir, r.fullName)
            return
        }
        setRepo(r.fullName)
        val link = PushStore.link(this, r.fullName)
        if (link != null) {
            if (link.folder.isNotEmpty() && File(link.folder).isDirectory) {
                folder = File(link.folder)
                updateFolderUi()
            }
            branchEt.setText(link.branch)
            subdirEt.setText(link.subdir)
            if (link.mode == 1) modeMirror.isChecked = true else modeAdd.isChecked = true
        }
        toast(getString(R.string.gh_pick_folder_for, r.fullName))
        val start = folder ?: Environment.getExternalStorageDirectory()
        FolderPicker.show(this, start, prefs.showHidden) { dir ->
            folder = dir
            updateFolderUi()
            invalidatePlan()
        }
    }

    private fun pickBranch() {
        val tk = token
        if (tk == null) {
            toast(R.string.gh_need_signin)
            return
        }
        val full = repoFull
        if (full == null) {
            toast(R.string.gh_need_repo)
            return
        }
        setStatus(getString(R.string.gh_loading))
        thread {
            try {
                val api = GitHubApi(tk)
                val info = api.repo(full.substringBefore('/'), full.substringAfter('/'))
                val names = api.branches(info.owner, info.name, info.defaultBranch)
                ui {
                    status.visibility = View.GONE
                    val labels = names.map { if (it == info.defaultBranch) it + "  (default)" else it }.toTypedArray()
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.gh_branches)
                        .setItems(labels) { _, i -> branchEt.setText(if (names[i] == info.defaultBranch) "" else names[i]) }
                        .setNeutralButton(R.string.gh_new_branch) { _, _ ->
                            branchEt.setText("")
                            branchEt.requestFocus()
                            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                            imm.showSoftInput(branchEt, 0)
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            } catch (e: Exception) {
                ui {
                    status.visibility = View.GONE
                    handleFailure(e)
                }
            }
        }
    }

    private fun askNewRepo() {
        val tk = token ?: return
        val input = EditText(this)
        input.hint = getString(R.string.gh_repo_name_hint)
        input.setSingleLine()
        val desc = EditText(this)
        desc.hint = getString(R.string.gh_repo_desc_hint)
        desc.setSingleLine()
        val priv = CheckBox(this)
        priv.text = getString(R.string.gh_repo_private_check)
        priv.isChecked = true
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(input)
        box.addView(desc)
        box.addView(priv)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gh_new_repo)
            .setView(box)
            .setPositiveButton(R.string.gh_create) { _, _ ->
                val name = input.text.toString().trim()
                if (!Regex("^[A-Za-z0-9._-]+$").matches(name)) {
                    showError("Invalid repository name: $name")
                } else {
                    val isPrivate = priv.isChecked
                    setStatus(getString(R.string.gh_loading))
                    thread {
                        try {
                            val r = GitHubApi(tk).createRepo(name, isPrivate, desc.text.toString())
                            ui {
                                status.visibility = View.GONE
                                repoCache = null
                                onRepoPicked(r)
                            }
                        } catch (e: Exception) {
                            ui {
                                status.visibility = View.GONE
                                handleFailure(e)
                            }
                        }
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ================================================================ projects

    private fun updateProjectUi() {
        projectText.text = currentProject?.name ?: getString(R.string.gh_project_none)
    }

    private fun showProjects() {
        if (busy) return
        GitHubProjectPicker.show(
            this, currentProject?.id,
            onPick = { applyProject(it, true) },
            onNew = { newProject() },
            onRename = { renameProject(it) },
            onDeleted = { gone ->
                if (currentProject?.id == gone.id) {
                    currentProject = null
                    prefs.ghProject = ""
                    updateProjectUi()
                }
            }
        )
    }

    /** Fills the screen with the folder, repository, branch, sub-folder and mode of the project; optionally checks right away. */
    private fun applyProject(p: PushStore.Project, autoCheck: Boolean) {
        if (busy) return
        currentProject = p
        prefs.ghProject = p.id
        val f = File(p.folder)
        folder = if (f.isDirectory) f else null
        repoFull = p.repo
        branchEt.setText(p.branch)
        subdirEt.setText(p.subdir)
        if (p.mode == 1) modeMirror.isChecked = true else modeAdd.isChecked = true
        updateFolderUi()
        updateRepoUi()
        updateProjectUi()
        invalidatePlan()
        if (folder == null) {
            showError(getString(R.string.gh_project_folder_missing, p.folder))
            return
        }
        if (autoCheck) {
            if (token == null) toast(R.string.gh_need_signin) else startCheck()
        }
    }

    /** Saves the folder and repository that are chosen on the screen as a project. */
    private fun saveProject() {
        val dir = folder
        if (dir == null || !dir.isDirectory) {
            toast(R.string.gh_need_folder)
            return
        }
        val full = repoFull
        if (full == null) {
            toast(R.string.gh_need_repo)
            return
        }
        askProjectName(currentProject?.name ?: dir.name) { name -> storeProject(name, dir, full) }
    }

    private fun storeProject(name: String, dir: File, full: String) {
        // the same name means the same project: it is updated
        val same = PushStore.projects(this).firstOrNull { it.name.equals(name, ignoreCase = true) }
        val p = PushStore.Project(
            same?.id ?: java.util.UUID.randomUUID().toString(),
            name, dir.absolutePath, full,
            branchEt.text.toString().trim(), subdirEt.text.toString().trim(),
            if (modeMirror.isChecked) 1 else 0,
            same?.lastPush ?: 0L
        )
        PushStore.saveProject(this, p)
        currentProject = p
        prefs.ghProject = p.id
        updateProjectUi()
        toast(getString(R.string.gh_project_saved, name))
    }

    private fun renameProject(p: PushStore.Project) {
        askProjectName(p.name) { name ->
            val np = PushStore.Project(p.id, name, p.folder, p.repo, p.branch, p.subdir, p.mode, p.lastPush)
            PushStore.saveProject(this, np)
            if (currentProject?.id == p.id) {
                currentProject = np
                updateProjectUi()
            }
        }
    }

    private fun askProjectName(initial: String, onName: (String) -> Unit) {
        val input = EditText(this)
        input.setSingleLine()
        input.hint = getString(R.string.gh_project_name_hint)
        input.setText(initial)
        input.setSelection(input.text.length)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(input)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gh_project_name_title)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) onName(n)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Name > folder > repository, then it is in the list. */
    private fun newProject(fixedFolder: File? = null) {
        if (token == null) {
            toast(R.string.gh_need_signin)
            return
        }
        askProjectName(fixedFolder?.name ?: "") { name ->
            if (fixedFolder != null && fixedFolder.isDirectory) {
                // the folder is already known (opened from a folder): only the repository is missing
                folder = fixedFolder
                updateFolderUi()
                invalidatePlan()
                newProjectName = name
                toast(R.string.gh_project_step_repo)
                chooseRepo()
            } else {
                toast(R.string.gh_project_step_folder)
                val start = folder ?: Environment.getExternalStorageDirectory()
                FolderPicker.show(this, start, prefs.showHidden) { dir ->
                    folder = dir
                    updateFolderUi()
                    invalidatePlan()
                    newProjectName = name
                    toast(R.string.gh_project_step_repo)
                    chooseRepo()
                }
            }
        }
    }

    // ================================================================ what is pushed

    private fun needFolder(): File? {
        val dir = folder
        if (dir == null || !dir.isDirectory) {
            toast(R.string.gh_need_folder)
            return null
        }
        return dir
    }

    private fun setRules(text: String) {
        userRules = text
        folder?.let { PushStore.saveRules(this, it.absolutePath, text) }
        updateRulesInfo()
        invalidatePlan()
    }

    /** Checklist of the folders and files inside the chosen folder: unchecked ones are not pushed. */
    private fun selectItems() {
        val dir = needFolder() ?: return
        GitHubIgnoreUi.pickItems(this, dir, useGitignoreCb.isChecked, skipJunkCb.isChecked, userRules) { setRules(it) }
    }

    /** The rules as text, with presets and "Save as .gitignore". */
    private fun editRules() {
        val dir = needFolder() ?: return
        GitHubIgnoreUi.editRules(this, dir, useGitignoreCb.isChecked, userRules) { setRules(it) }
    }

    /** Adds the files that look like secrets to the person's rules and checks again. */
    private fun excludeSensitive() {
        val p = plan ?: return
        val sb = StringBuilder(userRules.trimEnd())
        for (rel in p.sensitive) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(GitIgnore.ruleFor(rel, false))
        }
        setRules(sb.toString())
        toast(R.string.gh_excluded_toast)
        startCheck()
    }

    private fun showHistory() {
        val all = PushStore.history(this)
        if (all.isEmpty()) {
            toast(R.string.gh_history_empty)
            return
        }
        val df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
        val labels = all.map { e ->
            e.repo + "  \u00B7  " + e.branch + "\n" + df.format(java.util.Date(e.time)) + "  \u00B7  " +
                getString(R.string.gh_history_files, e.uploaded, e.deleted) + "  \u00B7  " + e.sha.take(7)
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gh_history)
            .setItems(labels) { _, i -> if (all[i].url.isNotEmpty()) openUrl(all[i].url) }
            .setNeutralButton(R.string.gh_history_clear) { _, _ -> PushStore.clearHistory(this) }
            .setNegativeButton(android.R.string.ok, null)
            .show()
    }

    // ================================================================ check and push

    private fun handleFailure(e: Exception) {
        if (e is GhException && e.status == 401) {
            signOut()
        }
        showError(errorText(e))
    }

    private fun beginWork(text: String, push: Boolean = false) {
        busy = true
        pushMode = push
        cancelFlag = false
        invalidatePlan()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setStatus(text)
        progress.isIndeterminate = true
        progress.visibility = View.VISIBLE
        checkBtn.text = getString(R.string.cancel)
        for (v in listOf<View>(
            chooseFolderBtn, chooseRepoBtn, signInBtn, tokenBtn, signOutBtn,
            branchEt, subdirEt, messageEt, modeAdd, modeMirror,
            pickBranchBtn, selectBtn, rulesBtn, useGitignoreCb, skipJunkCb
        )) v.isEnabled = false
    }

    private fun endWork() {
        busy = false
        pushMode = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        progress.visibility = View.GONE
        checkBtn.text = getString(R.string.gh_check)
        for (v in listOf<View>(
            chooseFolderBtn, chooseRepoBtn, signInBtn, tokenBtn, signOutBtn,
            branchEt, subdirEt, messageEt, modeAdd, modeMirror,
            pickBranchBtn, selectBtn, rulesBtn, useGitignoreCb, skipJunkCb
        )) v.isEnabled = true
    }

    /** Called from the worker thread; forwards at most ~8 updates per second to the screen. */
    private fun reportProgress(text: String, done: Int, total: Int) {
        val now = System.currentTimeMillis()
        if (now - lastProgressAt < 120) return
        lastProgressAt = now
        ui {
            if (busy) {
                status.text = text
                if (total > 0) {
                    progress.isIndeterminate = false
                    progress.max = total
                    progress.progress = done
                } else {
                    progress.isIndeterminate = true
                }
            }
        }
    }

    private fun startCheck() {
        val tk = token
        if (tk == null) {
            toast(R.string.gh_need_signin)
            return
        }
        val dir = folder
        if (dir == null || !dir.isDirectory) {
            toast(R.string.gh_need_folder)
            return
        }
        val full = repoFull
        if (full == null) {
            toast(R.string.gh_need_repo)
            return
        }
        savePrefs()
        val mode = currentMode()
        val branch = branchEt.text.toString()
        val sub = subdirEt.text.toString()
        val ignore = IgnoreConfig(useGitignoreCb.isChecked, skipJunkCb.isChecked, userRules)
        beginWork(getString(R.string.gh_checking))
        thread {
            try {
                val api = GitHubApi(tk, isCancelled = { cancelFlag })
                val info = api.repo(full.substringBefore('/'), full.substringAfter('/'))
                val p = Pusher(api) { cancelFlag }.plan(info, branch, sub, mode, dir, ignore) { t, d, n -> reportProgress(t, d, n) }
                ui {
                    endWork()
                    status.visibility = View.GONE
                    showPlan(p, dir)
                }
            } catch (e: GhCancelled) {
                ui {
                    endWork()
                    status.visibility = View.GONE
                    toast(R.string.cancelled)
                }
            } catch (e: Exception) {
                ui {
                    endWork()
                    status.visibility = View.GONE
                    handleFailure(e)
                }
            }
        }
    }

    private fun targetText(p: PushPlan, dir: File?): String {
        val sb = StringBuilder()
        sb.append("Repository:  ").append(p.repo.fullName)
            .append(if (p.repo.isPrivate) "  (private)" else "  (public)").append('\n')
        sb.append("Branch:  ").append(p.branch)
        when {
            p.emptyRepo -> sb.append("  (empty repository: this will be its first commit)")
            p.newBranch -> sb.append("  (new branch, created from ").append(p.repo.defaultBranch).append(')')
        }
        sb.append('\n')
        sb.append("Folder in repository:  ").append(if (p.subdir.isEmpty()) "/ (top level)" else p.subdir + "/").append('\n')
        if (dir != null) sb.append("From:  ").append(dir.absolutePath).append('\n')
        sb.append("Mode:  ").append(
            if (p.mode == PushMode.MIRROR) getString(R.string.gh_mode_mirror) else getString(R.string.gh_mode_add)
        )
        return sb.toString()
    }

    private fun showPlan(p: PushPlan, dir: File) {
        plan = p
        val sb = StringBuilder()
        sb.append(targetText(p, dir)).append("\n\n")
        sb.append("Folder: ").append(p.localCount).append(" files, ")
            .append(Formatter.formatShortFileSize(this, p.localBytes)).append("\n\n")
        sb.append("New files:  ").append(p.added.size).append('\n')
        sb.append("Changed files:  ").append(p.changed.size).append('\n')
        sb.append("Unchanged (not uploaded):  ").append(p.unchanged).append('\n')
        if (p.ignoredCount > 0) sb.append(getString(R.string.gh_summary_ignored, p.ignoredCount)).append('\n')
        if (p.mode == PushMode.MIRROR) {
            sb.append("Deleted from the repository:  ").append(p.deleted.size).append('\n')
            if (p.kept > 0) sb.append(getString(R.string.gh_summary_kept, p.kept)).append('\n')
        } else {
            sb.append("Deleted from the repository:  0  (Add and update never deletes)\n")
        }
        if (p.skipped.isNotEmpty()) sb.append("Not pushed (see list):  ").append(p.skipped.size).append('\n')
        sb.append("Upload size:  ").append(Formatter.formatShortFileSize(this, p.uploadBytes))
        if (p.deleted.isNotEmpty()) {
            sb.append("\n\n").append(getString(R.string.gh_confirm_delete_warning, p.deleted.size).uppercase())
        }
        if (p.uploadBytes > LARGE_PUSH) {
            sb.append("\n\nThis is a very large push. GitHub may refuse it; consider pushing a smaller folder.")
        }
        if (p.sensitive.isNotEmpty()) {
            sb.append("\n\n").append(getString(R.string.gh_warn_sensitive, p.sensitive.size))
            for (x in p.sensitive.take(6)) sb.append("\n   ").append(x)
            if (p.sensitive.size > 6) sb.append("\n   ...")
        }
        if (p.bigFiles.isNotEmpty()) {
            sb.append("\n\n").append(getString(R.string.gh_warn_big, p.bigFiles.size))
        }
        if (p.isEmpty) sb.append("\n\n").append(getString(R.string.gh_nothing))
        summary.text = sb.toString()
        summary.visibility = View.VISIBLE
        actions.visibility = View.VISIBLE
        pushBtn.isEnabled = !p.isEmpty
        viewListBtn.isEnabled = p.added.isNotEmpty() || p.changed.isNotEmpty() || p.deleted.isNotEmpty() ||
            p.skipped.isNotEmpty() || p.ignoredList.isNotEmpty()
        openCommitBtn.visibility = View.GONE
        excludeSensitiveBtn.visibility = if (p.sensitive.isNotEmpty()) View.VISIBLE else View.GONE

        // a commit message that says what the push does (only while the person has not written their own)
        val typed = messageEt.text.toString().trim()
        if (typed.isEmpty() || typed == getString(R.string.gh_default_message) || typed == autoMessage) {
            autoMessage = autoCommitMessage(p)
            messageEt.setText(autoMessage)
        }
    }

    private fun autoCommitMessage(p: PushPlan): String {
        val parts = ArrayList<String>()
        if (p.added.isNotEmpty()) parts.add("add ${p.added.size}")
        if (p.changed.isNotEmpty()) parts.add("update ${p.changed.size}")
        if (p.deleted.isNotEmpty()) parts.add("remove ${p.deleted.size}")
        if (parts.isEmpty()) return getString(R.string.gh_default_message)
        return parts.joinToString(", ").replaceFirstChar { it.uppercase() } + " file(s) via Filezy"
    }

    private fun showList() {
        val p = plan ?: return
        val lines = ArrayList<String>()
        val secret = p.sensitive.toHashSet()
        val tag = getString(R.string.gh_list_secret)
        lines.add("+ new    ~ changed    - deleted    ! not pushed    x left out by rules")
        p.added.forEach { lines.add("+ " + it.path + (if (it.local.rel in secret) "   $tag" else "")) }
        p.changed.forEach { lines.add("~ " + it.path + (if (it.local.rel in secret) "   $tag" else "")) }
        p.deleted.forEach { lines.add("- $it") }
        p.skipped.forEach { lines.add("! $it") }
        p.ignoredList.forEach { lines.add("x $it") }
        if (p.ignoredCount > p.ignoredList.size) lines.add("x ... and ${p.ignoredCount - p.ignoredList.size} more left out")
        val shown = if (lines.size > MAX_LIST) {
            ArrayList(lines.subList(0, MAX_LIST)).also { it.add("... and ${lines.size - MAX_LIST} more") }
        } else {
            lines
        }
        val lv = ListView(this)
        lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shown)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gh_view_list)
            .setView(lv)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun confirmPush() {
        val p = plan ?: return
        val msg = StringBuilder(targetText(p, folder))
        msg.append("\n\n").append(p.added.size).append(" new, ").append(p.changed.size).append(" changed")
        if (p.mode == PushMode.MIRROR) msg.append(", ").append(p.deleted.size).append(" deleted")
        if (p.deleted.isNotEmpty()) {
            msg.append("\n\n").append(getString(R.string.gh_confirm_delete_warning, p.deleted.size).uppercase())
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gh_confirm_title)
            .setMessage(msg.toString())
            .setPositiveButton(R.string.gh_push) { _, _ -> startPush() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    private fun startPush() {
        val p = plan ?: return
        val tk = token ?: return
        val message = messageEt.text.toString()
        savePrefs()
        requestNotificationPermission()
        beginWork(getString(R.string.gh_pushing) + "  " + getString(R.string.gh_keep_open), push = true)
        GitHubPushRunner.start(applicationContext, tk, p, message)
        toast(R.string.gh_bg_hint)
    }

    // ---- GitHubPushRunner.Listener (main thread)

    override fun onProgress() {
        if (!GitHubPushRunner.running) return
        if (!busy) {
            // the screen was opened again while a push is running (for example from the notification)
            beginWork(getString(R.string.gh_pushing) + "  " + GitHubPushRunner.title, push = true)
        }
        status.text = GitHubPushRunner.text.ifEmpty { getString(R.string.gh_pushing) }
        val total = GitHubPushRunner.total
        if (total > 0) {
            progress.isIndeterminate = false
            progress.max = total
            progress.progress = GitHubPushRunner.done
        } else {
            progress.isIndeterminate = true
        }
    }

    override fun onFinished(outcome: GitHubPushRunner.Outcome) {
        endWork()
        status.visibility = View.GONE
        val r = outcome.result
        if (r != null) {
            plan = null
            actions.visibility = View.GONE
            commitUrl = r.commitUrl
            summary.text = getString(R.string.gh_pushed) + ": " + outcome.repoFull + " / " + outcome.branch + "\n" +
                r.uploaded + " file(s) uploaded, " + r.deleted + " deleted.\nCommit " + r.commitSha.take(7)
            summary.visibility = View.VISIBLE
            openCommitBtn.visibility = View.VISIBLE
        } else if (outcome.cancelled) {
            showError("Cancelled. The branch was not changed.")
        } else {
            val e = outcome.error
            if (e != null) handleFailure(e)
        }
    }
}
