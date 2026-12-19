package com.filezy.app

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.TextUtils
import android.view.DragEvent
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.Charset
import kotlin.concurrent.thread

/**
 * Two folder lists at once, each with its own tabs. Drag files from one list and drop them on the other one (or on
 * a folder) to copy or move them. Side by side on wide screens (tablets, unfolded foldables), stacked on phones.
 */
class DualPaneActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_DIR = "dir"
        private const val MAX_TABS = 8
        private const val DROP_TINT = 0x221E88E5
        private const val SIDE_MIN_DP = 340
    }

    /** What is being dragged: the entries and the pane they came from. */
    private class DragPayload(val fromPane: Int, val items: List<FileEntry>) {
        val paths: Set<String> = items.map { it.path }.toSet()
    }

    private lateinit var prefs: Prefs
    private lateinit var panesBox: LinearLayout
    private lateinit var divider: View
    private lateinit var panes: Array<Pane>
    private var activeIndex = 0
    private val storageRoot: File = Environment.getExternalStorageDirectory()
    private var appliedKey = ""

    private lateinit var taskBar: View
    private lateinit var taskTitle: TextView
    private lateinit var taskText: TextView
    private lateinit var taskProgress: ProgressBar
    private lateinit var taskPause: Button

    private lateinit var headerTitle: TextView
    private lateinit var headerInfo: TextView
    private lateinit var dualNav: View
    private lateinit var dualActions: View
    private lateinit var navBack: View
    private lateinit var navForward: View
    private lateinit var navUp: View

    private lateinit var actCopy: View
    private lateinit var actMove: View
    private lateinit var actDelete: View
    private lateinit var actRename: View
    private lateinit var actMore: View

    private val jobListener = object : JobQueue.Listener {
        override fun onChanged() {
            updateTaskBar()
        }

        override fun onFinished(task: JobQueue.Task) {
            handleFinished(task)
        }
    }

    // ================================================================ one pane

    private inner class Pane(val index: Int, val root: View) {
        val tabs = ArrayList<File>()
        var active = 0

        val tabStrip: LinearLayout = root.findViewById(R.id.paneTabs)
        val tabScroll: HorizontalScrollView = root.findViewById(R.id.paneTabsScroll)
        val activeBar: View = root.findViewById(R.id.paneActiveBar)
        val recycler: RecyclerView = root.findViewById(R.id.paneList)
        val swipe: SwipeRefreshLayout = root.findViewById(R.id.paneSwipe)
        val empty: TextView = root.findViewById(R.id.paneEmpty)

        var entries: List<FileEntry> = emptyList()
        private var generation = 0
        private var scrollDir = 0
        private var scrolling = false

        val adapter = FileAdapter(
            prefs,
            onClick = { onItemClick(this, it) },
            onLongClick = { onItemLongClick(this, it) },
            onIconClick = { onIconClick(this, it) },
            onIconLongClick = { if (prefs.quickPeek && !it.isUp) QuickPeek.show(this@DualPaneActivity, it) },
            paneStyle = true
        )

        // places visited in this pane, for the Back / Forward buttons
        private val back = ArrayList<File>()
        private val forward = ArrayList<File>()
        var folderCount = 0
        var fileCount = 0

        val canBack: Boolean get() = back.isNotEmpty()
        val canForward: Boolean get() = forward.isNotEmpty()

        val dir: File get() = tabs[active]

        fun setup() {
            root.isSaveFromParentEnabled = false
            swipe.setOnRefreshListener { refresh() }
            recycler.adapter = adapter
            recycler.setHasFixedSize(true)
            recycler.setItemViewCacheSize(12)
            (recycler.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
            recycler.setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) setActive(index)
                false
            }
            root.setOnDragListener { _, ev -> onDragEvent(this, ev) }
            applyListMode()
            rebuildTabs()
        }

        fun applyListMode() {
            adapter.refreshPrefs()
            val lm = recycler.layoutManager
            if (prefs.listMode == 2) {
                val w = if (root.width > 0) root.width else resources.displayMetrics.widthPixels / 2
                val span = maxOf(2, (w / resources.displayMetrics.density / 100f).toInt())
                if (lm is GridLayoutManager) lm.spanCount = span else recycler.layoutManager = GridLayoutManager(this@DualPaneActivity, span)
            } else if (lm == null || lm is GridLayoutManager) {
                recycler.layoutManager = LinearLayoutManager(this@DualPaneActivity)
            }
        }

        // ---- listing

        fun refresh() {
            val gen = ++generation
            val d = dir
            thread {
                var list: List<FileEntry>? = null
                var unreadable = false
                val local = d.listFiles()
                if (local != null) {
                    list = local.map { it.toEntry() }
                } else if (FileTransfer.rootAllowed(prefs, d.absolutePath, false)) {
                    list = RootShell.list(d.absolutePath)
                    unreadable = list == null
                } else {
                    unreadable = true
                }
                val result = list ?: emptyList()
                runOnUiThread {
                    if (!isDestroyed && gen == generation) applyEntries(result, unreadable)
                }
            }
        }

        private fun applyEntries(list: List<FileEntry>, unreadable: Boolean) {
            swipe.isRefreshing = false
            applyListMode()
            val visible = if (prefs.showHidden) list else list.filter { !it.name.startsWith(".") }
            val base: Comparator<FileEntry> = when (prefs.sortMode) {
                1 -> compareByDescending<FileEntry> { it.size }
                2 -> compareByDescending<FileEntry> { it.modified }
                3 -> compareBy<FileEntry> { it.ext }.thenBy { it.nameLower }
                else -> compareBy<FileEntry> { it.nameLower }
            }
            val cmp: Comparator<FileEntry> = if (prefs.sortDesc) base.reversed() else base
            val body = visible.sortedWith(compareBy<FileEntry> { !it.isDir }.then(cmp))
            entries = body
            folderCount = body.count { it.isDir }
            fileCount = body.size - folderCount
            val parent = dir.parentFile
            val up = if (parent != null && Browse.canGoUp(this@DualPaneActivity, prefs, dir)) {
                FileEntry(parent.absolutePath, "..", true, 0L, 0L, "", true)
            } else {
                null
            }
            adapter.submit(if (up != null) listOf(up) + body else body, false)
            empty.setText(if (unreadable) R.string.cannot_read else R.string.empty_folder)
            empty.visibility = if (body.isEmpty()) View.VISIBLE else View.GONE
            updateSelection()
            updateActions()
        }

        fun open(d: File, record: Boolean = true) {
            if (!Browse.allowed(this@DualPaneActivity, prefs, d)) {
                Toast.makeText(this@DualPaneActivity, R.string.browse_needs_root, Toast.LENGTH_SHORT).show()
                return
            }
            val old = tabs[active]
            if (record && d.absolutePath != old.absolutePath) {
                back.add(old)
                if (back.size > 50) back.removeAt(0)
                forward.clear()
            }
            tabs[active] = d
            adapter.clearSelection()
            rebuildTabs()
            refresh()
        }

        fun goBack() {
            if (back.isEmpty()) return
            forward.add(dir)
            open(back.removeAt(back.size - 1), false)
        }

        fun goForward() {
            if (forward.isEmpty()) return
            back.add(dir)
            open(forward.removeAt(forward.size - 1), false)
        }

        private fun clearHistory() {
            back.clear()
            forward.clear()
        }

        // ---- chrome

        private fun tabTitle(f: File): String =
            if (f.absolutePath == storageRoot.absolutePath) getString(R.string.internal_storage) else f.name.ifEmpty { "/" }

        fun updateChrome() {
            activeBar.isActivated = index == activeIndex
            tabScroll.visibility = if (tabs.size > 1) View.VISIBLE else View.GONE
        }

        fun updateSelection() {
            updateHeader()
        }

        fun rebuildTabs() {
            tabStrip.removeAllViews()
            tabs.forEachIndexed { i, d ->
                val v = layoutInflater.inflate(R.layout.item_pane_tab, tabStrip, false)
                v.findViewById<TextView>(R.id.paneTabTitle).text = tabTitle(d)
                val close = v.findViewById<View>(R.id.paneTabClose)
                close.visibility = if (tabs.size > 1) View.VISIBLE else View.GONE
                close.setOnClickListener { closeTab(i) }
                v.isSelected = i == active
                v.setOnClickListener {
                    setActive(index)
                    selectTab(i)
                }
                v.setOnLongClickListener {
                    setActive(index)
                    showTabMenu(this, i)
                    true
                }
                tabStrip.addView(v)
            }
            updateChrome()
            tabScroll.post {
                val v = tabStrip.getChildAt(active)
                if (v != null) tabScroll.smoothScrollTo(maxOf(0, v.left - dp(32)), 0)
            }
        }

        fun addTab(d: File) {
            if (tabs.size >= MAX_TABS) {
                Toast.makeText(this@DualPaneActivity, getString(R.string.dual_max_tabs, MAX_TABS), Toast.LENGTH_SHORT).show()
                return
            }
            tabs.add(active + 1, d)
            active += 1
            clearHistory()
            adapter.clearSelection()
            rebuildTabs()
            refresh()
        }

        fun selectTab(i: Int) {
            if (i == active || i !in tabs.indices) return
            active = i
            clearHistory()
            adapter.clearSelection()
            rebuildTabs()
            refresh()
        }

        fun closeTab(i: Int) {
            if (tabs.size <= 1 || i !in tabs.indices) return
            tabs.removeAt(i)
            if (active > i) {
                active -= 1
            } else if (active == i) {
                active = minOf(i, tabs.size - 1)
            }
            clearHistory()
            adapter.clearSelection()
            rebuildTabs()
            refresh()
        }

        fun closeOthers(i: Int) {
            if (i !in tabs.indices) return
            val keep = tabs[i]
            tabs.clear()
            tabs.add(keep)
            active = 0
            clearHistory()
            adapter.clearSelection()
            rebuildTabs()
            refresh()
        }

        // ---- drag and drop helpers

        /** The row under the given point (in this pane's coordinates), if any. */
        fun entryAt(x: Float, y: Float): FileEntry? {
            val a = IntArray(2)
            val b = IntArray(2)
            recycler.getLocationInWindow(a)
            root.getLocationInWindow(b)
            val child = recycler.findChildViewUnder(x - (a[0] - b[0]), y - (a[1] - b[1])) ?: return null
            val pos = recycler.getChildAdapterPosition(child)
            return if (pos == RecyclerView.NO_POSITION) null else adapter.entryAt(pos)
        }

        fun hover(x: Float, y: Float, payload: DragPayload) {
            val e = entryAt(x, y)
            adapter.highlightPath = if (e != null && e.isDir && e.path !in payload.paths) e.path else null
            // scroll the list while the finger is near its top or bottom edge
            val a = IntArray(2)
            val b = IntArray(2)
            recycler.getLocationInWindow(a)
            root.getLocationInWindow(b)
            val ry = y - (a[1] - b[1])
            val edge = dp(56)
            scrollDir = when {
                ry < edge -> -1
                ry > recycler.height - edge -> 1
                else -> 0
            }
            if (scrollDir != 0 && !scrolling) {
                scrolling = true
                recycler.postOnAnimation(scroller)
            }
        }

        private val scroller = object : Runnable {
            override fun run() {
                if (scrollDir == 0) {
                    scrolling = false
                    return
                }
                recycler.scrollBy(0, scrollDir * dp(10))
                recycler.postOnAnimation(this)
            }
        }

        fun endHover() {
            adapter.highlightPath = null
            scrollDir = 0
            root.setBackgroundColor(Color.TRANSPARENT)
        }
    }

    // ================================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Appearance.apply(this, prefs)
        appliedKey = Appearance.key(prefs)
        setContentView(R.layout.activity_dual)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        val titleView = layoutInflater.inflate(R.layout.toolbar_dual_title, null)
        headerTitle = titleView.findViewById(R.id.dualTitle)
        headerInfo = titleView.findViewById(R.id.dualSubtitle)
        titleView.setOnClickListener { showPlaces(panes[activeIndex]) }
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowTitleEnabled(false)
            setDisplayShowCustomEnabled(true)
            setCustomView(
                titleView,
                androidx.appcompat.app.ActionBar.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }

        panesBox = findViewById(R.id.dualPanes)
        divider = findViewById(R.id.paneDivider)
        panes = arrayOf(Pane(0, findViewById(R.id.paneLeft)), Pane(1, findViewById(R.id.paneRight)))

        taskBar = findViewById(R.id.taskBar)
        taskTitle = findViewById(R.id.taskTitle)
        taskText = findViewById(R.id.taskText)
        taskProgress = findViewById(R.id.taskProgress)
        taskPause = findViewById(R.id.taskPause)
        taskPause.setOnClickListener { JobQueue.togglePause() }
        findViewById<View>(R.id.taskCancel).setOnClickListener { JobQueue.cancelCurrent() }

        dualNav = findViewById(R.id.dualNav)
        dualActions = findViewById(R.id.dualActions)
        navBack = findViewById(R.id.navBack)
        navForward = findViewById(R.id.navForward)
        navUp = findViewById(R.id.navUp)
        navBack.setOnClickListener { panes[activeIndex].goBack() }
        navForward.setOnClickListener { panes[activeIndex].goForward() }
        navUp.setOnClickListener { goUp() }
        findViewById<View>(R.id.navAdd).setOnClickListener { showAddMenu() }
        findViewById<View>(R.id.navSwap).apply {
            setOnClickListener { swapPanes() }
            setOnLongClickListener {
                panes[1 - activeIndex].open(panes[activeIndex].dir)
                true
            }
        }

        actCopy = findViewById(R.id.actCopy)
        actMove = findViewById(R.id.actMove)
        actDelete = findViewById(R.id.actDelete)
        actRename = findViewById(R.id.actRename)
        actMore = findViewById(R.id.actMore)
        actCopy.setOnClickListener { copyMoveToOther(false) }
        actMove.setOnClickListener { copyMoveToOther(true) }
        actDelete.setOnClickListener { confirmDelete() }
        actRename.setOnClickListener { renameSelected() }
        findViewById<View>(R.id.actNewFolder).setOnClickListener { newFolder() }
        actMore.setOnClickListener { showMore() }

        restoreState()
        val given = intent.getStringExtra(EXTRA_DIR)
        if (given != null && File(given).isDirectory) {
            panes[0].tabs[panes[0].active] = File(given)
        }
        panes.forEach { it.setup() }
        applyLayout()
        updateActions()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    panes.any { it.adapter.selectedCount > 0 } -> {
                        panes.forEach {
                            it.adapter.clearSelection()
                            it.updateSelection()
                        }
                        updateActions()
                    }
                    canGoUp(panes[activeIndex]) -> goUp()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        Updater.autoCheck(this, prefs)
        if (Appearance.key(prefs) != appliedKey) {
            recreate()
            return
        }
        if (prefs.homeLayout == 0 || prefs.homeLayout == 3) {
            leaveToSinglePage()
            return
        }
        if (prefs.homeLayout != appliedLayout) applyLayout()
        syncArchiveSettings()
        JobQueue.setListener(jobListener)
        panes.forEach { it.refresh() }
    }

    override fun onPause() {
        super.onPause()
        JobQueue.setListener(null)
        saveState()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // fold / unfold, rotation, split screen: same screen, new shape
        applyLayout()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    // ================================================================ layout

    private fun sideBySide(): Boolean = when (prefs.homeLayout) {
        1 -> true
        2 -> false
        else -> resources.configuration.screenWidthDp >= SIDE_MIN_DP
    }

    /** Settings > Homepage is "Single page" or "Swipe left / right": those live in the normal file screen. */
    private fun leaveToSinglePage() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_DIR, panes[activeIndex].dir.absolutePath)
        )
        overridePendingTransition(0, 0)
        finish()
    }

    private var appliedLayout = -1

    private fun applyLayout() {
        appliedLayout = prefs.homeLayout
        val side = sideBySide()
        panesBox.orientation = if (side) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        for (p in panes) {
            p.root.layoutParams = if (side) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
        }
        divider.layoutParams = if (side) {
            LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        }
        panesBox.requestLayout()
        updateActions()
        panes.forEach { p -> p.root.post { p.applyListMode() } }
    }

    // ================================================================ saved tabs

    private fun saveState() {
        try {
            val o = JSONObject()
            for (p in panes) {
                val arr = JSONArray()
                p.tabs.forEach { arr.put(it.absolutePath) }
                o.put("p" + p.index, JSONObject().put("a", p.active).put("t", arr))
            }
            prefs.dualState = o.toString()
        } catch (e: Exception) {
            // not important
        }
    }

    private fun restoreState() {
        try {
            val o = JSONObject(prefs.dualState)
            for (p in panes) {
                val po = o.getJSONObject("p" + p.index)
                val arr = po.getJSONArray("t")
                for (i in 0 until arr.length()) {
                    val f = File(arr.getString(i))
                    if (f.isDirectory && p.tabs.size < MAX_TABS) p.tabs.add(f)
                }
                p.active = po.optInt("a", 0).coerceIn(0, maxOf(0, p.tabs.size - 1))
            }
        } catch (e: Exception) {
            // first start, or the saved text is broken: fall back to the defaults below
        }
        val home = prefs.homeFolder
        for (p in panes) {
            if (p.tabs.isEmpty()) {
                val d = if (p.index == 0 && home.isNotEmpty() && File(home).isDirectory && Browse.allowed(this, prefs, File(home))) File(home) else storageRoot
                p.tabs.add(d)
                p.active = 0
            }
        }
    }

    // ================================================================ menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_dual, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_dual_hidden)?.isChecked = prefs.showHidden
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_dual_select_all -> {
                val p = panes[activeIndex]
                panes[1 - activeIndex].adapter.clearSelection()
                panes[1 - activeIndex].updateSelection()
                p.adapter.selectAll()
                p.updateSelection()
                updateActions()
            }
            R.id.action_dual_add -> showAddMenu()
            R.id.action_dual_swap -> swapPanes()
            R.id.action_dual_mirror -> panes[1 - activeIndex].open(panes[activeIndex].dir)
            R.id.action_dual_sort -> showSortDialog()
            R.id.action_dual_hidden -> {
                prefs.showHidden = !prefs.showHidden
                item.isChecked = prefs.showHidden
                panes.forEach { it.refresh() }
            }
            R.id.action_dual_layout -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.dual_layout)
                    .setSingleChoiceItems(resources.getStringArray(R.array.dual_layout_options), prefs.homeLayout) { d, which ->
                        prefs.homeLayout = which
                        d.dismiss()
                        if (which == 0 || which == 3) leaveToSinglePage() else applyLayout()
                    }
                    .show()
            }
            R.id.action_dual_drop -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.dual_drop)
                    .setSingleChoiceItems(resources.getStringArray(R.array.dual_drop_options), prefs.dualDrop) { d, which ->
                        prefs.dualDrop = which
                        d.dismiss()
                    }
                    .show()
            }
            R.id.action_dual_refresh -> panes.forEach { it.refresh() }
            R.id.action_dual_tools -> showTools()
            R.id.action_dual_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun showTools() {
        val names = arrayOf(
            getString(R.string.tool_junk),
            getString(R.string.tool_compare),
            getString(R.string.tool_apk),
            getString(R.string.tool_dup),
            getString(R.string.tool_wifi_direct),
            getString(R.string.tool_github),
            getString(R.string.tool_drive)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.tools)
            .setItems(names) { _, i ->
                when (i) {
                    0 -> startActivity(Intent(this, JunkCleanerActivity::class.java))
                    1 -> {
                        // compare the folders the two panes show right now
                        val a = panes[0].dir
                        val b = panes[1].dir
                        if (a.absolutePath == b.absolutePath) {
                            toast(R.string.compare_same_folder)
                        } else {
                            startActivity(
                                Intent(this, CompareActivity::class.java)
                                    .putExtra(CompareActivity.EXTRA_A, a.path)
                                    .putExtra(CompareActivity.EXTRA_B, b.path)
                            )
                        }
                    }
                    2 -> startActivity(Intent(this, ApkManagerActivity::class.java))
                    3 -> startActivity(
                        Intent(this, DuplicateFinderActivity::class.java)
                            .putExtra(DuplicateFinderActivity.EXTRA_ROOT, panes[activeIndex].dir.absolutePath)
                    )
                    4 -> startActivity(Intent(this, WifiDirectActivity::class.java))
                    5 -> startActivity(
                        Intent(this, GitHubProjectsActivity::class.java)
                            .putExtra(GitHubProjectsActivity.EXTRA_FOLDER, panes[activeIndex].dir.absolutePath)
                    )
                    6 -> startActivity(Intent(this, DriveBackupActivity::class.java))
                }
            }
            .show()
    }

    private fun showSortDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sort_by)
            .setSingleChoiceItems(resources.getStringArray(R.array.sort_options), prefs.sortMode) { d, which ->
                prefs.sortMode = which
                d.dismiss()
                panes.forEach { it.refresh() }
            }
            .show()
    }

    private fun swapPanes() {
        val a = panes[0]
        val b = panes[1]
        val tabsA = ArrayList(a.tabs)
        val activeA = a.active
        a.tabs.clear()
        a.tabs.addAll(b.tabs)
        a.active = b.active
        b.tabs.clear()
        b.tabs.addAll(tabsA)
        b.active = activeA
        for (p in panes) {
            p.adapter.clearSelection()
            p.rebuildTabs()
            p.refresh()
        }
        updateActions()
    }

    // ================================================================ navigation

    private fun setActive(i: Int) {
        if (activeIndex == i) return
        activeIndex = i
        panes.forEach { it.updateChrome() }
        updateActions()
    }

    private fun canGoUp(p: Pane): Boolean {
        if (p.dir.parentFile == null) return false
        return Browse.canGoUp(this, prefs, p.dir)
    }

    private fun goUp() {
        val p = panes[activeIndex]
        if (canGoUp(p)) p.dir.parentFile?.let { p.open(it) }
    }

    private fun showPlaces(p: Pane) {
        val labels = ArrayList<String>()
        val dirs = ArrayList<File>()
        if (prefs.rootMode && prefs.showRootPlace) {
            labels.add("ROOT")
            dirs.add(File("/"))
        }
        labels.add(getString(R.string.device_storage))
        dirs.add(storageRoot)
        getExternalFilesDirs(null).drop(1).filterNotNull().forEach { d ->
            val path = d.absolutePath.substringBefore("/Android/data")
            if (path != d.absolutePath) {
                labels.add(getString(R.string.sd_card))
                dirs.add(File(path))
            }
        }
        for (n in listOf("Download", "DCIM", "Pictures", "Movies", "Music", "Documents")) {
            val f = File(storageRoot, n)
            if (f.isDirectory) {
                labels.add(n)
                dirs.add(f)
            }
        }
        val other = panes[1 - p.index]
        labels.add(getString(R.string.dual_mirror))
        dirs.add(other.dir)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dual_places)
            .setItems(labels.toTypedArray()) { _, i -> p.open(dirs[i]) }
            .show()
    }

    private fun showTabMenu(p: Pane, tab: Int) {
        val labels = arrayOf(
            getString(R.string.dual_duplicate_tab),
            getString(R.string.dual_close_others),
            getString(R.string.dual_close_tab)
        )
        MaterialAlertDialogBuilder(this)
            .setItems(labels) { _, i ->
                when (i) {
                    0 -> {
                        p.selectTab(tab)
                        p.addTab(p.dir)
                    }
                    1 -> p.closeOthers(tab)
                    2 -> p.closeTab(tab)
                }
            }
            .show()
    }

    // ================================================================ item interaction

    private fun onItemClick(p: Pane, e: FileEntry) {
        setActive(p.index)
        if (e.isUp) {
            p.open(e.file)
            return
        }
        if (p.adapter.selectedCount > 0) {
            toggle(p, e)
            return
        }
        if (e.isDir) p.open(e.file) else FileOpener.open(this, prefs, e, p.entries)
    }

    /** Tapping the icon on the left selects / unselects the item. */
    private fun onIconClick(p: Pane, e: FileEntry) {
        setActive(p.index)
        if (e.isUp) {
            p.open(e.file)
            return
        }
        toggle(p, e)
    }

    private fun toggle(p: Pane, e: FileEntry) {
        val other = panes[1 - p.index]
        if (other.adapter.selectedCount > 0) {
            other.adapter.clearSelection()
            other.updateSelection()
        }
        p.adapter.toggle(e)
        p.updateSelection()
        updateActions()
    }

    private fun updateActions() {
        val has = panes.any { it.adapter.selectedCount > 0 }
        for (v in listOf(actCopy, actMove, actDelete, actRename, actMore)) {
            v.isEnabled = has
            v.alpha = if (has) 1f else 0.4f
        }
        dualActions.visibility = if (has) View.VISIBLE else View.GONE
        dualNav.visibility = if (has) View.GONE else View.VISIBLE
        val p = panes[activeIndex]
        setNavEnabled(navBack, p.canBack)
        setNavEnabled(navForward, p.canForward)
        setNavEnabled(navUp, canGoUp(p))
        updateHeader()
    }

    private fun setNavEnabled(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.35f
    }

    /** Path of the active pane on the first line; folder / file counts and free space (or the selection) below. */
    private fun updateHeader() {
        if (!::headerTitle.isInitialized) return
        val p = panes[activeIndex]
        val path = p.dir.absolutePath
        headerTitle.text = if (path.endsWith("/")) path else "$path/"
        val sel = p.adapter.selectedCount
        headerInfo.text = if (sel > 0) {
            getString(R.string.dual_info_sel, sel, p.folderCount, p.fileCount)
        } else {
            getString(R.string.dual_info, p.folderCount, p.fileCount, diskText(p.dir))
        }
    }

    private fun diskText(d: File): String {
        return try {
            val st = android.os.StatFs(d.absolutePath)
            val total = st.totalBytes
            val used = total - st.availableBytes
            val g = 1024.0 * 1024.0 * 1024.0
            String.format(java.util.Locale.US, "%.2fG/%.2fG", used / g, total / g)
        } catch (e: Exception) {
            "-"
        }
    }

    private fun showAddMenu() {
        val labels = arrayOf(getString(R.string.dual_new_tab), getString(R.string.dual_new_folder), getString(R.string.new_file))
        MaterialAlertDialogBuilder(this)
            .setItems(labels) { _, i ->
                when (i) {
                    0 -> panes[activeIndex].let { it.addTab(it.dir) }
                    1 -> newFolder()
                    2 -> newFile()
                }
            }
            .show()
    }

    private fun newFile() {
        val p = panes[activeIndex]
        askText(R.string.new_file, "") { name ->
            val target = File(p.dir, name)
            val viaRoot = FileTransfer.rootAllowed(prefs, p.dir.path, true) && !p.dir.canWrite()
            thread {
                val exists = if (viaRoot) RootShell.exists(target.path) else target.exists()
                val ok = !exists && (if (viaRoot) RootShell.touch(target.path) else try {
                    target.createNewFile()
                } catch (e: Exception) {
                    false
                })
                runOnUiThread {
                    if (exists) toast(R.string.already_exists) else if (!ok) toast(R.string.failed)
                    panes.forEach { it.refresh() }
                }
            }
        }
    }

    private fun selectionPane(): Pane? {
        val a = panes[activeIndex]
        if (a.adapter.selectedCount > 0) return a
        return panes.firstOrNull { it.adapter.selectedCount > 0 }
    }

    // ================================================================ drag and drop

    private fun onItemLongClick(p: Pane, e: FileEntry) {
        if (e.isUp) return
        setActive(p.index)
        val items = if (p.adapter.isSelected(e)) p.adapter.selectedEntries() else listOf(e)
        if (items.isEmpty()) return
        val label = if (items.size == 1) items[0].name else getString(R.string.selected_count, items.size)
        val clip = ClipData.newPlainText("filezy", items.joinToString("\n") { it.path })
        val started = p.recycler.startDragAndDrop(clip, buildShadow(label), DragPayload(p.index, items), 0)
        if (started) p.recycler.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun buildShadow(label: String): View.DragShadowBuilder {
        val tv = TextView(this)
        tv.text = label
        tv.setTextColor(Color.WHITE)
        tv.textSize = 14f
        tv.maxLines = 1
        tv.maxWidth = dp(260)
        tv.ellipsize = TextUtils.TruncateAt.MIDDLE
        tv.setPadding(dp(14), dp(8), dp(14), dp(8))
        val bg = GradientDrawable()
        bg.setColor(0xE6263238.toInt())
        bg.cornerRadius = dp(18).toFloat()
        tv.background = bg
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        tv.measure(spec, spec)
        tv.layout(0, 0, tv.measuredWidth, tv.measuredHeight)
        return View.DragShadowBuilder(tv)
    }

    private fun onDragEvent(p: Pane, ev: DragEvent): Boolean {
        val payload = ev.localState as? DragPayload
        when (ev.action) {
            DragEvent.ACTION_DRAG_STARTED -> return payload != null
            DragEvent.ACTION_DRAG_ENTERED -> {
                p.root.setBackgroundColor(DROP_TINT)
                return true
            }
            DragEvent.ACTION_DRAG_LOCATION -> {
                if (payload != null) p.hover(ev.x, ev.y, payload)
                return true
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                p.endHover()
                return true
            }
            DragEvent.ACTION_DROP -> {
                val x = ev.x
                val y = ev.y
                val hovered = p.entryAt(x, y)
                p.endHover()
                if (payload == null) return false
                handleDrop(p, payload, hovered)
                return true
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                p.endHover()
                return true
            }
        }
        return true
    }

    private fun handleDrop(p: Pane, payload: DragPayload, hovered: FileEntry?) {
        setActive(p.index)
        val folder = if (hovered != null && hovered.isDir && hovered.path !in payload.paths) hovered else null
        val dest = folder?.file ?: p.dir
        if (FileTransfer.alreadyThere(payload.items, dest)) return
        if (FileTransfer.intoSelf(payload.items, dest)) {
            toast(R.string.dual_drop_self)
            return
        }
        val destName = folder?.takeIf { !it.isUp }?.name ?: dest.name.ifEmpty { "/" }
        when (prefs.dualDrop) {
            1 -> runTransfer(payload, dest, false)
            2 -> runTransfer(payload, dest, true)
            else -> {
                val labels = arrayOf(getString(R.string.copy), getString(R.string.cut))
                MaterialAlertDialogBuilder(this)
                    .setTitle(getString(R.string.dual_drop_title, payload.items.size, destName))
                    .setItems(labels) { _, i -> runTransfer(payload, dest, i == 1) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun runTransfer(payload: DragPayload, dest: File, cut: Boolean) {
        requestNotificationPermission()
        FileTransfer.transfer(this, prefs, payload.items, dest, cut) {
            val src = panes[payload.fromPane]
            src.adapter.clearSelection()
            src.updateSelection()
            updateActions()
        }
    }

    // ================================================================ bottom actions

    private fun copyMoveToOther(cut: Boolean) {
        val src = selectionPane()
        if (src == null) {
            toast(R.string.dual_select_first)
            return
        }
        val items = src.adapter.selectedEntries()
        val dest = panes[1 - src.index].dir
        if (FileTransfer.alreadyThere(items, dest)) {
            toast(R.string.dual_already_there)
            return
        }
        if (FileTransfer.intoSelf(items, dest)) {
            toast(R.string.dual_drop_self)
            return
        }
        requestNotificationPermission()
        FileTransfer.transfer(this, prefs, items, dest, cut) {
            src.adapter.clearSelection()
            src.updateSelection()
            updateActions()
        }
    }

    private fun confirmDelete() {
        val src = selectionPane()
        if (src == null) {
            toast(R.string.dual_select_first)
            return
        }
        val items = src.adapter.selectedEntries()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.delete_confirm, items.size))
            .setPositiveButton(R.string.delete) { _, _ ->
                requestNotificationPermission()
                FileTransfer.enqueueDelete(this, prefs, items)
                src.adapter.clearSelection()
                src.updateSelection()
                updateActions()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun renameSelected() {
        val src = selectionPane()
        val items = src?.adapter?.selectedEntries().orEmpty()
        if (src == null || items.isEmpty()) {
            toast(R.string.dual_select_first)
            return
        }
        if (items.size != 1) return
        val e = items[0]
        askText(R.string.rename, e.name) { name ->
            val parent = e.file.parentFile
            if (parent == null) {
                toast(R.string.failed)
            } else {
                val target = File(parent, name)
                val viaRoot = FileTransfer.rootAllowed(prefs, parent.path, true) && !parent.canWrite()
                thread {
                    val exists = if (viaRoot) RootShell.exists(target.path) else target.exists()
                    val ok = !exists && (if (viaRoot) RootShell.move(e.path, target.path) else e.file.renameTo(target))
                    runOnUiThread {
                        if (exists) toast(R.string.already_exists) else if (!ok) toast(R.string.failed)
                        src.adapter.clearSelection()
                        src.updateSelection()
                        updateActions()
                        panes.forEach { it.refresh() }
                    }
                }
            }
        }
    }

    private fun newFolder() {
        val p = panes[activeIndex]
        askText(R.string.new_folder, "") { name ->
            val parent = p.dir
            val target = File(parent, name)
            val viaRoot = FileTransfer.rootAllowed(prefs, parent.path, true) && !parent.canWrite()
            thread {
                val exists = if (viaRoot) RootShell.exists(target.path) else target.exists()
                val ok = !exists && (if (viaRoot) RootShell.mkdir(target.path) else target.mkdirs())
                runOnUiThread {
                    if (exists) toast(R.string.already_exists) else if (!ok) toast(R.string.failed)
                    panes.forEach { it.refresh() }
                }
            }
        }
    }

    private fun showMore() {
        val src = selectionPane()
        if (src == null) {
            toast(R.string.dual_select_first)
            return
        }
        val items = src.adapter.selectedEntries()
        if (items.isEmpty()) return
        val single = items.size == 1
        val first = items[0]
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        labels.add(getString(R.string.select_all))
        actions.add {
            src.adapter.selectAll()
            src.updateSelection()
            updateActions()
        }
        if (single && first.isDir) {
            labels.add(getString(R.string.dual_open_new_tab))
            actions.add {
                src.adapter.clearSelection()
                src.addTab(first.file)
            }
        }
        if (single && !first.isDir) {
            val type = Archives.detect(first)
            if (type != null && first.ext != "apk") {
                labels.add(getString(R.string.extract_here))
                actions.add { extract(first.file, type, first.file.parentFile ?: src.dir, null) }
                labels.add(getString(R.string.dual_extract_other))
                actions.add { extract(first.file, type, panes[1 - src.index].dir, null) }
            }
            labels.add(getString(R.string.open_with))
            actions.add { FileOpener.openWith(this, first.file, true) }
        }
        labels.add(getString(R.string.compress))
        actions.add { showCompressDialog(items, src.dir) }
        if (items.all { !it.isDir }) {
            labels.add(getString(R.string.share))
            actions.add { shareFiles(items) }
        }
        labels.add(getString(R.string.wd_send_via))
        actions.add {
            startActivity(
                Intent(this, WifiDirectActivity::class.java)
                    .putExtra(WifiDirectActivity.EXTRA_PATHS, items.map { it.file.absolutePath }.toTypedArray())
            )
        }
        labels.add(getString(R.string.properties))
        actions.add { if (single) PropertiesDialog.show(this, first) else PropertiesDialog.showMulti(this, items) }

        MaterialAlertDialogBuilder(this)
            .setItems(labels.toTypedArray()) { _, i -> actions[i]() }
            .show()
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

    // ================================================================ compress

    private fun showCompressDialog(items: List<FileEntry>, currentDir: File) {
        if (items.isEmpty()) return
        val v = layoutInflater.inflate(R.layout.dialog_compress, null)
        val nameEt = v.findViewById<EditText>(R.id.c_name)
        val formatSp = v.findViewById<Spinner>(R.id.c_format)
        val levelSp = v.findViewById<Spinner>(R.id.c_level)
        val passEt = v.findViewById<EditText>(R.id.c_pass)
        val encSp = v.findViewById<Spinner>(R.id.c_enc)
        val deleteCb = v.findViewById<CheckBox>(R.id.c_delete)
        encSp.setSelection(prefs.zipEncryption.coerceIn(0, 2)) // AES-192 removed, see Archives.compress()
        deleteCb.isChecked = prefs.deleteAfterCompress
        val splitSp = v.findViewById<Spinner>(R.id.c_split)
        val splitEt = v.findViewById<EditText>(R.id.c_split_custom)
        val mb = 1024L * 1024L
        val splitSizes = longArrayOf(0L, 100 * mb, 650 * mb, 1024 * mb, 2048 * mb, 4096 * mb - 1, -1L)
        splitSp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                splitEt.visibility = if (splitSizes[pos] < 0) View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        val types = listOf(
            ArchiveType.ZIP, ArchiveType.SEVENZ, ArchiveType.TAR,
            ArchiveType.TAR_GZ, ArchiveType.TAR_BZ2, ArchiveType.TAR_XZ
        )
        levelSp.setSelection(prefs.zipLevel.coerceIn(0, 5))

        val first = items[0]
        val base = if (items.size == 1) {
            if (first.isDir) first.name else first.name.substringBeforeLast('.', first.name)
        } else {
            currentDir.name.ifEmpty { "archive" }
        }
        nameEt.setText(base)

        formatSp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                passEt.isEnabled = types[pos] == ArchiveType.ZIP
                encSp.isEnabled = passEt.isEnabled
                if (!passEt.isEnabled) passEt.setText("")
                val lv = if (types[pos] == ArchiveType.SEVENZ) prefs.sevenZLevel else prefs.zipLevel
                levelSp.setSelection(lv.coerceIn(0, 5))
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.compress)
            .setView(v)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = nameEt.text.toString().trim()
                if (name.isEmpty() || name.contains('/')) return@setPositiveButton
                val type = types[formatSp.selectedItemPosition]
                val level = levelSp.selectedItemPosition
                val encryption = encSp.selectedItemPosition
                val deleteSources = deleteCb.isChecked
                prefs.deleteAfterCompress = deleteSources
                if (type == ArchiveType.ZIP) {
                    prefs.zipLevel = level
                    prefs.zipEncryption = encryption
                } else if (type == ArchiveType.SEVENZ) {
                    prefs.sevenZLevel = level
                }
                val pw = passEt.text.toString().ifEmpty { null }
                var volume = splitSizes[splitSp.selectedItemPosition]
                if (volume < 0) {
                    val customMb = splitEt.text.toString().toLongOrNull() ?: 0L
                    if (customMb <= 0L) {
                        toast(R.string.split_custom_invalid)
                        return@setPositiveButton
                    }
                    volume = customMb * mb
                }
                val volumeBytes = volume
                val sources = items.map { it.file }
                val dir = if (prefs.useArchiveFolder && prefs.archiveFolder.isNotEmpty()) {
                    File(prefs.archiveFolder).also { it.mkdirs() }
                } else {
                    currentDir
                }
                val out = FileOps.uniqueTarget(dir, name + type.ext) {
                    it.exists() || File(it.path + ".001").exists()
                }
                panes.forEach {
                    it.adapter.clearSelection()
                    it.updateSelection()
                }
                updateActions()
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
                            val viaRoot = FileTransfer.rootAllowed(prefs, f.path, true) && f.parentFile?.canWrite() != true
                            if (viaRoot) RootShell.delete(f.path) else FileOps.delete(f, job)
                        }
                    }
                    null
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ================================================================ extract

    private fun extract(arc: File, type: ArchiveType, dest: File, pw: String?) {
        val existed = dest.exists()
        requestNotificationPermission()
        JobQueue.enqueue(
            this,
            getString(R.string.extracting) + " " + arc.name,
            "extract",
            ExtractMeta(arc, type, dest, existed, false)
        ) { job ->
            Archives.extract(arc, type, pw, dest, job)
        }
    }

    // ================================================================ jobs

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
        if (t.percent >= 0) {
            taskProgress.isIndeterminate = false
            taskProgress.progress = t.percent
        } else {
            taskProgress.isIndeterminate = !t.job.paused
        }
        taskPause.text = getString(if (t.job.paused) R.string.resume else R.string.pause)
    }

    private fun handleFinished(task: JobQueue.Task) {
        val err = task.error
        val meta = task.meta
        if (err is CancelledException) {
            toast(R.string.cancelled)
            panes.forEach { it.refresh() }
            return
        }
        if (meta is ExtractMeta && (err is PasswordRequired || err is WrongPassword)) {
            if (!meta.existed) meta.dest.deleteRecursively()
            askPassword(err is WrongPassword) { extract(meta.arc, meta.type, meta.dest, it) }
            return
        }
        if (err != null) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.failed)
                .setMessage(err.message ?: err.javaClass.simpleName)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        } else {
            when (task.kind) {
                "paste", "delete" -> if (((task.result as? Int) ?: 0) > 0) toast(R.string.some_failed)
                "extract" -> toast(R.string.extracted)
            }
        }
        panes.forEach { it.refresh() }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    // ================================================================ dialogs

    private fun askText(titleRes: Int, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this)
        input.setText(initial)
        input.setSingleLine()
        input.setSelection(0, initial.substringBeforeLast('.', initial).length)
        val box = FrameLayout(this)
        box.setPadding(dp(20), dp(10), dp(20), 0)
        box.addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty() && !text.contains('/')) onOk(text)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askPassword(wrong: Boolean, onOk: (String) -> Unit) {
        val input = EditText(this)
        input.hint = getString(R.string.password_hint)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        input.setSingleLine()
        val box = FrameLayout(this)
        box.setPadding(dp(20), dp(10), dp(20), 0)
        box.addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val b = MaterialAlertDialogBuilder(this).setTitle(R.string.enter_password).setView(box)
        if (wrong) b.setMessage(R.string.wrong_password)
        b.setPositiveButton(android.R.string.ok) { _, _ ->
            val t = input.text.toString()
            if (t.isNotEmpty()) onOk(t)
        }
        b.setNegativeButton(R.string.cancel, null)
        b.show()
    }
}
