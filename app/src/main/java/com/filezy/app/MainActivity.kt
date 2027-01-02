package com.filezy.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.text.format.Formatter
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.AdapterView
import android.widget.Button
import android.widget.CheckBox
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.ActionBar
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.ListPopupWindow
import androidx.appcompat.widget.SearchView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

private const val ARC = "arc://"

private const val TAB_HOME = 0
private const val TAB_FILES = 1
private const val TAB_TRANSFER = 2
private const val TAB_TOOLS = 3

/** Page.category values besides the [FileTypes] ones: a normal folder, or the recent files of every type. */
private const val NO_CATEGORY = -2
private const val ALL_FILES = -1

/** Where an action appears in the bottom sheet. */
private const val MAIN = 0
private const val QUICK = 1
private const val INFO = 2
private const val ARCHIVE_GROUP = 3
private const val MORE = 4
private const val DANGER = 5

/** Unpacked archive files (for viewing / copying / installing) are kept for reuse up to this many bytes. */
private const val ARC_CACHE_LIMIT = 1024L * 1024L * 1024L

/** An archive that is being browsed inside the main list. [prefix] is the current folder inside it ("" or "a/b/"). */
private class ArcSession(val file: File, val type: ArchiveType, var pw: String?, var items: List<ArchiveItem>) {
    var prefix = ""
}

/** Folder-picking mode: the normal file list with only "Cancel" and "Select" at the bottom. */
private class PickMode(val title: String, val returnDir: File, val onPick: (File) -> Unit)

private class ArcExtractMeta(val session: ArcSession, val only: Set<String>?, val dest: File, val strip: String)

class MainActivity : AppCompatActivity() {

    companion object {
        /** Opens this folder on start (used by "Show files" after a Wi-Fi Direct transfer). */
        const val EXTRA_OPEN_DIR = "open_dir"

        /** The temporary archive files of an earlier run are deleted once per process start. */
        private var arcSwept = false
    }

    /** [trailingIcon]/[onTrailing]: optional small button on the right side of the row (e.g. "Open with" next to "Open"). */
    private class SheetAction(
        val icon: Int,
        val label: String,
        val trailingIcon: Int = 0,
        val onTrailing: (() -> Unit)? = null,
        val group: Int = MAIN,
        val action: () -> Unit
    )

    private class Place(val label: String, val dir: File, val iconRes: Int, val right: String, val vol: Volumes.Vol? = null)

    private lateinit var prefs: Prefs
    // The list area of the homepage. On the single page there is one; on the "swipe" homepage there are two (left and
    // right page) and everything else (toolbar, menu, search, floating +, selection / paste bar) is shared.
    private inner class Page(val index: Int, root: View, startDir: File) {
        var dir: File = startDir
        var all: List<FileEntry> = emptyList()
        var query = ""
        var results: List<FileEntry>? = null
        var unreadable = false
        var viaRoot = false
        var arc: ArcSession? = null

        /** A [FileTypes] value or [ALL_FILES] while this page lists files by type instead of a folder. */
        var category = NO_CATEGORY

        /** Incremented for every listing request; results of older requests are ignored. */
        var gen = 0
        val view: View = root
        val recycler: RecyclerView = root.findViewById(R.id.recycler)
        val pathBar: LinearLayout = root.findViewById(R.id.pathBar)
        val pathScroll: HorizontalScrollView = root.findViewById(R.id.pathScroll)
        val emptyText: TextView = root.findViewById(R.id.emptyText)
        val swipe: androidx.swiperefreshlayout.widget.SwipeRefreshLayout = root.findViewById(R.id.swipeRefresh)
        val adapter: FileAdapter = FileAdapter(
            prefs,
            onClick = {
                activatePage(this)
                onItemClick(it)
            },
            onLongClick = {
                activatePage(this)
                onItemLongClick(it)
            },
            onIconClick = {
                activatePage(this)
                onIconClick(it)
            },
            onIconLongClick = {
                if (prefs.quickPeek && !it.isUp && arc == null && pick == null) QuickPeek.show(this@MainActivity, it)
            },
            onMore = {
                activatePage(this)
                onItemLongClick(it)
            }
        )
    }

    private val pages = ArrayList<Page>()
    private lateinit var page: Page
    private var homePager: ViewPager2? = null
    private var appliedHome = 0

    private val adapter: FileAdapter get() = page.adapter
    private val recycler: RecyclerView get() = page.recycler
    private val pathBar: LinearLayout get() = page.pathBar
    private val pathScroll: HorizontalScrollView get() = page.pathScroll
    private val emptyText: TextView get() = page.emptyText
    private lateinit var pasteBar: View
    private lateinit var pasteInfo: TextView
    private lateinit var selectionBar: View
    private lateinit var pickBar: View
    private lateinit var pickBanner: TextView
    private lateinit var permissionView: View
    private lateinit var contentView: View
    private lateinit var locationBtn: View
    private lateinit var taskBar: View
    private lateinit var taskTitle: TextView
    private lateinit var taskText: TextView
    private lateinit var taskProgress: ProgressBar
    private lateinit var taskPause: Button
    private lateinit var locationText: TextView
    private lateinit var bottomNav: View
    private var tab = TAB_HOME
    private var homeScreen: HomeScreen? = null

    /** The type chip above the file list: a [FileTypes] value, or -1 for all. */
    private var typeFilter = -1
    private val chipViews = LinkedHashMap<Int, TextView>()
    private var sortChip: TextView? = null

    private val storageRoot: File = Environment.getExternalStorageDirectory()
    private var currentDir: File
        get() = page.dir
        set(v) {
            page.dir = v
        }
    private var allEntries: List<FileEntry>
        get() = page.all
        set(v) {
            page.all = v
        }
    private var query: String
        get() = page.query
        set(v) {
            page.query = v
        }
    private var searchResults: List<FileEntry>?
        get() = page.results
        set(v) {
            page.results = v
        }
    private var searchItem: MenuItem? = null

    private var actionMode: ActionMode? = null
    private var clip: List<FileEntry> = emptyList()
    private var clipCut = false

    /** Set when the clipboard holds items that are still inside an archive (see [ArcClip]); [clip] then has their entries. */
    private var arcClip: ArcClip? = null
    private var archivePickMode = false
    private var arcSession: ArcSession?
        get() = page.arc
        set(v) {
            page.arc = v
        }
    private var pick: PickMode? = null
    private var appliedKey = ""
    private var unreadable: Boolean
        get() = page.unreadable
        set(v) {
            page.unreadable = v
        }

    // ================================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sweepOldArcFiles()
        prefs = Prefs(this)
        appliedKey = Appearance.key(prefs)

        // Settings > Homepage: when a two-list homepage is chosen, every normal start of the app opens it
        if (savedInstanceState == null && prefs.homeLayout in 1..2 && !intent.hasExtra(EXTRA_OPEN_DIR)) {
            if (hasAccess()) {
                openTwoListHome()
                return
            }
            redirectAfterAccess = true
        }

        val home = prefs.homeFolder
        var startDir = storageRoot
        if (home.isNotEmpty() && File(home).isDirectory) startDir = File(home)
        val openDir = if (savedInstanceState == null) intent.getStringExtra(EXTRA_OPEN_DIR) else null
        if (openDir != null && File(openDir).isDirectory) {
            startDir = File(openDir)
        } else if (prefs.homeLayout == 3 && File(prefs.homeDir1).isDirectory) {
            startDir = File(prefs.homeDir1)
        }
        if (!Browse.allowed(this, prefs, startDir)) startDir = storageRoot

        setContentView(R.layout.activity_main)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))

        val locView = layoutInflater.inflate(R.layout.toolbar_location, null)
        locationBtn = locView.findViewById(R.id.locationBtn)
        locationText = locView.findViewById(R.id.locationText)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowTitleEnabled(false)
            setDisplayShowCustomEnabled(true)
            setCustomView(
                locView,
                ActionBar.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.START or Gravity.CENTER_VERTICAL
                )
            )
        }
        locationBtn.setOnClickListener { showPlaces() }
        bottomNav = findViewById(R.id.bottomNav)

        pasteBar = findViewById(R.id.pasteBar)
        pasteInfo = findViewById(R.id.pasteInfo)
        selectionBar = findViewById(R.id.selectionBar)
        pickBar = findViewById(R.id.pickBar)
        pickBanner = findViewById(R.id.pickBanner)
        taskBar = findViewById(R.id.taskBar)
        taskTitle = findViewById(R.id.taskTitle)
        taskText = findViewById(R.id.taskText)
        taskProgress = findViewById(R.id.taskProgress)
        taskPause = findViewById(R.id.taskPause)
        permissionView = findViewById(R.id.permissionView)
        Motion.watch(pasteBar, selectionBar, pickBar, taskBar)
        contentView = findViewById(R.id.content)

        appliedHome = prefs.homeLayout
        if (prefs.homeLayout == 3) {
            setupSwipeHome(startDir)
        } else {
            val single = Page(0, findViewById(R.id.tabFiles), startDir)
            pages.add(single)
            page = single
            setupPage(single)
        }

        findViewById<View>(R.id.btnPaste).setOnClickListener { paste() }
        taskPause.setOnClickListener { JobQueue.togglePause() }
        findViewById<View>(R.id.taskCancel).setOnClickListener {
            if (prefs.abortConfirm) {
                MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.abort_confirm)
                    .setPositiveButton(R.string.yes) { _, _ -> JobQueue.cancelCurrent() }
                    .setNegativeButton(R.string.no, null)
                    .show()
            } else {
                JobQueue.cancelCurrent()
            }
        }
        findViewById<View>(R.id.btnCancelPaste).setOnClickListener { clearClip() }
        findViewById<View>(R.id.btnBasket).setOnClickListener { showBasket() }
        pasteInfo.setOnClickListener {
            if (arcClip != null) return@setOnClickListener // items inside an archive can only be copied out
            clipCut = !clipCut
            updatePasteInfo()
        }
        findViewById<View>(R.id.btnGrant).setOnClickListener { requestAccess() }
        findViewById<View>(R.id.pickCancel).setOnClickListener { cancelPick() }
        findViewById<View>(R.id.pickSelect).setOnClickListener { confirmPick() }
        findViewById<View>(R.id.selCopy).setOnClickListener {
            val s = arcSession
            if (s != null) arcCopyEntries(s, adapter.selectedEntries()) else setClip(adapter.selectedEntries(), false)
        }
        findViewById<View>(R.id.selCut).setOnClickListener { setClip(adapter.selectedEntries(), true) }
        findViewById<View>(R.id.selDelete).setOnClickListener {
            val s = arcSession
            if (s != null) confirmArcDelete(s, adapter.selectedEntries()) else confirmDelete(adapter.selectedEntries())
        }
        findViewById<View>(R.id.selMore).setOnClickListener {
            if (arcSession != null) showArcSheet(adapter.selectedEntries()) else showActionSheet(adapter.selectedEntries())
        }

        findViewById<View>(R.id.selCompress).setOnClickListener {
            val sel = adapter.selectedEntries()
            if (sel.isEmpty()) toast(R.string.pick_archive_hint) else showCompressDialog(sel)
        }
        findViewById<View>(R.id.selShare).setOnClickListener {
            val sel = adapter.selectedEntries()
            actionMode?.finish()
            shareItems(sel)
        }

        setupChips()
        setupHome()
        setupTransferAndTools()
        setupNavigation()
        val wantsFiles = openDir != null || prefs.homeLayout == 3 || home.isNotEmpty()
        showTab(savedInstanceState?.getInt("tab") ?: if (wantsFiles) TAB_FILES else TAB_HOME)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val parent = currentDir.parentFile
                val canGoUp = currentDir != storageRoot && parent != null &&
                    Browse.canGoUp(this@MainActivity, prefs, currentDir)
                when {
                    actionMode != null -> actionMode?.finish()
                    pick != null -> {
                        if (canGoUp && parent != null) open(parent) else cancelPick()
                    }
                    tab == TAB_TRANSFER || tab == TAB_TOOLS -> showTab(TAB_HOME)
                    tab == TAB_FILES && searchResults != null -> {
                        searchResults = null
                        applyFilter()
                    }
                    tab == TAB_FILES && searchItem?.isActionViewExpanded == true -> closeSearch()
                    tab == TAB_FILES && arcSession != null -> arcUp()
                    tab == TAB_FILES && page.category != NO_CATEGORY -> leaveCategory()
                    tab == TAB_FILES && prefs.backAction == 0 -> {
                        if (canGoUp && parent != null) open(parent) else showTab(TAB_HOME)
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        Updater.autoCheck(this, prefs)
        if (Appearance.key(prefs) != appliedKey) {
            recreate()
            return
        }
        if (prefs.homeLayout != appliedHome) {
            // Settings > Homepage was changed
            if (prefs.homeLayout in 1..2) openTwoListHome() else recreate()
            return
        }
        syncArchiveSettings()
        checkAccess()
        JobQueue.setListener(jobListener)
        registerVolumeReceiver()
        if (!bgSynced) {
            bgSynced = true
            // after the first screen is drawn, so they do not slow the start
            window.decorView.postDelayed({
                FolderWatch.sync(this)
                AutomationScheduler.sync(this)
            }, 600)
        }
    }

    override fun onPause() {
        super.onPause()
        unregisterVolumeReceiver()
        JobQueue.setListener(null)
        if (pages.size == 2) {
            prefs.homeDir1 = pages[0].dir.absolutePath
            prefs.homeDir2 = pages[1].dir.absolutePath
        }
    }

    private val jobListener = object : JobQueue.Listener {
        override fun onChanged() {
            updateTaskBar()
        }

        override fun onFinished(task: JobQueue.Task) {
            handleFinished(task)
        }
    }

    // ================================================================ pages

    private fun setupPage(pg: Page) {
        pg.swipe.setOnRefreshListener {
            activatePage(pg)
            refresh(pg)
        }
        pg.adapter.tileFolders = true
        pg.recycler.adapter = pg.adapter
        pg.recycler.addItemDecoration(SectionHeaders(pg.adapter))
        // rows have a fixed size inside their parent and are very cheap to re-create: keep more of them around
        pg.recycler.setHasFixedSize(true)
        pg.recycler.setItemViewCacheSize(12)
        pg.recycler.recycledViewPool.setMaxRecycledViews(0, 24)
        pg.recycler.recycledViewPool.setMaxRecycledViews(1, 40)
        pg.recycler.recycledViewPool.setMaxRecycledViews(2, 24)
        pg.recycler.recycledViewPool.setMaxRecycledViews(FileAdapter.TYPE_FOLDER, 24)
    }

    private class PageHolder(val frame: FrameLayout) : RecyclerView.ViewHolder(frame)

    /** The "swipe" homepage: two ordinary homepages (left / right), swipe sideways to switch. */
    private fun setupSwipeHome(firstDir: File) {
        val pager = findViewById<ViewPager2>(R.id.homePager)
        homePager = pager
        findViewById<View>(R.id.pathScroll).visibility = View.GONE
        findViewById<View>(R.id.listFrame).visibility = View.GONE
        pager.visibility = View.VISIBLE
        val d2 = if (File(prefs.homeDir2).isDirectory && Browse.allowed(this, prefs, File(prefs.homeDir2))) File(prefs.homeDir2) else storageRoot
        for (i in 0..1) {
            val v = layoutInflater.inflate(R.layout.page_home, null)
            v.isSaveFromParentEnabled = false
            val pg = Page(i, v, if (i == 0) firstDir else d2)
            pages.add(pg)
            setupPage(pg)
        }
        page = pages[0]
        pager.offscreenPageLimit = 1
        pager.adapter = object : RecyclerView.Adapter<PageHolder>() {
            override fun getItemCount(): Int = 2

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
                val f = FrameLayout(parent.context)
                f.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                return PageHolder(f)
            }

            override fun onBindViewHolder(holder: PageHolder, position: Int) {
                val v = pages[position].view
                (v.parent as? ViewGroup)?.removeView(v)
                holder.frame.removeAllViews()
                holder.frame.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                onPageChosen(position)
            }
        })
    }

    /** The user swiped to another page (or tapped something on it): it becomes the page the toolbar and menus work on. */
    private fun onPageChosen(i: Int) {
        if (i !in pages.indices || pages[i] === page) return
        actionMode?.finish()
        closeSearch()
        page = pages[i]
        updateLocation(page)
        invalidateOptionsMenu()
    }

    private fun activatePage(pg: Page) {
        if (page === pg) return
        val pager = homePager
        if (pager != null) pager.setCurrentItem(pg.index, false) else onPageChosen(pg.index)
    }

    private fun updateLocation(pg: Page) {
        if (pg !== page) return
        val a = pg.arc
        locationText.text = when {
            a != null -> a.file.name
            pg.category != NO_CATEGORY -> categoryTitle(pg.category)
            pg.dir == storageRoot -> getString(R.string.device_storage)
            pg.dir.parentFile == null -> "ROOT"
            !prefs.rootMode && Volumes.removable(this).any { it.dir.absolutePath == pg.dir.absolutePath } ->
                Volumes.removable(this).first { it.dir.absolutePath == pg.dir.absolutePath }.label
            else -> pg.dir.name
        }
    }

    private fun updateTaskBar() {
        val t = JobQueue.current()
        if (t == null) {
            taskBar.visibility = View.GONE
            return
        }
        taskBar.visibility = View.VISIBLE
        val queued = JobQueue.queuedCount()
        taskTitle.text = t.title + (if (t.job.paused) " (" + getString(R.string.paused) + ")" else "") +
            (if (queued > 0) "   +$queued" else "")
        taskText.text = t.text
        findViewById<TextView>(R.id.taskStats).apply {
            text = t.stats
            visibility = if (t.stats.isEmpty()) View.GONE else View.VISIBLE
        }
        if (t.percent >= 0) {
            taskProgress.isIndeterminate = false
            taskProgress.progress = t.percent
        } else {
            taskProgress.isIndeterminate = !t.job.paused
        }
        taskPause.text = getString(if (t.job.paused) R.string.resume else R.string.pause)
        taskPause.visibility = if (t.canPause) View.VISIBLE else View.GONE
    }

    private fun handleFinished(task: JobQueue.Task) {
        val err = task.error
        val meta = task.meta
        if (err is CancelledException) {
            toast(R.string.cancelled)
            refresh()
            return
        }
        if (meta is ExtractMeta && (err is PasswordRequired || err is WrongPassword)) {
            if (!meta.existed) meta.dest.deleteRecursively()
            askPassword(err is WrongPassword) { extractFlow(meta.arc, meta.type, meta.dest, it, meta.joined) }
            return
        }
        if (meta is ArcExtractMeta && (err is PasswordRequired || err is WrongPassword)) {
            askPassword(err is WrongPassword) {
                meta.session.pw = it
                arcExtractJob(meta.session, meta.only, meta.dest, meta.strip)
            }
            return
        }
        if (meta is ArcPasteMeta && (err is PasswordRequired || err is WrongPassword)) {
            askPassword(err is WrongPassword) {
                meta.clip.pw = it
                enqueueArcPaste(meta.clip, meta.dest, meta.decisions)
            }
            return
        }
        if (meta is ExtractMeta && err != null && !meta.joined && looksDamaged(err)) {
            offerRecovery(meta.arc, meta.type, err.message ?: err.javaClass.simpleName)
            refresh()
            return
        }
        if (meta is CloneMeta && err != null && GitCloner.isAuthError(err)) {
            askCloneLogin(meta)
            return
        }
        if (err != null) {
            showError(err)
            refresh()
            return
        }
        when (task.kind) {
            "recover" -> (task.result as? RecoveryReport)?.let { showRecoveryResult(it) }
            "sharezip" -> (task.result as? File)?.let { shareFiles(listOf(it.toEntry())) }
            "clone" -> (task.result as? CloneResult)?.let { r ->
                val msg = if (r.empty) getString(R.string.git_cloned_empty) else getString(R.string.git_cloned, r.branch, r.commit, r.files)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
            "paste", "delete" -> if (((task.result as? Int) ?: 0) > 0) toast(R.string.some_failed)
            "extract" -> toast(R.string.extracted)
            "compress" -> {
                toast(R.string.compressed)
            }
            "join" -> toast(R.string.joined)
            JobQueue.KIND_CONVERT -> toast(R.string.task_done)
        }
        refresh()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    private fun syncArchiveSettings() {
        val names = SettingsSchema.ZIP_CHARSETS
        Archives.zipCharset = try {
            Charset.forName(names[prefs.zipCharset.coerceIn(0, names.size - 1)])
        } catch (e: Exception) {
            Charsets.UTF_8
        }
        Archives.sevenZLzma2 = prefs.sevenZMethod == 0
    }

    /** Set when the two-list homepage should open as soon as the storage permission has been granted. */
    private var redirectAfterAccess = false

    private fun openTwoListHome() {
        startActivity(
            Intent(this, DualPaneActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
        overridePendingTransition(0, 0)
        finish()
    }

    private fun checkAccess() {
        val ok = hasAccess()
        if (ok && redirectAfterAccess && prefs.homeLayout in 1..2) {
            redirectAfterAccess = false
            openTwoListHome()
            return
        }
        permissionView.visibility = if (ok) View.GONE else View.VISIBLE
        contentView.visibility = if (ok) View.VISIBLE else View.GONE
        if (ok) refresh()
    }

    /** Is root allowed for this path, for reading or writing, according to the ROOT settings? */
    private fun rootAllowed(path: String, write: Boolean): Boolean {
        if (!prefs.rootMode) return false
        if (write && !prefs.rootFileOps) return false
        val p = path.replace('\\', '/')
        if (!prefs.rootAndroidData && (p.contains("/Android/data") || p.contains("/Android/obb"))) return false
        return true
    }

    // ================================================================ menus

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        val item = menu.findItem(R.id.action_search)
        searchItem = item
        val sv = item.actionView as SearchView
        sv.queryHint = getString(R.string.search_hint)
        sv.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String?): Boolean {
                query = newText ?: ""
                searchResults = null
                applyFilter()
                return true
            }

            override fun onQueryTextSubmit(q: String?): Boolean {
                val t = q?.trim().orEmpty()
                if (arcSession != null || page.category != NO_CATEGORY) {
                    sv.clearFocus()
                } else if (t.isNotEmpty()) {
                    sv.clearFocus()
                    deepSearch(t)
                }
                return true
            }
        })
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                Motion.reveal(sv)
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                query = ""
                searchResults = null
                applyFilter()
                return true
            }
        })
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_hidden)?.isChecked = prefs.showHidden
        val inArc = arcSession != null
        val noFolder = inArc || page.category != NO_CATEGORY
        menu.findItem(R.id.action_new_folder)?.isVisible = !noFolder
        menu.findItem(R.id.action_new_file)?.isVisible = !noFolder
        menu.findItem(R.id.action_extract_all)?.isVisible = inArc
        if (pick != null) {
            menu.findItem(R.id.action_new_folder)?.isVisible = false
            menu.findItem(R.id.action_new_file)?.isVisible = false
            menu.findItem(R.id.action_tools)?.isVisible = false
            menu.findItem(R.id.action_settings)?.isVisible = false
        }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> goUp()
            R.id.action_view_mode -> {
                prefs.listMode = (prefs.listMode + 1) % 3
                refresh()
            }
            R.id.action_new_folder -> askText(R.string.new_folder, "") { name -> createItem(name, true) }
            R.id.action_new_file -> askText(R.string.new_file, "New file.txt") { name -> createItem(name, false) }
            R.id.action_extract_all -> arcExtractAll()
            R.id.action_sort -> showSortDialog()
            R.id.action_hidden -> {
                prefs.showHidden = !prefs.showHidden
                item.isChecked = prefs.showHidden
                refresh()
            }
            R.id.action_refresh -> refresh()
            R.id.action_tools -> showTab(TAB_TOOLS)
            R.id.action_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    /** Selection mode: top bar shows the count + "select all"; actions live in the bottom bar. */
    private val actionCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menuInflater.inflate(R.menu.selection_menu, menu)
            styleSelectionBar(arcSession != null)
            selectionBar.visibility = View.VISIBLE
            pasteBar.visibility = View.GONE
            bottomNav.visibility = View.GONE
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            return false
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            when (item.itemId) {
                R.id.action_select_all -> {
                    adapter.selectAll()
                    updateSelectionTitle()
                }
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            adapter.clearSelection()
            actionMode = null
            archivePickMode = false
            styleSelectionBar(false)
            selectionBar.visibility = View.GONE
            bottomNav.visibility = if (pick == null) View.VISIBLE else View.GONE
            updatePasteBar()
        }
    }

    // ================================================================ tabs

    private fun setupNavigation() {
        findViewById<View>(R.id.navHome).setOnClickListener { showTab(TAB_HOME) }
        findViewById<View>(R.id.navFiles).setOnClickListener {
            if (tab == TAB_FILES && (page.category != NO_CATEGORY || arcSession != null)) open(currentDir) else showTab(TAB_FILES)
        }
        findViewById<View>(R.id.navTransfer).setOnClickListener { showTab(TAB_TRANSFER) }
        findViewById<View>(R.id.navTools).setOnClickListener { showTab(TAB_TOOLS) }
        findViewById<View>(R.id.navCreate).setOnClickListener { showCreateSheet() }
    }

    private fun showTab(which: Int) {
        val changed = tab != which
        tab = which
        val screens = intArrayOf(R.id.tabHome, R.id.tabFiles, R.id.tabTransfer, R.id.tabTools)
        screens.forEachIndexed { i, id -> findViewById<View>(id).visibility = if (i == which) View.VISIBLE else View.GONE }
        if (changed) Motion.enter(findViewById(screens[which]), dy = 18f)
        val buttons = intArrayOf(R.id.navHome, R.id.navFiles, R.id.navTransfer, R.id.navTools)
        val order = intArrayOf(TAB_HOME, TAB_FILES, TAB_TRANSFER, TAB_TOOLS)
        buttons.forEachIndexed { i, id ->
            val button = findViewById<View>(id)
            button.isSelected = order[i] == which
            if (changed && button.isSelected) Motion.pop(button)
        }
        updatePasteBar()
        if (which == TAB_HOME && hasAccess()) homeScreen?.refresh()
        if (which == TAB_TRANSFER) updateServerState()
    }

    private fun setupHome() {
        val root = findViewById<View>(R.id.tabHome)
        homeScreen = HomeScreen(this, root, prefs, onFile = { openEntry(it) }, onFileMenu = { showActionSheet(listOf(it)) })
        root.findViewById<View>(R.id.homeSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        root.findViewById<View>(R.id.homeSearch).setOnClickListener {
            open(storageRoot)
            recycler.post { searchItem?.expandActionView() }
        }
        root.findViewById<View>(R.id.homeClean).setOnClickListener {
            startActivity(Intent(this, JunkCleanerActivity::class.java))
        }
        root.findViewById<View>(R.id.homeSeeAll).setOnClickListener { openCategory(ALL_FILES) }
        val categories = mapOf(
            R.id.catImages to FileTypes.IMAGE,
            R.id.catVideos to FileTypes.VIDEO,
            R.id.catAudio to FileTypes.AUDIO,
            R.id.catDocs to FileTypes.DOC,
            R.id.catApks to FileTypes.APK,
            R.id.catArchives to FileTypes.ARCHIVE
        )
        for ((id, category) in categories) root.findViewById<View>(id).setOnClickListener { openCategory(category) }
    }

    private fun setupTransferAndTools() {
        fun on(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }
        fun wifi(role: String) = startActivity(
            Intent(this, WifiDirectActivity::class.java).putExtra(WifiDirectActivity.EXTRA_ROLE, role)
        )
        on(R.id.trSend) { wifi("send") }
        on(R.id.trReceive) { wifi("receive") }
        on(R.id.trServer) {
            val i = Intent(this, HttpServerActivity::class.java)
            if (!WebHost.running) i.putExtra(HttpServerActivity.EXTRA_ROOT, currentDir.absolutePath)
            startActivity(i)
        }
        on(R.id.trDrive) { startActivity(Intent(this, DriveBackupActivity::class.java)) }
        on(R.id.trGithub) { startActivity(Intent(this, GitHubProjectsActivity::class.java)) }
        on(R.id.toolJunk) { startActivity(Intent(this, JunkCleanerActivity::class.java)) }
        on(R.id.toolDup) {
            startActivity(
                Intent(this, DuplicateFinderActivity::class.java)
                    .putExtra(DuplicateFinderActivity.EXTRA_ROOT, currentDir.absolutePath)
            )
        }
        on(R.id.toolApk) { startActivity(Intent(this, ApkManagerActivity::class.java)) }
        on(R.id.toolCompare) { startCompare() }
        on(R.id.toolDual) {
            startActivity(
                Intent(this, DualPaneActivity::class.java)
                    .putExtra(DualPaneActivity.EXTRA_AS_TOOL, true)
                    .putExtra(DualPaneActivity.EXTRA_DIR, currentDir.absolutePath)
            )
        }
        on(R.id.toolAuto) { startActivity(Intent(this, AutomationActivity::class.java)) }
        on(R.id.toolRemote) { startActivity(Intent(this, RemoteActivity::class.java)) }
        on(R.id.toolPdf) { startActivity(Intent(this, PdfToolsActivity::class.java)) }
        on(R.id.toolTrash) { startActivity(Intent(this, TrashActivity::class.java)) }
        on(R.id.toolConvert) { startActivity(Intent(this, com.filezy.app.convert.ConvertActivity::class.java)) }
    }

    private fun updateServerState() {
        findViewById<TextView>(R.id.trServerState).text =
            if (WebHost.running) getString(R.string.server_running, WebHost.root?.name ?: "") else getString(R.string.transfer_server_off)
    }

    // ================================================================ type chips and categories

    private fun setupChips() {
        val row = findViewById<LinearLayout>(R.id.chips)
        row.removeAllViews()
        chipViews.clear()
        fun chip(label: String, onClick: () -> Unit): TextView {
            val c = TextView(this).apply {
                text = label
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColorStateList(this@MainActivity, R.color.fz_chip_text))
                setBackgroundResource(R.drawable.bg_chip)
                setPadding(dp(14), 0, dp(14), 0)
                setOnClickListener { onClick() }
            }
            row.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })
            return c
        }
        val types = listOf(
            -1 to R.string.chip_all,
            FileTypes.ARCHIVE to R.string.chip_archives,
            FileTypes.IMAGE to R.string.chip_images,
            FileTypes.APK to R.string.chip_apk,
            FileTypes.DOC to R.string.chip_docs,
            FileTypes.VIDEO to R.string.chip_video,
            FileTypes.AUDIO to R.string.chip_audio
        )
        for ((type, label) in types) {
            chipViews[type] = chip(getString(label)) { chooseType(type) }
        }
        sortChip = chip("") { showSortDialog() }
        chooseType(-1, false)
        updateSortChip()
    }

    private fun chooseType(type: Int, apply: Boolean = true) {
        typeFilter = type
        chipViews.forEach { (key, view) -> view.isSelected = key == type }
        if (apply) pages.forEach { applyFilter(it) }
    }

    private fun updateSortChip() {
        val names = resources.getStringArray(R.array.sort_options)
        val name = names[prefs.sortMode.coerceIn(0, names.size - 1)]
        sortChip?.text = (if (prefs.sortDesc) "↓ " else "↑ ") + name
    }

    private fun typeFiltered(list: List<FileEntry>): List<FileEntry> =
        if (typeFilter < 0) list else list.filter { !it.isDir && FileTypes.of(it) == typeFilter }

    private fun categoryTitle(category: Int): String = getString(
        when (category) {
            FileTypes.IMAGE -> R.string.cat_images
            FileTypes.VIDEO -> R.string.cat_videos
            FileTypes.AUDIO -> R.string.cat_audio
            FileTypes.DOC -> R.string.cat_docs
            FileTypes.APK -> R.string.cat_apks
            FileTypes.ARCHIVE -> R.string.cat_archives
            else -> R.string.home_recent
        }
    )

    private fun openCategory(category: Int) {
        if (!hasAccess()) return
        actionMode?.finish()
        closeSearch()
        query = ""
        searchResults = null
        arcSession = null
        chooseType(-1, false)
        page.category = category
        allEntries = emptyList()
        applyFilter()
        emptyText.visibility = View.GONE
        showTab(TAB_FILES)
        invalidateOptionsMenu()
        refresh(page)
    }

    private fun leaveCategory() {
        page.category = NO_CATEGORY
        invalidateOptionsMenu()
        showTab(TAB_HOME)
        refresh(page)
    }

    // ================================================================ create

    private fun showCreateSheet() {
        // new items go into the folder that is on screen
        fun inFolder(action: () -> Unit) {
            if (tab != TAB_FILES || page.category != NO_CATEGORY || arcSession != null) open(currentDir)
            action()
        }
        val actions = listOf(
            SheetAction(R.drawable.ic_fab_folder, getString(R.string.new_folder)) {
                inFolder { askText(R.string.new_folder, "") { name -> createItem(name, true) } }
            },
            SheetAction(R.drawable.ic_fab_file, getString(R.string.new_file)) {
                inFolder { askText(R.string.new_file, "New file.txt") { name -> createItem(name, false) } }
            },
            SheetAction(R.drawable.ic_archive, getString(R.string.new_archive)) { inFolder { startArchivePick() } },
            SheetAction(R.drawable.ic_branch, getString(R.string.git_clone)) { inFolder { showCloneDialog() } }
        )
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_actions, null)
        view.findViewById<View>(R.id.sheetIcon).visibility = View.GONE
        view.findViewById<TextView>(R.id.sheetTitle).text = getString(R.string.create_title)
        view.findViewById<TextView>(R.id.sheetSub).text = currentDir.absolutePath
        val list = view.findViewById<LinearLayout>(R.id.sheetList)
        actions.forEach { addSheetRow(dialog, list, it) }
        showSheet(dialog, view)
    }

    // ================================================================ browsing

    private fun closeSearch() {
        searchItem?.collapseActionView()
    }

    private fun open(dir: File) {
        // without root there is nothing outside the internal storage and the drives
        if (!Browse.allowed(this, prefs, dir)) {
            toast(R.string.browse_needs_root)
            return
        }
        if (arcSession != null) {
            arcSession = null
            invalidateOptionsMenu()
        }
        closeSearch()
        query = ""
        searchResults = null
        if (page.category != NO_CATEGORY) {
            page.category = NO_CATEGORY
            invalidateOptionsMenu()
        }
        if (dir != currentDir) {
            chooseType(-1, false)
            Motion.enter(recycler, dy = 16f)
        }
        currentDir = dir
        showTab(TAB_FILES)
        refresh(page)
    }

    private fun gridSpan(): Int {
        val dm = resources.displayMetrics
        return maxOf(3, (dm.widthPixels / dm.density / 100f).toInt())
    }

    private fun tileSpan(): Int {
        val dm = resources.displayMetrics
        return maxOf(2, (dm.widthPixels / dm.density / 190f).toInt())
    }

    private fun applyListMode(pg: Page = page) {
        pg.adapter.refreshPrefs()
        val rv = pg.recycler
        val lm = rv.layoutManager
        val mode = prefs.listMode
        // detailed: folders as tiles next to each other; grid: everything as cells; compact: plain rows
        val span = when (mode) {
            2 -> gridSpan()
            0 -> tileSpan()
            else -> 1
        }
        if (span == 1) {
            if (lm == null || lm is GridLayoutManager) rv.layoutManager = LinearLayoutManager(this)
        } else {
            val grid = lm as? GridLayoutManager ?: GridLayoutManager(this, span).also { rv.layoutManager = it }
            grid.spanCount = span
            grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (mode == 2 || pg.adapter.getItemViewType(position) == FileAdapter.TYPE_FOLDER) 1 else span
            }
        }
        if (prefs.animations) {
            if (rv.itemAnimator == null) {
                // no cross-fade when a row is rebound (icons / counts arrive later): it only costs frames
                rv.itemAnimator = DefaultItemAnimator().apply { supportsChangeAnimations = false }
            }
        } else {
            rv.itemAnimator = null
        }
    }

    /** Reloads every page (one on the single homepage, two on the swipe homepage). */
    private fun refresh() {
        for (pg in pages) refresh(pg)
        updateSortChip()
        if (tab == TAB_HOME && hasAccess()) homeScreen?.refresh()
    }

    private fun refresh(pg: Page) {
        applyListMode(pg)
        val arcNow = pg.arc
        if (arcNow != null) {
            pg.gen++
            pg.unreadable = false
            // inside an archive everything is shown, also names that start with "."
            applyEntries(sortedFor(arcEntries(arcNow), showAll = true), true, pg)
            return
        }
        if (pg.category != NO_CATEGORY) {
            val category = pg.category
            val request = ++pg.gen
            pg.unreadable = false
            updatePathBar(pg)
            thread(name = "category") {
                val files = Library.files(applicationContext, category, prefs.showHidden)
                runOnUiThread {
                    if (isDestroyed || request != pg.gen || category != pg.category || pg.arc != null) return@runOnUiThread
                    applyEntries(files, true, pg)
                }
            }
            return
        }
        val dir = pg.dir
        val gen = ++pg.gen
        // the path bar can change right away; reading and sorting the folder happens off the UI thread
        updatePathBar(pg)
        thread(name = "listing") {
            var entries: List<FileEntry>? = null
            var failed = false
            var usedRoot = false
            val local = dir.listFiles()
            if (local == null && rootAllowed(dir.absolutePath, false)) {
                usedRoot = true
                val list = RootShell.list(dir.absolutePath)
                failed = list == null
                entries = list
            } else {
                failed = local == null
                entries = local?.map { it.toEntry() }
            }
            val sorted = sortedFor(entries ?: emptyList())
            runOnUiThread {
                if (isDestroyed || gen != pg.gen || dir != pg.dir || pg.arc != null) return@runOnUiThread
                pg.unreadable = failed
                pg.viaRoot = usedRoot
                applyEntries(sorted, true, pg)
            }
        }
    }

    /** Hides hidden files (unless shown) and sorts folders first, using the sort settings. */
    private fun sortedFor(list: List<FileEntry>, showAll: Boolean = false): List<FileEntry> {
        val visible = if (showAll || prefs.showHidden) list else list.filter { !it.name.startsWith(".") }
        val base: Comparator<FileEntry> = when (prefs.sortMode) {
            1 -> compareByDescending<FileEntry> { it.size }
            2 -> compareByDescending<FileEntry> { it.modified }
            3 -> compareBy<FileEntry> { it.ext }.thenBy { it.nameLower }
            else -> compareBy<FileEntry> { it.nameLower }
        }
        val cmp: Comparator<FileEntry> = if (prefs.sortDesc) base.reversed() else base
        return visible.sortedWith(compareBy<FileEntry> { !it.isDir }.then(cmp))
    }

    private fun applyEntries(list: List<FileEntry>, alreadySorted: Boolean = false, pg: Page = page) {
        pg.swipe.isRefreshing = false
        pg.results = null
        pg.all = if (alreadySorted) list else sortedFor(list)
        applyFilter(pg)
        updatePathBar(pg)
    }

    private fun applyFilter(pg: Page = page) {
        if (pg === page) actionMode?.finish()
        pg.emptyText.setText(if (pg.unreadable) R.string.cannot_read else R.string.empty_folder)
        // say why root could not read it
        if (pg.unreadable && pg.viaRoot && RootShell.lastError.isNotEmpty()) {
            pg.emptyText.text = getString(R.string.cannot_read_root, RootShell.lastError)
        }
        val res = pg.results
        if (res != null) {
            val up = upEntry(pg)
            val shown = typeFiltered(res)
            pg.adapter.submit(if (up != null) listOf(up) + shown else shown, true)
            pg.emptyText.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            return
        }
        val list = typeFiltered(if (pg.query.isBlank()) pg.all else pg.all.filter { it.name.contains(pg.query, ignoreCase = true) })
        val up = if (pg.query.isBlank()) upEntry(pg) else null
        // files listed by type come from many folders: each row shows where it is
        pg.adapter.submit(if (up != null) listOf(up) + list else list, pg.category != NO_CATEGORY && pg.arc == null)
        pg.emptyText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        // rows cascade in when another folder is shown, not on every refresh
        val key = "${pg.dir}|${pg.category}|" + list.firstOrNull()?.path?.substringBeforeLast('/')
        if (pg.query.isBlank() && list.isNotEmpty() && shownKeys.put(pg.recycler, key) != key) {
            pg.recycler.scheduleLayoutAnimation()
        }
    }

    private val shownKeys = HashMap<RecyclerView, String>()

    /** The ".." row. It is shown everywhere; in search results it leads back to the folder listing. */
    private fun upEntry(pg: Page = page): FileEntry? {
        if (pg.arc != null) return FileEntry(ARC + "..", "..", true, 0L, 0L, "", true)
        if (!prefs.showUpEntry || pg.category != NO_CATEGORY) return null
        if (pg.results != null) {
            return FileEntry(pg.dir.absolutePath, "..", true, 0L, 0L, "", true)
        }
        val parent = pg.dir.parentFile ?: return null
        if (!Browse.canGoUp(this, prefs, pg.dir)) return null
        return FileEntry(parent.absolutePath, "..", true, 0L, 0L, "", true)
    }

    private fun deepSearch(q: String) {
        val pg = page
        val root = pg.dir
        runJob(R.string.searching, { job ->
            val res = ArrayList<FileEntry>()
            fun walk(d: File) {
                job.check()
                val kids = d.listFiles() ?: return
                job.report(d.name, 0, 0)
                for (k in kids) {
                    if (res.size >= 1000) return
                    if (!prefs.showHidden && k.name.startsWith(".")) continue
                    if (k.name.contains(q, ignoreCase = true)) res.add(k.toEntry())
                    if (k.isDirectory && !FileOps.isLink(k)) walk(k)
                }
            }
            walk(root)
            res.toList()
        }) { r ->
            r.onSuccess {
                pg.results = it
                applyFilter(pg)
            }.onFailure { showError(it) }
        }
    }

    private fun updatePathBar(pg: Page = page) {
        updateLocation(pg)
        val pathBar = pg.pathBar
        val pathScroll = pg.pathScroll
        val arcNow = pg.arc
        if (arcNow != null) {
            pathBar.removeAllViews()
            val primary = attrColor(android.R.attr.textColorPrimary)
            val secondary = attrColor(android.R.attr.textColorSecondary)
            val parts = arcNow.prefix.trim('/').split('/').filter { it.isNotEmpty() }
            fun crumb(label: String, last: Boolean, depth: Int) {
                pathBar.addView(pathText(label, if (last) primary else secondary, last, null, pg).also {
                    it.setOnClickListener {
                        activatePage(pg)
                        arcJump(depth)
                    }
                })
            }
            crumb(arcNow.file.name, parts.isEmpty(), 0)
            parts.forEachIndexed { i, name ->
                pathBar.addView(pathText(">", secondary, false, null, pg))
                crumb(name, i == parts.size - 1, i + 1)
            }
            pathScroll.post { pathScroll.fullScroll(View.FOCUS_RIGHT) }
            return
        }
        pathBar.removeAllViews()
        if (pg.category != NO_CATEGORY) {
            val secondary = attrColor(android.R.attr.textColorSecondary)
            pathBar.addView(pathText(getString(R.string.nav_home), secondary, false, null, pg).also {
                it.setOnClickListener { leaveCategory() }
            })
            pathBar.addView(pathText(">", secondary, false, null, pg))
            pathBar.addView(pathText(categoryTitle(pg.category), attrColor(android.R.attr.textColorPrimary), true, null, pg))
            return
        }
        val inStorage = pg.dir.absolutePath.startsWith(storageRoot.absolutePath)
        // without root the bar starts at the drive (SD card / USB) the folder is on, never at "/"
        val driveTop = if (inStorage || prefs.rootMode) null else Browse.top(this, prefs, pg.dir)
        val baseDir = if (inStorage) storageRoot else driveTop ?: File("/")
        val chain = ArrayList<File>()
        var d: File? = pg.dir
        while (d != null) {
            chain.add(0, d)
            if (d == baseDir) break
            d = d.parentFile
        }
        val primary = attrColor(android.R.attr.textColorPrimary)
        val secondary = attrColor(android.R.attr.textColorSecondary)
        chain.forEachIndexed { i, f ->
            if (i > 0) pathBar.addView(pathText(">", secondary, false, null, pg))
            val label = when {
                i == 0 && inStorage -> getString(R.string.internal_storage)
                i == 0 && driveTop != null -> Volumes.removable(this).firstOrNull { it.dir.absolutePath == driveTop.absolutePath }?.label ?: driveTop.name
                i == 0 -> "/"
                else -> f.name
            }
            val last = i == chain.size - 1
            pathBar.addView(pathText(label, if (last) primary else secondary, last, f, pg))
        }
        pathScroll.post { pathScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun pathText(text: String, color: Int, bold: Boolean, target: File?, pg: Page): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 12f
            typeface = ResourcesCompat.getFont(this@MainActivity, if (bold) R.font.jbm_bold else R.font.jbm_regular)
            setTextColor(color)
            setPadding(dp(6), dp(8), dp(6), dp(8))
            if (target != null) {
                setOnClickListener {
                    activatePage(pg)
                    open(target)
                }
            }
        }

    private fun attrColor(attr: Int): Int {
        val ta = obtainStyledAttributes(intArrayOf(attr))
        val c = ta.getColor(0, Color.GRAY)
        ta.recycle()
        return c
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ================================================================ item interaction

    private fun onItemClick(e: FileEntry) {
        if (pick != null) {
            if (e.isUp || e.isDir) open(e.file)
            return
        }
        val arcNow = arcSession
        if (arcNow != null) {
            onArcClick(e, arcNow)
            return
        }
        if (e.isUp) {
            if (actionMode == null) open(e.file)
            return
        }
        if (actionMode != null) {
            toggle(e)
            return
        }
        if (e.isDir) {
            open(e.file)
            return
        }
        // app bundles are zip files, but a tap on one means install; contents stay one button away
        if (ApkInstaller.isBundle(e.name) && prefs.fileAction != 1 && e.file.canRead()) {
            BundleInstallUi.show(this, e.file) { viewContents(e.file, ArchiveType.ZIP, null) }
            return
        }
        val type = Archives.detect(e)
        if (type != null && e.ext != "apk" && !(ApkInstaller.isBundle(e.name) && prefs.fileAction == 1)) {
            val arc = e.file
            val parent = arc.parentFile ?: currentDir
            val folderName = Archives.folderNameFor(e.name)
            when (prefs.archiveAction) {
                1 -> viewContents(arc, type, null)
                2 -> startExtract(arc, type, parent)
                3 -> extractFlow(arc, type, FileOps.uniqueTarget(parent, folderName) { it.exists() }, null)
                else -> showActionSheet(listOf(e))
            }
        } else if (prefs.fileAction == 1) {
            showActionSheet(listOf(e))
        } else {
            openEntry(e)
        }
    }

    /** Tapping the icon on the left selects / unselects the item. */
    private fun onIconClick(e: FileEntry) {
        if (pick != null) {
            if (e.isUp || e.isDir) open(e.file)
            return
        }
        if (e.isUp) {
            if (actionMode == null) {
                if (arcSession != null) arcUp() else open(e.file)
            }
            return
        }
        if (actionMode == null) actionMode = startSupportActionMode(actionCallback)
        toggle(e)
    }

    /** Long press opens the bottom sheet for this item (or for the whole selection). */
    private fun onItemLongClick(e: FileEntry) {
        if (pick != null) return
        if (e.isUp) {
            if (actionMode == null) actionMode = startSupportActionMode(actionCallback)
            adapter.selectAll()
            if (adapter.selectedCount == 0) {
                actionMode?.finish()
            } else {
                updateSelectionTitle()
            }
            return
        }
        if (arcSession != null) {
            if (actionMode != null) {
                if (!adapter.isSelected(e)) toggle(e)
                showArcSheet(adapter.selectedEntries())
            } else {
                showArcSheet(listOf(e))
            }
            return
        }
        if (actionMode != null) {
            if (!adapter.isSelected(e)) toggle(e)
            showActionSheet(adapter.selectedEntries())
        } else {
            showActionSheet(listOf(e))
        }
    }

    private fun toggle(e: FileEntry) {
        adapter.toggle(e)
        if (adapter.selectedCount == 0) {
            actionMode?.finish()
        } else {
            updateSelectionTitle()
        }
    }

    private fun updateSelectionTitle() {
        val selected = adapter.selectedEntries()
        val bytes = selected.sumOf { if (it.isDir) 0L else it.size }
        actionMode?.title = getString(R.string.selected_count, adapter.selectedCount)
        actionMode?.subtitle = if (bytes > 0L) Formatter.formatShortFileSize(this, bytes) else null
    }

    // ================================================================ bottom sheet

    private fun showActionSheet(items: List<FileEntry>) {
        if (items.isEmpty()) return
        val single = items.size == 1
        val first = items[0]
        val actions = ArrayList<SheetAction>()

        if (single) {
            val type = if (first.isDir) null else Archives.detect(first)
            if (first.isDir) {
                actions.add(SheetAction(R.drawable.ic_folder_open, getString(R.string.open)) { open(first.file) })
            } else if (type != null && first.ext != "apk") {
                val arc = first.file
                val parent = arc.parentFile ?: currentDir
                val folderName = Archives.folderNameFor(first.name)
                actions.add(SheetAction(R.drawable.ic_view, getString(R.string.view_contents), group = ARCHIVE_GROUP) {
                    viewContents(arc, type, null)
                })
                actions.add(SheetAction(R.drawable.ic_unarchive, getString(R.string.extract_here), group = ARCHIVE_GROUP) {
                    startExtract(arc, type, parent)
                })
                actions.add(SheetAction(R.drawable.ic_unarchive, getString(R.string.extract_to_folder, folderName), group = ARCHIVE_GROUP) {
                    extractFlow(arc, type, FileOps.uniqueTarget(parent, folderName) { it.exists() }, null)
                })
                actions.add(SheetAction(R.drawable.ic_folder_open, getString(R.string.extract_to_dots), group = ARCHIVE_GROUP) {
                    FolderPicker.show(this, parent, prefs.showHidden) { dest -> startExtract(arc, type, dest) }
                })
                actions.add(SheetAction(R.drawable.ic_check_circle, getString(R.string.test_archive), group = ARCHIVE_GROUP) {
                    testArchive(arc, type, null)
                })
                actions.add(SheetAction(R.drawable.ic_archive, getString(R.string.rec_action), group = ARCHIVE_GROUP) {
                    showRecoveryChooser(arc, type)
                })
                // password recovery: only offered for a ZIP that actually needs one
                if (type == ArchiveType.ZIP && Archives.isEncrypted(arc, type)) {
                    actions.add(SheetAction(R.drawable.ic_pwd_recovery, getString(R.string.pwd_recovery_action), group = ARCHIVE_GROUP) {
                        startActivity(
                            Intent(this, PasswordRecoveryActivity::class.java)
                                .putExtra(PasswordRecoveryActivity.EXTRA_ARCHIVE_PATH, arc.absolutePath)
                        )
                    })
                }
            } else {
                // one row: tap = Open, tap the arrow on the right = Open with...
                actions.add(
                    SheetAction(R.drawable.ic_open, getString(R.string.open), R.drawable.ic_arrow_outward,
                        { openWithIntent(first.file, true) }) { openEntry(first) }
                )
                if (!FileTypes.isText(first) || first.ext == "md" || first.ext == "markdown") {
                    actions.add(SheetAction(R.drawable.ic_edit, getString(R.string.open_as_text)) {
                        openInEditor(first)
                    })
                }
                if (first.ext.lowercase() == "apk") {
                    // an APK is a ZIP: browse it, see classes.dex, the decoded AndroidManifest.xml, resources...
                    val apk = first.file
                    actions.add(SheetAction(R.drawable.ic_view, getString(R.string.apk_lookup)) {
                        viewContents(apk, ArchiveType.ZIP, null)
                    })
                }
            }
            if (first.isDir && LocalServer.looksLikeWebsite(first.file)) {
                actions.add(SheetAction(R.drawable.ic_web, getString(R.string.host_website)) {
                    startActivity(
                        Intent(this, HttpServerActivity::class.java)
                            .putExtra(HttpServerActivity.EXTRA_ROOT, first.file.absolutePath)
                            .putExtra(HttpServerActivity.EXTRA_PREVIEW, true)
                    )
                })
            }
        }

        if (single && !first.isDir) {
            val ext = first.ext.lowercase()
            val at = minOf(1, actions.size)
            if (ext == "sh") {
                actions.add(at, SheetAction(R.drawable.ic_open, "Run") { runScript(first, false) })
                actions.add(at + 1, SheetAction(R.drawable.ic_open, "Run as root") { runScript(first, true) })
            }
            if (ext == "apk") actions.add(at, SheetAction(R.drawable.ic_check_circle, "Sign APK") { signApk(first) })
            if (ApkInstaller.isBundle(first.name)) {
                actions.add(0, SheetAction(R.drawable.ic_open, getString(R.string.install)) { installBundle(first.file) })
            }
            if (Splitter.isFirstPart(first.name)) {
                actions.add(SheetAction(R.drawable.ic_archive, getString(R.string.join_parts), group = ARCHIVE_GROUP) { joinParts(first) })
                val inner = Archives.detect(Splitter.baseName(first.file))
                if (inner != null) {
                    actions.add(SheetAction(R.drawable.ic_unarchive, getString(R.string.join_extract), group = ARCHIVE_GROUP) {
                        joinAndExtract(first, inner)
                    })
                }
            }
        }
        actions.add(SheetAction(R.drawable.ic_copy, getString(R.string.copy), group = QUICK) { setClip(items, false) })
        actions.add(SheetAction(R.drawable.ic_cut, getString(R.string.move), group = QUICK) { setClip(items, true) })
        actions.add(SheetAction(R.drawable.ic_delete, getString(R.string.delete), group = DANGER) { confirmDelete(items) })
        if (single) {
            actions.add(SheetAction(R.drawable.ic_edit, getString(R.string.rename), group = QUICK) { askRename(first) })
        }
        actions.add(SheetAction(R.drawable.ic_archive, getString(R.string.zip), group = QUICK) { showCompressDialog(items) })
        actions.add(SheetAction(R.drawable.ic_basket, getString(R.string.basket_add), group = MORE) { addToBasket(items) })
        if (single) {
            actions.add(SheetAction(R.drawable.ic_info, getString(R.string.properties), group = INFO) {
                PropertiesDialog.show(this, first)
            })
        } else {
            actions.add(SheetAction(R.drawable.ic_info, getString(R.string.properties), group = INFO) {
                PropertiesDialog.showMulti(this, items)
            })
        }
        if (single && first.isDir) {
            actions.add(SheetAction(R.drawable.ic_arrow_outward, getString(R.string.gh_push_folder), group = MORE) {
                startActivity(
                    Intent(this, GitHubProjectsActivity::class.java)
                        .putExtra(GitHubProjectsActivity.EXTRA_FOLDER, first.file.absolutePath)
                )
            })
        }
        val viaWifi = SheetAction(R.drawable.ic_share, getString(R.string.share_wifi_direct), group = MORE) {
            startActivity(
                Intent(this, WifiDirectActivity::class.java)
                    .putExtra(WifiDirectActivity.EXTRA_PATHS, items.map { it.file.absolutePath }.toTypedArray())
            )
        }
        actions.add(SheetAction(R.drawable.ic_share, getString(R.string.share), group = QUICK) { shareItems(items) })
        actions.add(viaWifi)

        presentSheet(items, actions)
    }

    private fun presentSheet(items: List<FileEntry>, actions: List<SheetAction>) {
        val single = items.size == 1
        val first = items[0]
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_actions, null)
        val titleView = view.findViewById<TextView>(R.id.sheetTitle)
        val iconView = view.findViewById<ImageView>(R.id.sheetIcon)
        val subView = view.findViewById<TextView>(R.id.sheetSub)
        if (single) {
            FileIcons.bind(iconView, first, prefs)
            titleView.text = first.name
            val date = if (first.modified <= 0L) "" else
                SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(first.modified))
            subView.text = when {
                first.isDir -> date
                date.isEmpty() -> Formatter.formatShortFileSize(this, first.size)
                else -> Formatter.formatShortFileSize(this, first.size) + "  ·  " + date
            }
        } else {
            iconView.setImageResource(R.drawable.ic_check_tile)
            titleView.text = getString(R.string.selected_count, items.size)
            val folders = items.count { it.isDir }
            subView.text = getString(R.string.items_summary, items.size - folders, folders)
        }
        val info = view.findViewById<View>(R.id.sheetInfo)
        actions.firstOrNull { it.group == INFO }?.let { a ->
            info.visibility = View.VISIBLE
            info.setOnClickListener {
                dialog.dismiss()
                a.action()
            }
        }

        val quick = view.findViewById<LinearLayout>(R.id.sheetQuick)
        for (a in actions.filter { it.group == QUICK }) {
            val cell = layoutInflater.inflate(R.layout.item_sheet_quick, quick, false)
            cell.findViewById<ImageView>(R.id.actionIcon).setImageResource(a.icon)
            cell.findViewById<TextView>(R.id.actionLabel).text = a.label
            cell.setOnClickListener {
                dialog.dismiss()
                a.action()
            }
            quick.addView(cell)
        }

        val list = view.findViewById<LinearLayout>(R.id.sheetList)
        fun section(title: Int, rows: List<SheetAction>) {
            if (rows.isEmpty()) return
            if (title != 0) {
                list.addView(TextView(this).apply {
                    setText(title)
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.fz_muted))
                    setPadding(dp(22), dp(14), dp(22), dp(4))
                })
            }
            rows.forEach { addSheetRow(dialog, list, it) }
        }
        section(0, actions.filter { it.group == MAIN })
        section(R.string.sheet_archive, actions.filter { it.group == ARCHIVE_GROUP })
        section(R.string.sheet_more, actions.filter { it.group == MORE || it.group == DANGER })
        showSheet(dialog, view)
    }

    private fun addSheetRow(dialog: BottomSheetDialog, list: LinearLayout, a: SheetAction) {
        val row = layoutInflater.inflate(R.layout.item_sheet_action, list, false)
        val icon = row.findViewById<ImageView>(R.id.actionIcon)
        val label = row.findViewById<TextView>(R.id.actionLabel)
        icon.setImageResource(a.icon)
        label.text = a.label
        if (a.group == DANGER) {
            val accent = ContextCompat.getColor(this, R.color.fz_accent)
            icon.setColorFilter(accent)
            label.setTextColor(accent)
        }
        val trailing = row.findViewById<ImageView>(R.id.actionTrailing)
        if (a.trailingIcon != 0 && a.onTrailing != null) {
            trailing.setImageResource(a.trailingIcon)
            trailing.visibility = View.VISIBLE
            trailing.setOnClickListener {
                dialog.dismiss()
                a.onTrailing.invoke()
            }
        }
        row.setOnClickListener {
            dialog.dismiss()
            a.action()
        }
        list.addView(row)
    }

    private fun showSheet(dialog: BottomSheetDialog, view: View) {
        dialog.setContentView(view)
        dialog.show()
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    /** "Test": reads every file in the archive and checks it (ZIP: CRC check without writing anything). */
    private fun testArchive(arc: File, type: ArchiveType, pw: String?) {
        runJob(R.string.test_running, { job ->
            if (type == ArchiveType.ZIP) {
                val zf = net.lingala.zip4j.ZipFile(arc)
                if (zf.isEncrypted) {
                    if (pw == null) throw PasswordRequired()
                    zf.setPassword(pw.toCharArray())
                }
                val buf = ByteArray(65536)
                for (h in zf.fileHeaders) {
                    if (h.isDirectory) continue
                    job.check()
                    zf.getInputStream(h).use { ins -> while (ins.read(buf) >= 0) { /* just read it */ } }
                }
            } else {
                val tmp = File(cacheDir, "arctest")
                tmp.deleteRecursively()
                tmp.mkdirs()
                try {
                    Archives.extract(arc, type, pw, tmp, job)
                } finally {
                    tmp.deleteRecursively()
                }
            }
        }) { r ->
            r.onSuccess { toast(R.string.test_ok) }.onFailure { t ->
                when (t) {
                    is PasswordRequired -> askPassword(false) { testArchive(arc, type, it) }
                    is WrongPassword -> askPassword(true) { testArchive(arc, type, it) }
                    else -> showError(t)
                }
            }
        }
    }

    // ================================================================ hex / sqlite / dex / apk viewers

    private var bgSynced = false
    private var placesPopup: ListPopupWindow? = null
    private var volReceiver: android.content.BroadcastReceiver? = null

    /** Files that have their own viewer: classes.dex and the compiled XML of an APK. True = handled. */
    private fun openSpecial(e: FileEntry): Boolean {
        val f = e.file
        if (!f.isFile || !f.canRead()) return false
        val ext = e.ext.lowercase()
        if (ext == "dex" && DexInfo.isDex(f)) {
            startActivity(Intent(this, DexViewerActivity::class.java).putExtra(DexViewerActivity.EXTRA_PATH, f.absolutePath))
            return true
        }
        if (ext == "xml" && f.length() in 8L..(8L * 1024 * 1024) && AxmlDecoder.isAxml(f)) {
            val name = f.name
            thread {
                try {
                    val text = AxmlDecoder.decode(f.readBytes())
                    val dir = File(cacheDir, "axml")
                    dir.deleteRecursively()
                    val out = File(File(dir, System.nanoTime().toString()), name)
                    out.parentFile?.mkdirs()
                    out.writeText(text)
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        toast(R.string.decoded_xml_note)
                        startActivity(Intent(this, TextEditorActivity::class.java).putExtra(TextEditorActivity.EXTRA_PATH, out.absolutePath))
                    }
                } catch (ex: Exception) {
                    runOnUiThread { toast(R.string.failed) }
                }
            }
            return true
        }
        return false
    }

    // ================================================================ share (files, or folders packed as ZIP)

    private fun shareItems(items: List<FileEntry>) {
        if (items.all { !it.isDir }) {
            shareFiles(items)
            return
        }
        val dir = File(cacheDir, "share")
        dir.deleteRecursively()
        dir.mkdirs()
        val base = if (items.size == 1) items[0].name else "Filezy share"
        val out = File(dir, "$base.zip")
        val sources = items.map { it.file }
        val level = maxOf(1, prefs.zipLevel)
        requestNotificationPermission()
        JobQueue.enqueue(this, getString(R.string.share_packing, base), "sharezip") { job ->
            Archives.compress(sources, out, ArchiveType.ZIP, level, null, job)
            out
        }
    }

    // ================================================================ damaged archives

    private fun looksDamaged(t: Throwable): Boolean {
        if (t is PasswordRequired || t is WrongPassword || t is CancelledException || t is UnsupportedArchive || t is Rar5Exception) return false
        val m = (t.message ?: "").lowercase()
        return !(m.contains("space") || m.contains("denied") || m.contains("permission") || m.contains("read-only") || m.contains("read only"))
    }

    private fun offerRecovery(arc: File, type: ArchiveType, reason: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rec_title)
            .setMessage(getString(R.string.rec_offer, reason))
            .setPositiveButton(R.string.rec_extract) { _, _ -> showRecoveryChooser(arc, type) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showRecoveryChooser(arc: File, type: ArchiveType) {
        val labels = ArrayList<String>()
        labels.add(getString(R.string.rec_extract))
        if (type == ArchiveType.ZIP) labels.add(getString(R.string.rec_repair))
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.rec_choose, arc.name))
            .setItems(labels.toTypedArray()) { _, i -> startRecovery(arc, type, i == 1) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startRecovery(arc: File, type: ArchiveType, repair: Boolean) {
        val parent = arc.parentFile ?: currentDir
        if (!parent.canWrite()) {
            toast(R.string.failed)
            return
        }
        requestNotificationPermission()
        if (repair) {
            val out = FileOps.uniqueTarget(parent, arc.nameWithoutExtension + "_repaired.zip") { it.exists() }
            JobQueue.enqueue(this, getString(R.string.rec_repairing, arc.name), "recover", RecoverMeta(arc, type)) { job ->
                ArchiveRepair.repairZip(arc, out, true, job)
            }
        } else {
            val dest = FileOps.uniqueTarget(parent, Archives.folderNameFor(arc.name) + " (recovered)") { it.exists() }
            JobQueue.enqueue(this, getString(R.string.rec_extracting, arc.name), "recover", RecoverMeta(arc, type)) { job ->
                try {
                    ArchiveRepair.extractReadable(arc, type, dest, job)
                } catch (t: Throwable) {
                    if (dest.isDirectory && dest.list()?.isEmpty() == true) dest.delete()
                    throw t
                }
            }
        }
    }

    private class RecoverMeta(val arc: File, val type: ArchiveType)

    private fun showRecoveryResult(r: RecoveryReport) {
        val sb = StringBuilder()
        if (r.whole + r.damaged == 0) {
            sb.append(getString(R.string.rec_nothing))
        } else {
            sb.append(getString(R.string.rec_result, r.whole, r.damaged, r.skipped, r.output.path))
        }
        if (r.damagedNames.isNotEmpty()) sb.append(getString(R.string.rec_damaged_list, r.damagedNames.joinToString("\n")))
        if (r.note.isNotEmpty()) sb.append(getString(R.string.rec_note, r.note))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rec_title)
            .setMessage(sb.toString())
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.open) { _, _ ->
                val out = r.output
                if (out.isDirectory) open(out) else open(out.parentFile ?: currentDir)
            }
            .show()
    }

    // ================================================================ SD card / USB: hot-plug and safe eject

    private fun registerVolumeReceiver() {
        if (volReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: Intent) {
                onVolumeEvent(intent)
            }
        }
        val media = android.content.IntentFilter()
        media.addAction(Intent.ACTION_MEDIA_MOUNTED)
        media.addAction(Intent.ACTION_MEDIA_UNMOUNTED)
        media.addAction(Intent.ACTION_MEDIA_EJECT)
        media.addAction(Intent.ACTION_MEDIA_REMOVED)
        media.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
        media.addDataScheme("file")
        val usb = android.content.IntentFilter()
        usb.addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
        usb.addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
        try {
            ContextCompat.registerReceiver(this, r, media, ContextCompat.RECEIVER_NOT_EXPORTED)
            ContextCompat.registerReceiver(this, r, usb, ContextCompat.RECEIVER_NOT_EXPORTED)
            volReceiver = r
        } catch (e: Exception) {
            // no live updates: the places list is still correct every time it is opened
        }
    }

    private fun unregisterVolumeReceiver() {
        val r = volReceiver ?: return
        try {
            unregisterReceiver(r)
        } catch (e: Exception) {
            // already gone
        }
        volReceiver = null
    }

    private fun onVolumeEvent(i: Intent) {
        val path = i.data?.path
        when (i.action) {
            Intent.ACTION_MEDIA_MOUNTED -> {
                if (path == null || !prefs.volNotify) return
                val dir = File(path)
                val label = Volumes.removable(this).firstOrNull { it.dir.path == path }?.label ?: getString(R.string.sd_card)
                com.google.android.material.snackbar.Snackbar
                    .make(findViewById(android.R.id.content), getString(R.string.vol_connected, label), com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                    .setAction(R.string.vol_open) { open(dir) }
                    .show()
            }
            Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_BAD_REMOVAL -> {
                if (path == null) return
                val here = currentDir.absolutePath
                if (here == path || here.startsWith("$path/")) {
                    if (arcSession != null) leaveArchive()
                    open(storageRoot)
                    toast(getString(R.string.vol_removed, File(path).name.ifEmpty { path }))
                }
            }
        }
    }

    private fun ejectVolume(vol: Volumes.Vol) {
        if (JobQueue.current() != null || DriveBackupRunner.running) {
            toast(R.string.eject_busy)
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.eject)
            .setMessage(getString(R.string.eject_confirm, vol.label))
            .setPositiveButton(R.string.eject) { _, _ -> doEject(vol) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun doEject(vol: Volumes.Vol) {
        val base = vol.dir.path
        fun inside(f: File?): Boolean = f != null && (f.absolutePath == base || f.absolutePath.startsWith("$base/"))
        // let go of everything Filezy holds on the drive
        if (arcSession != null && inside(arcSession?.file)) leaveArchive()
        if (inside(currentDir)) open(storageRoot)
        if (clip.any { inside(it.file) }) clearClip()
        val webRoot = WebHost.root
        if (webRoot != null && inside(webRoot)) WebHost.shutdown(this)
        toast(getString(R.string.eject_flushing, vol.label))
        val rootMode = prefs.rootMode
        thread {
            val flushed = Volumes.flush()
            val unmounted = flushed && rootMode && Volumes.rootUnmount(vol)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                refresh()
                val b = MaterialAlertDialogBuilder(this).setTitle(R.string.eject)
                when {
                    unmounted -> b.setMessage(getString(R.string.eject_done_root, vol.label))
                        .setPositiveButton(android.R.string.ok, null)
                    !flushed -> b.setMessage(R.string.eject_failed).setPositiveButton(android.R.string.ok, null)
                    else -> b.setMessage(getString(R.string.eject_system, vol.label))
                        .setPositiveButton(R.string.eject_open_settings) { _, _ -> openStorageSettings() }
                        .setNegativeButton(R.string.cancel, null)
                }
                b.show()
            }
        }
    }

    private fun openStorageSettings() {
        val tries = listOf(
            android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
            android.provider.Settings.ACTION_MEMORY_CARD_SETTINGS,
            android.provider.Settings.ACTION_SETTINGS
        )
        for (a in tries) {
            try {
                startActivity(Intent(a))
                return
            } catch (e: Exception) {
                // try the next one
            }
        }
    }

    // ================================================================ git clone

    /** Like "git clone <url> <name>": the folder <name> is made in the open folder and the repository goes inside. */
    private fun showCloneDialog() {
        val urlBox = EditText(this)
        urlBox.hint = getString(R.string.git_clone_url_hint)
        urlBox.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        urlBox.setSingleLine(true)
        val nameBox = EditText(this)
        nameBox.hint = getString(R.string.git_clone_name_hint)
        nameBox.inputType = InputType.TYPE_CLASS_TEXT
        nameBox.setSingleLine(true)
        val where = android.widget.TextView(this)
        where.textSize = 12f
        where.setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, 0)

        fun refreshWhere() {
            val typedName = nameBox.text.toString().trim()
            val fallback = GitCloner.repoNameFromUrl(urlBox.text.toString())
            where.text = getString(R.string.git_clone_into, File(currentDir, typedName.ifEmpty { fallback }).path)
        }
        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                refreshWhere()
            }
        }
        urlBox.addTextChangedListener(watcher)
        nameBox.addTextChangedListener(watcher)

        // a copied repository address is put in at once
        try {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()
            if (GitCloner.looksLikeGitUrl(clip)) urlBox.setText(clip)
        } catch (e: Exception) {
            // no clipboard access
        }
        refreshWhere()

        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(urlBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(nameBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(where)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.git_clone_title)
            .setView(box)
            .setPositiveButton(R.string.git_clone_btn) { _, _ ->
                val url = GitCloner.normalizeUrl(urlBox.text.toString())
                if (url == null) {
                    toast(R.string.git_bad_url)
                    return@setPositiveButton
                }
                val typed = nameBox.text.toString().trim()
                val folder = typed.ifEmpty { GitCloner.repoNameFromUrl(url) }
                if (!GitCloner.validFolderName(folder)) {
                    toast(R.string.git_bad_name)
                    return@setPositiveButton
                }
                startClone(url, folder, null, null)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startClone(url: String, folder: String, user: String?, pass: String?) {
        if (!currentDir.canWrite()) {
            toast(R.string.git_not_writable)
            return
        }
        val dest = File(currentDir, folder)
        requestNotificationPermission()
        JobQueue.enqueue(this, getString(R.string.git_cloning, folder), "clone", CloneMeta(url, dest, user, pass)) { job ->
            GitCloner.clone(applicationContext, url, dest, user, pass, job)
        }
    }

    /** The server wants a login (private repository): ask once, then clone again. */
    private fun askCloneLogin(meta: CloneMeta) {
        val userBox = EditText(this)
        userBox.hint = getString(R.string.git_auth_user)
        userBox.inputType = InputType.TYPE_CLASS_TEXT
        userBox.setSingleLine(true)
        userBox.setText(meta.user ?: "")
        val passBox = EditText(this)
        passBox.hint = getString(R.string.git_auth_pass)
        passBox.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        passBox.setSingleLine(true)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(userBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(passBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.git_auth_title)
            .setMessage(R.string.git_auth_msg)
            .setView(box)
            .setPositiveButton(R.string.git_clone_btn) { _, _ ->
                val pw = passBox.text.toString()
                if (pw.isNotEmpty()) startClone(meta.url, meta.dest.name, userBox.text.toString().trim(), pw)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        refresh()
    }

    /** "New archive": enter selection mode, the Compress icon on top then creates the archive. */
    private fun startArchivePick() {
        archivePickMode = true
        if (actionMode == null) actionMode = startSupportActionMode(actionCallback)
        actionMode?.title = getString(R.string.pick_archive_title)
        toast(R.string.pick_archive_hint)
    }

    private fun createItem(name: String, folder: Boolean) {
        val target = File(currentDir, name)
        val viaRoot = rootAllowed(currentDir.path, true) && !currentDir.canWrite()
        thread {
            val exists = if (viaRoot) RootShell.exists(target.path) else target.exists()
            val ok = !exists && when {
                viaRoot && folder -> RootShell.mkdir(target.path)
                viaRoot -> RootShell.touch(target.path)
                folder -> target.mkdirs()
                else -> try {
                    target.createNewFile()
                } catch (e: Exception) {
                    false
                }
            }
            runOnUiThread {
                if (exists) toast(R.string.already_exists) else if (!ok) toast(R.string.failed)
                refresh()
            }
        }
    }

    // ================================================================ navigation dialogs

    private fun showSortDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sort_by)
            .setSingleChoiceItems(resources.getStringArray(R.array.sort_options), prefs.sortMode) { d, which ->
                prefs.sortMode = which
                d.dismiss()
                refresh()
            }
            .show()
    }

    private fun goUp() {
        if (arcSession != null) {
            arcUp()
            return
        }
        if (page.category != NO_CATEGORY) {
            leaveCategory()
            return
        }
        val parent = currentDir.parentFile
        if (currentDir != storageRoot && parent != null && Browse.canGoUp(this, prefs, currentDir)) {
            open(parent)
        } else if (pick == null) {
            showTab(TAB_HOME)
        } else {
            showPlaces()
        }
    }

    private fun spaceText(f: File): String = try {
        Formatter.formatShortFileSize(this, f.freeSpace) + "/" + Formatter.formatShortFileSize(this, f.totalSpace)
    } catch (e: Exception) {
        ""
    }

    private fun buildPlaces(): List<Place> {
        val places = ArrayList<Place>()
        if (prefs.rootMode && prefs.showRootPlace) places.add(Place("ROOT", File("/"), R.drawable.ic_storage, ""))
        places.add(Place(getString(R.string.device_storage), storageRoot, R.drawable.ic_storage, spaceText(storageRoot)))
        for (v in Volumes.removable(this)) {
            val extra = if (v.readOnly) "  " + getString(R.string.vol_readonly) else ""
            places.add(Place(v.label, v.dir, R.drawable.ic_storage, spaceText(v.dir) + extra, v))
        }
        for (n in listOf("Download", "Music", "Documents", "Movies", "DCIM", "Pictures")) {
            val f = File(storageRoot, n)
            if (f.isDirectory) places.add(Place(n, f, R.drawable.ic_folder, ""))
        }
        return places
    }

    private inner class PlaceAdapter(private val items: List<Place>) : BaseAdapter() {
        override fun getCount(): Int = items.size

        override fun getItem(position: Int): Any = items[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.item_place, parent, false)
            val p = items[position]
            v.findViewById<ImageView>(R.id.placeIcon).setImageResource(p.iconRes)
            v.findViewById<TextView>(R.id.placeTitle).text = p.label
            v.findViewById<TextView>(R.id.placePath).text = p.dir.absolutePath
            v.findViewById<TextView>(R.id.placeRight).text = p.right
            val eject = v.findViewById<ImageView>(R.id.placeEject)
            val vol = p.vol
            if (vol != null) {
                eject.visibility = View.VISIBLE
                eject.setOnClickListener {
                    placesPopup?.dismiss()
                    ejectVolume(vol)
                }
            } else {
                eject.visibility = View.GONE
            }
            return v
        }
    }

    /** Dropdown under the toolbar location button: root, device storage, SD card, common folders. */
    private fun showPlaces() {
        val places = buildPlaces()
        val popup = ListPopupWindow(this)
        placesPopup = popup
        popup.anchorView = locationBtn
        popup.setAdapter(PlaceAdapter(places))
        popup.width = minOf(resources.displayMetrics.widthPixels - dp(24), dp(420))
        val loc = IntArray(2)
        locationBtn.getLocationOnScreen(loc)
        popup.horizontalOffset = dp(12) - loc[0]
        popup.isModal = true
        popup.setOnItemClickListener { _, _, pos, _ ->
            popup.dismiss()
            open(places[pos].dir)
        }
        popup.show()
    }

    // ================================================================ opening files

    private fun siblingPaths(e: FileEntry): List<String> {
        val parent = e.file.parent
        val cat = FileTypes.of(e)
        val paths = allEntries.filter { !it.isDir && it.file.parent == parent && FileTypes.of(it) == cat }.map { it.path }
        return if (paths.contains(e.path)) paths else listOf(e.path)
    }

    private fun openEntry(e: FileEntry) {
        val ext = e.ext.lowercase()
        if (e.isDir || (ext != "sh" && ext != "apk")) return openEntryDefault(e)
        val options = if (ext == "sh") arrayOf("Run", "Run as root", "Open") else arrayOf("Open / install", "Sign APK")
        MaterialAlertDialogBuilder(this).setTitle(e.name).setItems(options) { _, i ->
            when {
                options[i].startsWith("Open") -> openEntryDefault(e)
                ext == "sh" -> runScript(e, i == 1)
                else -> signApk(e)
            }
        }.show()
    }

    private fun runScript(e: FileEntry, root: Boolean) {
        startActivity(Intent(this, ScriptActivity::class.java).putExtra("path", e.path).putExtra("root", root))
    }

    private fun signApk(e: FileEntry) {
        toast("Signing...")
        thread {
            val r = runCatching { ApkSign.sign(e.file) }
            runOnUiThread {
                val msg = r.fold({ "Saved " + it.name }, { "Sign failed: " + it.message })
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }

    private fun openEntryDefault(e: FileEntry) {
        if (e.isDir) {
            open(e.file)
            return
        }
        val f = e.file
        val cat = FileTypes.of(e)
        if (!f.canRead() && rootAllowed(e.path, false)) {
            // only root can read it (/data/data ...): text goes to the editor (it edits a copy and writes back with root)
            when {
                RootFiles.isNbtName(e.name) -> openNbt(e)
                FileTypes.isText(e) -> openInEditor(e)
                cat == FileTypes.OTHER -> thread {
                    val text = RootFiles.looksLikeText(e.path)
                    runOnUiThread { if (text) openInEditor(e) else openFile(e) }
                }
                else -> openFile(e)
            }
            return
        }
        if (e.ext == "nbt" || e.ext == "mcstructure") {
            openNbt(e)
            return
        }
        if (openSpecial(e)) return
        if (prefs.builtInViewers && f.canRead()) {
            if (cat == FileTypes.IMAGE) {
                val paths = siblingPaths(e)
                startActivity(
                    Intent(this, GalleryActivity::class.java)
                        .putExtra(GalleryActivity.EXTRA_PATHS, paths.toTypedArray())
                        .putExtra(GalleryActivity.EXTRA_INDEX, paths.indexOf(e.path).coerceAtLeast(0))
                )
                return
            }
            if (cat == FileTypes.AUDIO || cat == FileTypes.VIDEO) {
                val paths = siblingPaths(e)
                startActivity(
                    Intent(this, PlayerActivity::class.java)
                        .putExtra(PlayerActivity.EXTRA_PATHS, paths.toTypedArray())
                        .putExtra(PlayerActivity.EXTRA_INDEX, paths.indexOf(e.path).coerceAtLeast(0))
                )
                return
            }
            if (e.ext == "pdf") {
                startActivity(Intent(this, PdfViewerActivity::class.java).putExtra(PdfViewerActivity.EXTRA_PATH, e.path))
                return
            }
            if (e.ext == "md" || e.ext == "markdown") {
                startActivity(Intent(this, MarkdownActivity::class.java).putExtra(MarkdownActivity.EXTRA_PATH, e.path))
                return
            }
        }
        val knownText = FileTypes.isText(e) && f.canRead()
        val unknownButText = cat == FileTypes.OTHER && FileTypes.looksLikeText(f)
        if (knownText || unknownButText) openInEditor(e) else openFile(e)
    }
    /** level.dat and other NBT files: the NBT editor. */
    private fun openNbt(e: FileEntry) {
        startActivity(Intent(this, NbtEditorActivity::class.java).putExtra(NbtEditorActivity.EXTRA_PATH, e.path))
    }

    private fun openInEditor(e: FileEntry) {
        if (!e.file.canRead() && !rootAllowed(e.path, false)) {
            toast(R.string.failed)
            return
        }
        startActivity(Intent(this, TextEditorActivity::class.java).putExtra(TextEditorActivity.EXTRA_PATH, e.path))
    }

    private fun openFile(e: FileEntry) {
        val f = e.file
        if (!f.canRead() && rootAllowed(e.path, false)) {
            val tmp = File(cacheDir, "rootview/" + e.name)
            thread {
                tmp.parentFile?.mkdirs()
                val ok = RootShell.run(
                    "cp ${RootShell.q(e.path)} ${RootShell.q(tmp.path)} && chmod 666 ${RootShell.q(tmp.path)}"
                ).first == 0
                runOnUiThread { if (ok) openWithIntent(tmp) else toast(R.string.failed) }
            }
        } else {
            openWithIntent(f)
        }
    }

    /** [chooser] = always show the "Open with" app picker instead of using the default app. */
    private fun openWithIntent(f: File, chooser: Boolean = false) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = android.content.ClipData.newRawUri("", uri)
            if (chooser) {
                startActivity(
                    Intent.createChooser(intent, getString(R.string.open_with))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            } else {
                startActivity(intent)
            }
        } catch (e: ActivityNotFoundException) {
            toast(R.string.no_app)
        } catch (e: Exception) {
            toast(R.string.failed)
        }
    }

    private fun shareFiles(items: List<FileEntry>) {
        val files = items.filter { !it.isDir }.map { it.file }.filter { it.canRead() }
        if (files.isEmpty()) return
        try {
            val uris = ArrayList(files.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) })
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            intent.type = "*/*"
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, getString(R.string.share)))
        } catch (e: Exception) {
            toast(R.string.failed)
        }
    }

    // ================================================================ copy / move / paste

    private fun setClip(items: List<FileEntry>, cut: Boolean) {
        if (items.isEmpty()) return
        arcClip = null
        clip = items
        clipCut = cut
        actionMode?.finish()
        updatePasteInfo()
        showPasteTarget()
    }

    /** Something was put on the clipboard: show the list where it can be pasted. */
    private fun showPasteTarget() {
        if (tab != TAB_FILES) showTab(TAB_FILES)
        updatePasteBar()
    }

    private fun updatePasteBar() {
        val show = clip.isNotEmpty() && tab == TAB_FILES && actionMode == null && pick == null
        pasteBar.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun clearClip() {
        clip = emptyList()
        arcClip = null
        clipCut = false
        pasteBar.visibility = View.GONE
    }

    private fun updatePasteInfo() {
        pasteInfo.text = getString(if (clipCut) R.string.ready_move else R.string.ready_copy, clip.size) +
            (if (arcClip != null) "" else "\n" + getString(R.string.basket_hint))
    }

    /** Adds items (from any folder) to the basket; paste them all together in another folder. */
    private fun addToBasket(items: List<FileEntry>) {
        if (items.isEmpty()) return
        if (arcClip != null) {
            // the clipboard holds archive items: the basket starts again with real files
            arcClip = null
            clip = emptyList()
        }
        clip = (clip + items).distinctBy { it.path }
        actionMode?.finish()
        updatePasteInfo()
        showPasteTarget()
        Toast.makeText(this, getString(R.string.basket_added, clip.size), Toast.LENGTH_SHORT).show()
    }

    /** Shows the basket; items that are unchecked are removed from it. */
    private fun showBasket() {
        val items = clip
        if (items.isEmpty()) return
        val ac = arcClip
        val labels = items.map { it.name + "\n" + (if (ac != null) ac.file.name else (it.file.parent ?: "")) }.toTypedArray()
        val checked = BooleanArray(items.size) { true }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.basket_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val keep = items.filterIndexed { i, _ -> checked[i] }
                if (keep.isEmpty()) {
                    clearClip()
                } else {
                    clip = keep
                    ac?.items = keep
                    updatePasteInfo()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ================================================================ folder picking (normal file list, Cancel / Select)

    private fun startPick(title: String, start: File, returnDir: File, onPick: (File) -> Unit) {
        actionMode?.finish()
        closeSearch()
        query = ""
        searchResults = null
        if (arcSession != null) {
            arcSession = null
            invalidateOptionsMenu()
        }
        pick = PickMode(title, returnDir, onPick)
        pickBanner.text = title + "  -  " + getString(R.string.pick_folder_hint)
        pickBanner.visibility = View.VISIBLE
        pickBar.visibility = View.VISIBLE
        pasteBar.visibility = View.GONE
        selectionBar.visibility = View.GONE
        bottomNav.visibility = View.GONE
        chooseType(-1, false)
        adapter.pickMode = true
        invalidateOptionsMenu()
        open(if (start.isDirectory) start else storageRoot)
    }

    private fun endPick(restoreDir: Boolean) {
        val p = pick ?: return
        pick = null
        pickBanner.visibility = View.GONE
        pickBar.visibility = View.GONE
        bottomNav.visibility = View.VISIBLE
        updatePasteBar()
        adapter.pickMode = false
        invalidateOptionsMenu()
        if (restoreDir) open(p.returnDir)
    }

    private fun cancelPick() {
        endPick(true)
    }

    private fun confirmPick() {
        val p = pick ?: return
        val dir = currentDir
        endPick(false)
        p.onPick(dir)
    }

    /** Compare folders: pick A, then B, in the normal file list; the result opens in its own screen. */
    private fun startCompare() {
        val origin = currentDir
        fun pickB(a: File) {
            startPick(getString(R.string.pick_folder_b), a.parentFile ?: a, origin) { b ->
                if (b.absolutePath == a.absolutePath) {
                    toast(R.string.compare_same_folder)
                    pickB(a)
                } else {
                    open(origin)
                    startActivity(
                        Intent(this, CompareActivity::class.java)
                            .putExtra(CompareActivity.EXTRA_A, a.path)
                            .putExtra(CompareActivity.EXTRA_B, b.path)
                    )
                }
            }
        }
        startPick(getString(R.string.pick_folder_a), origin, origin) { a -> pickB(a) }
    }

    private fun paste() {
        val arcNow = arcSession
        if (arcNow != null) {
            pasteIntoArchive(arcNow)
            return
        }
        if (page.category != NO_CATEGORY) {
            // a list of files by type is not a folder: go to one first
            open(storageRoot)
            toast(R.string.paste_choose_folder)
            return
        }
        val ac = arcClip
        if (ac != null) {
            pasteFromArchive(ac)
            return
        }
        val items = clip.toList()
        val cut = clipCut
        val dest = currentDir
        requestNotificationPermission()
        // asks "already exists: replace / rename / skip" first, then queues the copy / move job
        FileTransfer.transfer(this, prefs, items, dest, cut) { clearClip() }
    }
    // ================================================================ delete / rename

    private fun confirmDelete(items: List<FileEntry>) {
        if (items.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.delete_confirm, items.size))
            .setPositiveButton("Recycle bin") { _, _ -> runDelete(items, true) }
            .setNeutralButton("Delete forever") { _, _ -> runDelete(items, false) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun runDelete(items: List<FileEntry>, recycle: Boolean) {
                actionMode?.finish()
                requestNotificationPermission()
                JobQueue.enqueue(this, getString(R.string.deleting) + " (" + items.size + ")", "delete") { job ->
                    var failed = 0
                    for (e in items) {
                        job.check()
                        job.report(e.name, 0, 0)
                        val f = e.file
                        val viaRoot = rootAllowed(f.path, true) && f.parentFile?.canWrite() != true
                        val ok = if (recycle) Trash.put(e, viaRoot, job) else if (viaRoot) RootShell.delete(e.path) else FileOps.delete(f, job)
                        if (!ok) failed++
                    }
                    failed
                }
    }
    private fun askRename(e: FileEntry) {
        askText(R.string.rename, e.name, e.isDir) { name ->
            if (!Names.isValid(name)) return@askText toast(R.string.invalid_name)
            val parent = e.file.parentFile
            if (parent == null) {
                toast(R.string.failed)
            } else {
                val viaRoot = rootAllowed(parent.path, true) && !parent.canWrite()
                thread {
                    val result = Renamer.rename(e.file, name, viaRoot)
                    runOnUiThread {
                        if (result == Renamer.EXISTS) toast(R.string.already_exists) else if (result == Renamer.FAILED) toast(R.string.failed)
                        actionMode?.finish()
                        refresh()
                    }
                }
            }
        }
    }

    private fun askText(titleRes: Int, initial: String, isDir: Boolean = false, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            setSingleLine()
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(10), dp(20), 0)
            addView(
                input,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty() && !text.contains('/')) onOk(text)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
            .showNameInput(input, isDir)
    }

    // ================================================================ archives

    /** Extract, asking first if files with the same names already exist (when enabled in settings). */
    private fun startExtract(arc: File, type: ArchiveType, dest: File) {
        val checkable = type == ArchiveType.ZIP || type == ArchiveType.SEVENZ || type == ArchiveType.RAR
        if (!prefs.overwriteConfirm || !dest.isDirectory || !checkable) {
            extractFlow(arc, type, dest, null)
            return
        }
        thread {
            val conflict = try {
                Archives.list(arc, type, null).any {
                    val top = it.name.replace('\\', '/').trim('/').substringBefore('/')
                    top.isNotEmpty() && File(dest, top).exists()
                }
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (conflict) {
                    MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.overwrite_message)
                        .setPositiveButton(R.string.yes) { _, _ -> extractFlow(arc, type, dest, null) }
                        .setNegativeButton(R.string.no, null)
                        .show()
                } else {
                    extractFlow(arc, type, dest, null)
                }
            }
        }
    }

    private fun extractFlow(arc: File, type: ArchiveType, dest: File, pw: String?, joined: Boolean = false) {
        val existed = dest.exists()
        val joinDir = File(cacheDir, "join")
        requestNotificationPermission()
        JobQueue.enqueue(
            this,
            getString(R.string.extracting) + " " + arc.name,
            "extract",
            ExtractMeta(arc, type, dest, existed, joined)
        ) { job ->
            var src = arc
            var tmp: File? = null
            if (joined) {
                val t = File(joinDir, Splitter.baseName(arc))
                Splitter.join(Splitter.partsOf(arc), t, job)
                tmp = t
                src = t
            }
            try {
                Archives.extract(src, type, pw, dest, job)
            } finally {
                tmp?.delete()
            }
        }
    }

    // ---------------------------------------------------------------- split / join / install

    private fun joinParts(first: FileEntry) {
        val f = first.file
        val parts = Splitter.partsOf(f)
        if (parts.isEmpty()) {
            toast(R.string.missing_parts)
            return
        }
        val parent = f.parentFile ?: currentDir
        val out = FileOps.uniqueTarget(parent, Splitter.baseName(f)) { it.exists() }
        requestNotificationPermission()
        JobQueue.enqueue(this, getString(R.string.joining) + " " + first.name, "join") { job ->
            Splitter.join(parts, out, job)
            null
        }
    }

    private fun joinAndExtract(first: FileEntry, type: ArchiveType) {
        val f = first.file
        val parent = f.parentFile ?: currentDir
        val folderName = Archives.folderNameFor(Splitter.baseName(f))
        extractFlow(f, type, FileOps.uniqueTarget(parent, folderName) { it.exists() }, null, true)
    }

    private fun installBundle(f: File) = BundleInstallUi.show(this, f)
    private fun viewContents(arc: File, type: ArchiveType, pw: String?) {
        runJob(R.string.reading_archive, { _ -> Archives.list(arc, type, pw) }) { r ->
            r.onSuccess { items ->
                if (items.isEmpty()) toast(R.string.archive_empty) else enterArchive(ArcSession(arc, type, pw, items))
            }.onFailure { t ->
                when (t) {
                    is PasswordRequired -> askPassword(false) { viewContents(arc, type, it) }
                    is WrongPassword -> askPassword(true) { viewContents(arc, type, it) }
                    else -> if (looksDamaged(t)) offerRecovery(arc, type, t.message ?: t.javaClass.simpleName) else showError(t)
                }
            }
        }
    }

    // ================================================================ archive browsing (inside the main list)

    /** Inside an archive: Copy and Delete stay, Cut goes away; ZIP-only editing is hidden for other formats. */
    private fun styleSelectionBar(arcMode: Boolean) {
        for (id in intArrayOf(R.id.selCut, R.id.selCompress, R.id.selShare)) {
            findViewById<View>(id).visibility = if (arcMode) View.GONE else View.VISIBLE
        }
        val editable = arcSession?.type == ArchiveType.ZIP
        findViewById<View>(R.id.selDelete).visibility = if (arcMode && !editable) View.GONE else View.VISIBLE
    }

    private fun enterArchive(s: ArcSession) {
        actionMode?.finish()
        closeSearch()
        query = ""
        searchResults = null
        pruneArcView(s)
        arcSession = s
        showTab(TAB_FILES)
        invalidateOptionsMenu()
        refresh()
    }

    private fun leaveArchive() {
        actionMode?.finish()
        closeSearch()
        query = ""
        arcSession = null
        invalidateOptionsMenu()
        refresh()
    }

    /** One folder up inside the archive; at the top of the archive it returns to the folder list. */
    private fun arcUp() {
        val s = arcSession ?: return
        if (s.prefix.isEmpty()) {
            leaveArchive()
            return
        }
        val p = s.prefix.trimEnd('/')
        val i = p.lastIndexOf('/')
        s.prefix = if (i < 0) "" else p.substring(0, i + 1)
        closeSearch()
        refresh()
    }

    /** Path bar: jump to the folder [depth] levels below the top of the archive. */
    private fun arcJump(depth: Int) {
        val s = arcSession ?: return
        val parts = s.prefix.trim('/').split('/').filter { it.isNotEmpty() }
        s.prefix = if (depth <= 0) "" else parts.take(depth).joinToString("/") + "/"
        closeSearch()
        actionMode?.finish()
        refresh()
    }

    private fun arcEnter(e: FileEntry) {
        val s = arcSession ?: return
        s.prefix += e.name + "/"
        closeSearch()
        refresh()
    }

    /** The files and folders of the current folder inside the archive, as entries for the normal list. */
    private fun arcEntries(s: ArcSession): List<FileEntry> {
        val map = LinkedHashMap<String, FileEntry>()
        val children = HashMap<String, HashSet<String>>()
        for (item in s.items) {
            val full = item.name.replace('\\', '/').trim('/')
            if (!full.startsWith(s.prefix)) continue
            val rest = full.substring(s.prefix.length)
            if (rest.isEmpty()) continue
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                val n = rest.substring(0, slash)
                val child = rest.substring(slash + 1).substringBefore('/')
                if (child.isNotEmpty()) children.getOrPut(n) { HashSet() }.add(child)
                if (!map.containsKey(n)) map[n] = FileEntry(ARC + s.prefix + n, n, true, 0L, 0L)
            } else if (item.isDir) {
                map[rest] = FileEntry(ARC + s.prefix + rest, rest, true, 0L, item.modified)
            } else {
                map[rest] = FileEntry(ARC + s.prefix + rest, rest, false, item.size, item.modified)
            }
        }
        return map.values.map { if (it.isDir) it.copy(count = children[it.name]?.size ?: 0) else it }
    }

    private fun onArcClick(e: FileEntry, s: ArcSession) {
        if (e.isUp) {
            if (actionMode == null) arcUp()
            return
        }
        if (actionMode != null) {
            toggle(e)
            return
        }
        if (e.isDir) arcEnter(e) else openArcEntry(e, s, false)
    }

    /**
     * Archive entries that were already unpacked for viewing. Copying such an entry out of the archive reuses this
     * temporary file instead of unpacking the entry a second time. A cached file only counts while it is unchanged
     * (size and time), so a file that was edited after opening is unpacked again from the archive.
     */
    private class ArcCached(val file: File, val dir: File, val len: Long, val mod: Long)

    /** Insertion ordered, so the oldest unpacked file is the first one to go when the cache gets too big. */
    private val arcViewCache = LinkedHashMap<String, ArcCached>()

    /** Identifies one state of an archive file; the unpacked files of an archive that changed are never reused. */
    private fun arcId(s: ArcSession) =
        s.file.absolutePath + "|" + s.file.length() + "|" + s.file.lastModified() + "|"

    private fun arcCacheKey(s: ArcSession, inner: String) = arcId(s) + inner

    private fun cachedArcFile(s: ArcSession, inner: String): File? {
        val c = arcViewCache[arcCacheKey(s, inner)] ?: return null
        return if (c.file.isFile && c.file.length() == c.len && c.file.lastModified() == c.mod) c.file else null
    }

    /** True when something that is waiting on the clipboard lives inside [dir]. */
    private fun clipInside(dir: File): Boolean {
        val base = dir.absolutePath + File.separator
        return clip.any { it.file.absolutePath.startsWith(base) }
    }

    /**
     * Deletes unpacked view files that can no longer be reused: those of another archive, or of this archive from
     * before it was changed. Files of the archive that is being opened stay, so leaving a ZIP and opening it again
     * (or going back and forth while copying) never unpacks the same file twice. Clipboard files always stay.
     */
    private fun pruneArcView(s: ArcSession) {
        val id = arcId(s)
        val iter = arcViewCache.entries.iterator()
        while (iter.hasNext()) {
            val en = iter.next()
            if (en.key.startsWith(id)) continue
            iter.remove()
            if (!clipInside(en.value.dir)) en.value.dir.deleteRecursively()
        }
    }

    /** Keeps the unpacked view files below [limit] bytes by dropping the oldest ones (never the clipboard files). */
    private fun trimArcView(limit: Long) {
        var total = 0L
        for (c in arcViewCache.values) total += c.len
        if (total <= limit) return
        val iter = arcViewCache.entries.iterator()
        while (iter.hasNext() && total > limit) {
            val en = iter.next()
            if (!iter.hasNext()) break // the newest file is the one that is about to be opened
            if (clipInside(en.value.dir)) continue
            total -= en.value.len
            iter.remove()
            en.value.dir.deleteRecursively()
        }
    }

    /** Removes unpacked files left over from an earlier run of the app (the cache is only valid within one run). */
    private fun sweepOldArcFiles() {
        if (arcSwept) return
        arcSwept = true
        val old = listOf("arcview", "arcclip").map { File(cacheDir, it) }.filter { it.exists() }
        if (old.isEmpty()) return
        thread(name = "arc-sweep") { for (d in old) d.deleteRecursively() }
    }

    /** Extracts one entry into the cache and hands the temporary file to [then]. */
    private fun extractArcEntry(e: FileEntry, s: ArcSession, then: (File) -> Unit) {
        val inner = e.path.removePrefix(ARC)
        val already = cachedArcFile(s, inner)
        if (already != null) {
            then(already)
            return
        }
        val key = arcCacheKey(s, inner)
        val dest = File(cacheDir, "arcview/" + System.nanoTime())
        runJob(R.string.extracting, { job ->
            dest.mkdirs()
            Archives.extract(s.file, s.type, s.pw, dest, job, setOf(inner))
            File(dest, inner)
        }) { r ->
            r.onSuccess { f ->
                if (f.isFile) {
                    arcViewCache[key] = ArcCached(f, dest, f.length(), f.lastModified())
                    trimArcView(ARC_CACHE_LIMIT)
                    then(f)
                } else {
                    toast(R.string.failed)
                }
            }.onFailure { t ->
                when (t) {
                    is PasswordRequired -> askPassword(false) { s.pw = it; extractArcEntry(e, s, then) }
                    is WrongPassword -> askPassword(true) { s.pw = it; extractArcEntry(e, s, then) }
                    else -> showError(t)
                }
            }
        }
    }

    private fun openArcEntry(e: FileEntry, s: ArcSession, chooser: Boolean) {
        extractArcEntry(e, s) { f ->
            if (chooser) openWithIntent(f, true) else openEntry(f.toEntry())
        }
    }

    private fun arcExtractJob(s: ArcSession, only: Set<String>?, dest: File, strip: String) {
        actionMode?.finish()
        requestNotificationPermission()
        JobQueue.enqueue(
            this,
            getString(R.string.extracting) + " " + s.file.name,
            "extract",
            ArcExtractMeta(s, only, dest, strip)
        ) { job ->
            Archives.extract(s.file, s.type, s.pw, dest, job, only, strip)
            null
        }
    }

    /**
     * Copy from inside an archive (ZArchiver style): nothing is unpacked now. The selection waits on the clipboard and
     * "Paste" unpacks it straight into the folder that is open then, in one pass over the archive.
     */
    private fun arcCopyEntries(s: ArcSession, entries: List<FileEntry>) {
        val items = entries.filter { !it.isUp }
        if (items.isEmpty()) return
        arcClip = ArcClip(s.file, s.type, s.pw, arcId(s), s.prefix, items)
        clip = items
        clipCut = false
        actionMode?.finish()
        updatePasteInfo()
        showPasteTarget()
        // copy done: leave the archive view and go back to the folder list, ready to paste
        leaveArchive()
    }

    /** Paste of items copied inside an archive: asks about name clashes, then unpacks them into the open folder. */
    private fun pasteFromArchive(ac: ArcClip) {
        val dest = currentDir
        if (!dest.isDirectory || !dest.canWrite()) {
            toast(R.string.failed)
            return
        }
        requestNotificationPermission()
        PasteConflicts.resolve(this, prefs, ac.items, dest, false, false) { decisions ->
            if (decisions != null) {
                enqueueArcPaste(ac, dest, decisions)
                clearClip()
            }
        }
    }

    private fun enqueueArcPaste(ac: ArcClip, dest: File, decisions: Map<String, Int>) {
        val items = ac.items
        // files that were already unpacked for viewing (and are unchanged) are copied from there, not unpacked again
        val reuse = HashMap<String, File>()
        for (e in items) {
            if (e.isDir) continue
            val c = arcViewCache[ac.id + ArcPaste.innerOf(e)] ?: continue
            if (c.file.isFile && c.file.length() == c.len && c.file.lastModified() == c.mod) reuse[e.path] = c.file
        }
        JobQueue.enqueue(
            this,
            getString(R.string.extracting) + " " + ac.file.name,
            "paste",
            ArcPasteMeta(ac, dest, decisions)
        ) { job ->
            ArcPaste.run(ac, items, dest, decisions, reuse, job)
        }
    }

    /** Runs a change on the ZIP file, then reloads the archive listing. */
    private fun arcModify(s: ArcSession, titleRes: Int, work: (Job) -> Unit) {
        runJob(titleRes, { job ->
            work(job)
            Archives.list(s.file, s.type, s.pw)
        }) { r ->
            r.onSuccess { items ->
                s.items = items
                actionMode?.finish()
                refresh()
            }.onFailure { t ->
                if (t is NameExists) toast(R.string.already_exists) else showError(t)
                refresh()
            }
        }
    }

    private fun askArcRename(s: ArcSession, e: FileEntry) {
        askText(R.string.rename, e.name, e.isDir) { name ->
            if (!Names.isValid(name)) return@askText toast(R.string.invalid_name)
            if (name != e.name) {
                val path = e.path.removePrefix(ARC)
                arcModify(s, R.string.renaming) { Archives.zipRename(s.file, path, name) }
            }
        }
    }

    private fun confirmArcDelete(s: ArcSession, items: List<FileEntry>) {
        if (items.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.delete_confirm, items.size))
            .setPositiveButton(R.string.delete) { _, _ ->
                val paths = items.map { it.path.removePrefix(ARC) }
                arcModify(s, R.string.deleting) { Archives.zipDelete(s.file, paths) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Paste while a ZIP is open: the clipboard items are added to the folder of the archive that is shown. */
    private fun pasteIntoArchive(s: ArcSession) {
        if (s.type != ArchiveType.ZIP) {
            toast(R.string.arc_zip_only)
            return
        }
        val ac = arcClip
        val cut = clipCut
        // items copied inside an archive are not on disk yet: they are unpacked to a temporary folder for this
        val files: List<File> = if (ac != null) emptyList() else clip.map { it.file }.filter { it.exists() }
        if (ac == null && files.isEmpty()) {
            clearClip()
            return
        }
        if (files.any { FileOps.isInside(s.file, it) }) {
            toast(R.string.arc_paste_self)
            return
        }
        val prefix = s.prefix
        runJob(R.string.adding_to_archive, { job ->
            if (ac != null) {
                val tmp = File(cacheDir, "arcclip/" + System.nanoTime())
                try {
                    tmp.mkdirs()
                    Archives.extract(ac.file, ac.type, ac.pw, tmp, job, ac.items.map { ArcPaste.innerOf(it) }.toSet(), ac.strip)
                    Archives.zipAdd(s.file, (tmp.listFiles() ?: emptyArray()).toList(), prefix, s.pw, job)
                } finally {
                    tmp.deleteRecursively()
                }
            } else {
                Archives.zipAdd(s.file, files, prefix, s.pw, job)
                if (cut) {
                    for (f in files) {
                        job.check()
                        FileOps.delete(f, job)
                    }
                }
            }
            Archives.list(s.file, s.type, s.pw)
        }) { r ->
            r.onSuccess { items ->
                s.items = items
                clearClip()
                refresh()
            }.onFailure { t ->
                when (t) {
                    is PasswordRequired -> askPassword(false) {
                        if (ac != null && ac.file != s.file) ac.pw = it else s.pw = it
                        pasteIntoArchive(s)
                    }
                    else -> {
                        showError(t)
                        refresh()
                    }
                }
            }
        }
    }

    private fun arcExtractAll() {
        val s = arcSession ?: return
        val base = s.file.parentFile ?: currentDir
        FolderPicker.show(this, base, prefs.showHidden) { dest -> arcExtractJob(s, null, dest, "") }
    }

    private fun showArcSheet(items: List<FileEntry>) {
        val s = arcSession ?: return
        if (items.isEmpty()) return
        val single = items.size == 1
        val first = items[0]
        val editable = s.type == ArchiveType.ZIP
        val actions = ArrayList<SheetAction>()
        if (single && first.isDir) {
            actions.add(SheetAction(R.drawable.ic_folder_open, getString(R.string.open)) { arcEnter(first) })
        } else if (single) {
            // one row: tap = Open, tap the arrow on the right = Open with...
            actions.add(
                SheetAction(R.drawable.ic_open, getString(R.string.open), R.drawable.ic_arrow_outward,
                    { openArcEntry(first, s, true) }) { openArcEntry(first, s, false) }
            )
            // APK / XAPK / APKS / APKM inside the archive: install from the file that was already unpacked for viewing
            if (first.ext == "apk" || ApkInstaller.isBundle(first.name)) {
                actions.add(0, SheetAction(R.drawable.ic_open, getString(R.string.install)) {
                    extractArcEntry(first, s) { f ->
                        if (ApkInstaller.isBundle(f.name)) installBundle(f) else openWithIntent(f)
                    }
                })
            }
        }
        actions.add(SheetAction(R.drawable.ic_copy, getString(R.string.copy), group = QUICK) { arcCopyEntries(s, items) })
        if (editable) {
            actions.add(SheetAction(R.drawable.ic_delete, getString(R.string.delete), group = DANGER) { confirmArcDelete(s, items) })
            if (single) {
                actions.add(SheetAction(R.drawable.ic_edit, getString(R.string.rename), group = QUICK) { askArcRename(s, first) })
            }
        }
        actions.add(SheetAction(R.drawable.ic_info, getString(R.string.properties), group = INFO) {
            if (single) showArcInfo(first, s) else showArcInfoMulti(s, items)
        })
        if (single) {
            if (!first.isDir) {
                actions.add(SheetAction(R.drawable.ic_share, getString(R.string.share), group = QUICK) {
                    extractArcEntry(first, s) { f -> shareFiles(listOf(f.toEntry())) }
                })
            }
        }
        presentSheet(items, actions)
    }

    private fun showArcInfoMulti(s: ArcSession, items: List<FileEntry>) {
        var files = 0
        var total = 0L
        val dirs = HashSet<String>()
        for (e in items) {
            val path = e.path.removePrefix(ARC)
            if (!e.isDir) {
                files++
                total += e.size
                continue
            }
            dirs.add(path)
            for (it in s.items) {
                val n = it.name.replace('\\', '/').trim('/')
                if (!n.startsWith("$path/")) continue
                if (!it.isDir) {
                    files++
                    total += it.size
                }
                var d = if (it.isDir) n else n.substringBeforeLast('/', "")
                while (d.length > path.length) {
                    dirs.add(d)
                    d = d.substringBeforeLast('/', "")
                }
            }
        }
        val folders = items.count { it.isDir }
        val sb = StringBuilder()
        sb.append(getString(R.string.selected_count, items.size)).append('\n')
        sb.append(getString(R.string.items_summary, items.size - folders, folders)).append('\n')
        sb.append("Archive: ").append(s.file.name).append('\n')
        showSizedInfo(sb.toString(), getString(R.string.prop_total), total, getString(R.string.prop_contents, files, dirs.size))
    }

    /** An Information dialog with text above and below the size line (which has the unit pill). */
    private fun showSizedInfo(head: String, label: String, bytes: Long, tail: String) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        fun line(t: String) {
            if (t.isNotBlank()) box.addView(TextView(this).apply { setTextIsSelectable(true); text = t.trim() })
        }
        line(head)
        box.addView(SizeInfo(this, label).also { it.bytes = bytes }.view)
        line(tail)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.properties)
            .setView(box)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showArcInfo(e: FileEntry, s: ArcSession) {
        val sb = StringBuilder()
        sb.append("Name: ").append(e.name).append('\n')
        sb.append("Path: ").append(e.path.removePrefix(ARC)).append('\n')
        sb.append("Archive: ").append(s.file.name).append('\n')
        if (e.isDir) sb.append("Items: ").append(maxOf(e.count, 0)).append('\n')
        val modified = if (e.modified > 0L) {
            "Modified: " + SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(e.modified))
        } else {
            ""
        }
        if (!e.isDir) {
            showSizedInfo(sb.toString(), getString(R.string.prop_size), e.size, modified)
            return
        }
        sb.append(modified)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.properties)
            .setMessage(sb.toString().trimEnd())
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun askPassword(wrong: Boolean, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = getString(R.string.password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(10), dp(20), 0)
            addView(
                input,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
        val b = MaterialAlertDialogBuilder(this).setTitle(R.string.enter_password).setView(box)
        if (wrong) b.setMessage(R.string.wrong_password)
        b.setPositiveButton(android.R.string.ok) { _, _ ->
            val t = input.text.toString()
            if (t.isNotEmpty()) onOk(t)
        }
        b.setNegativeButton(R.string.cancel, null)
        b.show()
    }

    private fun showCompressDialog(items: List<FileEntry>) {
        if (items.isEmpty()) return
        val first = items[0]
        CompressScreen.show(this, prefs, items, currentDir) { o ->
            val type = o.type
            val level = o.level
            val pw = o.password
            val encryption = o.encryption
            val volumeBytes = o.volumeBytes
            val deleteSources = o.deleteSources
            val sources = items.map { it.file }
            val here = if (tab != TAB_FILES || page.category != NO_CATEGORY) first.file.parentFile ?: currentDir else currentDir
            val dir = if (prefs.useArchiveFolder && prefs.archiveFolder.isNotEmpty()) {
                File(prefs.archiveFolder).also { it.mkdirs() }
            } else {
                here
            }
            val out = FileOps.uniqueTarget(dir, o.name + type.ext) {
                it.exists() || File(it.path + ".001").exists()
            }
            actionMode?.finish()
            requestNotificationPermission()
            JobQueue.enqueue(
                this,
                getString(R.string.compressing) + " " + out.name,
                "compress",
                CompressMeta(items)
            ) { job ->
                Archives.compress(sources, out, type, level, pw, job, volumeBytes, encryption)
                // only reached when the archive was created successfully
                if (deleteSources) {
                    for (f in sources) {
                        job.check()
                        if (FileOps.isInside(out, f)) continue // never delete the folder that holds the new archive
                        job.report(f.name, 0, 0)
                        val viaRoot = rootAllowed(f.path, true) && f.parentFile?.canWrite() != true
                        if (viaRoot) RootShell.delete(f.path) else FileOps.delete(f, job)
                    }
                }
                null
            }
        }
    }

    // ================================================================ jobs / dialogs

    private fun <T> runJob(titleRes: Int, work: (Job) -> T, done: (Result<T>) -> Unit) {
        val job = Job()
        val label = TextView(this).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(attrColor(android.R.attr.textColorSecondary))
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 100
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
            addView(label)
            addView(
                bar,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setView(box)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener { btn ->
            fun abort() {
                job.cancelled = true
                btn.isEnabled = false
                label.text = getString(R.string.cancelling)
            }
            if (prefs.abortConfirm) {
                MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.abort_confirm)
                    .setPositiveButton(R.string.yes) { _, _ -> abort() }
                    .setNegativeButton(R.string.no, null)
                    .show()
            } else {
                abort()
            }
        }
        job.listener = { text, pct ->
            runOnUiThread {
                if (!job.cancelled) label.text = text
                if (pct < 0) {
                    bar.isIndeterminate = true
                } else {
                    bar.isIndeterminate = false
                    bar.progress = pct
                }
            }
        }
        thread {
            val r = runCatching { work(job) }
            runOnUiThread {
                job.listener = null
                dialog.dismiss()
                done(r)
            }
        }
    }

    private fun showError(t: Throwable) {
        if (t is CancelledException) {
            toast(R.string.cancelled)
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.failed)
            .setMessage(if (t.message == "split_too_many") getString(R.string.split_too_many) else (t.message ?: t.javaClass.simpleName))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    // ================================================================ permission

    private fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }

    private fun requestAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                1
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) checkAccess()
    }
}
