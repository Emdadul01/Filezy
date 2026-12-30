package com.filezy.app

import android.content.Intent
import android.media.MediaScannerConnection
import android.os.Bundle
import android.os.Environment
import android.text.format.Formatter
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread

/**
 * Finds identical photos / text files / PDFs / APKs (same size, then same hash) and photos that only look alike
 * (perceptual hash), and lets the user delete the extra copies.
 */
class DuplicateFinderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROOT = "root"
        private val DISTANCES = intArrayOf(3, 6, 10)
    }

    private lateinit var prefs: Prefs
    private lateinit var optionsScroll: View
    private lateinit var folderText: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var list: RecyclerView
    private lateinit var listBox: androidx.swiperefreshlayout.widget.SwipeRefreshLayout
    private lateinit var deleteBtn: Button
    private lateinit var chipPhotos: Chip
    private lateinit var chipText: Chip
    private lateinit var chipPdf: Chip
    private lateinit var chipApk: Chip
    private lateinit var similarCb: CheckBox
    private lateinit var similarHint: View
    private lateinit var sensRow: View
    private lateinit var sensSpinner: Spinner
    private lateinit var adapter: DupAdapter

    private var root: File = Environment.getExternalStorageDirectory()
    private var job: Job? = null
    private var scanning = false
    private var deleting = false
    private var states: List<DupGroupState> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_dup)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.tool_dup)

        val given = intent.getStringExtra(EXTRA_ROOT)
        if (given != null && File(given).isDirectory) root = File(given)

        optionsScroll = findViewById(R.id.dupOptionsScroll)
        folderText = findViewById(R.id.dupFolder)
        status = findViewById(R.id.dupStatus)
        progress = findViewById(R.id.dupProgress)
        list = findViewById(R.id.dupList)
        listBox = findViewById(R.id.dupSwipe)
        listBox.setOnRefreshListener {
            listBox.isRefreshing = false
            if (!scanning) startScan()
        }
        deleteBtn = findViewById(R.id.dupDelete)
        chipPhotos = findViewById(R.id.chipPhotos)
        chipText = findViewById(R.id.chipText)
        chipPdf = findViewById(R.id.chipPdf)
        chipApk = findViewById(R.id.chipApk)
        similarCb = findViewById(R.id.dupSimilar)
        similarHint = findViewById(R.id.dupSimilarHint)
        sensRow = findViewById(R.id.dupSensRow)
        sensSpinner = findViewById(R.id.dupSens)

        chipPhotos.isChecked = prefs.dupPhotos
        chipText.isChecked = prefs.dupText
        chipPdf.isChecked = prefs.dupPdf
        chipApk.isChecked = prefs.dupApk
        similarCb.isChecked = prefs.dupSimilar
        sensSpinner.setSelection(prefs.dupSensitivity.coerceIn(0, DISTANCES.size - 1))
        folderText.text = root.absolutePath
        updateSimilarVisibility()
        chipPhotos.setOnCheckedChangeListener { _, _ -> updateSimilarVisibility() }
        similarCb.setOnCheckedChangeListener { _, _ -> updateSimilarVisibility() }

        findViewById<View>(R.id.dupChange).setOnClickListener {
            FolderPicker.show(this, root, prefs.showHidden) { dir ->
                root = dir
                folderText.text = dir.absolutePath
            }
        }
        findViewById<View>(R.id.dupScan).setOnClickListener { startScan() }

        adapter = DupAdapter(
            prefs,
            onChanged = { updateSummary() },
            onOpen = { s, i -> openFile(s, i) },
            onBlocked = { Toast.makeText(this, R.string.dup_keep_one, Toast.LENGTH_SHORT).show() }
        )
        list.adapter = adapter
        deleteBtn.setOnClickListener { confirmDelete() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (scanning) {
                    job?.cancelled = true
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onDestroy() {
        job?.cancelled = true
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ---------------------------------------------------------------- menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_dup, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val hasResults = !scanning && states.isNotEmpty()
        menu.findItem(R.id.action_dup_options)?.isVisible = !scanning && optionsScroll.visibility != View.VISIBLE
        menu.findItem(R.id.action_keep_oldest)?.isVisible = hasResults
        menu.findItem(R.id.action_keep_newest)?.isVisible = hasResults
        menu.findItem(R.id.action_keep_largest)?.isVisible = hasResults
        menu.findItem(R.id.action_clear_sel)?.isVisible = hasResults
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_dup_options -> showOptions()
            R.id.action_keep_oldest -> autoSelect { it.indexOfOldest() }
            R.id.action_keep_newest -> autoSelect { it.indexOfNewest() }
            R.id.action_keep_largest -> autoSelect { it.indexOfLargest() }
            R.id.action_clear_sel -> {
                states.forEach { it.clear() }
                adapter.rebuild()
                updateSummary()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun autoSelect(keep: (DupGroupState) -> Int) {
        for (s in states) s.selectAllExcept(keep(s))
        adapter.rebuild()
        updateSummary()
    }

    // ---------------------------------------------------------------- scanning

    private fun updateSimilarVisibility() {
        val photos = chipPhotos.isChecked
        similarCb.visibility = if (photos) View.VISIBLE else View.GONE
        val on = photos && similarCb.isChecked
        similarHint.visibility = if (photos) View.VISIBLE else View.GONE
        sensRow.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun showOptions() {
        optionsScroll.visibility = View.VISIBLE
        listBox.visibility = View.GONE
        deleteBtn.visibility = View.GONE
        invalidateOptionsMenu()
    }

    private fun startScan() {
        val photos = chipPhotos.isChecked
        val text = chipText.isChecked
        val pdf = chipPdf.isChecked
        val apk = chipApk.isChecked
        if (!photos && !text && !pdf && !apk) {
            Toast.makeText(this, R.string.dup_pick_type, Toast.LENGTH_SHORT).show()
            return
        }
        val similar = photos && similarCb.isChecked
        val level = sensSpinner.selectedItemPosition.coerceIn(0, DISTANCES.size - 1)
        prefs.dupPhotos = photos
        prefs.dupText = text
        prefs.dupPdf = pdf
        prefs.dupApk = apk
        prefs.dupSimilar = similarCb.isChecked
        prefs.dupSensitivity = level

        scanning = true
        states = emptyList()
        adapter.submit(states)
        optionsScroll.visibility = View.GONE
        listBox.visibility = View.GONE
        deleteBtn.visibility = View.GONE
        status.visibility = View.VISIBLE
        status.text = getString(R.string.dup_scanning, "")
        progress.visibility = View.VISIBLE
        progress.isIndeterminate = true
        invalidateOptionsMenu()

        val j = Job()
        job = j
        j.listener = { label, pct ->
            runOnUiThread {
                if (!j.cancelled && !isDestroyed) {
                    if (pct < 0) {
                        status.text = getString(R.string.dup_scanning, label)
                        progress.isIndeterminate = true
                    } else {
                        status.text = getString(R.string.dup_checking, label, pct)
                        progress.isIndeterminate = false
                        progress.progress = pct
                    }
                }
            }
        }
        val options = DupOptions(photos, text, pdf, apk, similar, DISTANCES[level])
        val scanRoot = root
        val cache = HashCache(File(cacheDir, "dupcache.tsv"))
        val luma: ((File) -> Luma?)? = if (similar) DupLuma::load else null
        thread {
            var result: DupResult? = null
            var error: Throwable? = null
            try {
                cache.load()
                result = DupScanner.scan(scanRoot, options, j, cache, luma)
            } catch (e: CancelledException) {
                // stopped by the user
            } catch (e: Throwable) {
                error = e
            }
            cache.save()
            val finalResult = result
            val finalError = error
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                scanning = false
                progress.visibility = View.GONE
                when {
                    j.cancelled -> {
                        status.text = getString(R.string.dup_cancelled)
                        showOptions()
                    }
                    finalResult != null && finalError == null -> showResults(finalResult)
                    else -> {
                        status.text = finalError?.message ?: getString(R.string.failed)
                        showOptions()
                    }
                }
                invalidateOptionsMenu()
            }
        }
    }

    private fun showResults(result: DupResult) {
        val built = result.groups.map { g ->
            val s = DupGroupState(g.similar, g.files)
            // identical files: suggest deleting everything except the first (oldest) copy; similar photos are left to the user
            if (!g.similar) s.selectAllExcept(0)
            s
        }
        val manyFiles = built.sumOf { it.files.size } > 300
        built.forEach { it.expanded = !manyFiles }
        states = built
        adapter.submit(built)
        if (built.isEmpty()) {
            status.text = getString(R.string.dup_none)
            showOptions()
        } else {
            optionsScroll.visibility = View.GONE
            listBox.visibility = View.VISIBLE
            deleteBtn.visibility = View.VISIBLE
            updateSummary()
        }
    }

    private fun updateSummary() {
        var count = 0
        var bytes = 0L
        for (s in states) {
            for (i in s.files.indices) {
                if (s.checked[i]) {
                    count++
                    bytes += s.files[i].size
                }
            }
        }
        val total = states.sumOf { it.reclaimable() }
        status.visibility = View.VISIBLE
        status.text = getString(R.string.dup_found, states.size, Formatter.formatShortFileSize(this, total))
        deleteBtn.text = getString(R.string.dup_delete, Formatter.formatShortFileSize(this, bytes))
        deleteBtn.isEnabled = count > 0 && !deleting
    }

    // ---------------------------------------------------------------- opening

    private fun openFile(s: DupGroupState, index: Int) {
        val f = s.files[index]
        val entry = FileEntry(f.file.path, f.file.name, false, f.size, f.modified)
        if (f.category == DupScanner.PHOTO && prefs.builtInViewers && f.file.canRead()) {
            val paths = s.files.filter { it.category == DupScanner.PHOTO && it.file.exists() }.map { it.file.path }
            startActivity(
                Intent(this, GalleryActivity::class.java)
                    .putExtra(GalleryActivity.EXTRA_PATHS, paths.toTypedArray())
                    .putExtra(GalleryActivity.EXTRA_INDEX, paths.indexOf(f.file.path).coerceAtLeast(0))
            )
        } else {
            FileOpener.open(this, prefs, entry, listOf(entry))
        }
    }

    // ---------------------------------------------------------------- deleting

    private fun confirmDelete() {
        val doomed = ArrayList<DupFile>()
        for (s in states) {
            for (i in s.files.indices) if (s.checked[i]) doomed.add(s.files[i])
        }
        if (doomed.isEmpty()) return
        // per group: what to delete, and the copies that are meant to stay
        val plan = states.map { s ->
            s.files.filterIndexed { i, _ -> s.checked[i] } to s.files.filterIndexed { i, _ -> !s.checked[i] }
        }.filter { it.first.isNotEmpty() }
        val size = Formatter.formatShortFileSize(this, doomed.sumOf { it.size })
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.dup_confirm_delete, doomed.size, size))
            .setPositiveButton(R.string.delete) { _, _ -> delete(plan) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Still the same file the scan saw. */
    private fun unchanged(f: DupFile) = f.file.isFile && f.file.length() == f.size && f.file.lastModified() == f.modified

    private fun delete(plan: List<Pair<List<DupFile>, List<DupFile>>>) {
        deleting = true
        val bar = ProgressBar(this).apply { isIndeterminate = true }
        val box = LinearLayout(this).apply {
            setPadding(48, 32, 48, 16)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dup_deleting)
            .setView(box)
            .setCancelable(false)
            .create()
        dialog.show()
        thread {
            val gone = HashSet<String>()
            var freed = 0L
            val j = Job()
            var skipped = 0
            for ((doomed, keepers) in plan) {
                for (f in doomed) {
                    // checked right before each delete: never remove the last copy or a file edited since the scan
                    if (keepers.none { unchanged(it) } || !unchanged(f)) {
                        skipped++
                    } else if (FileOps.delete(f.file, j)) {
                        gone.add(f.file.path)
                        freed += f.size
                    }
                }
            }
            val freedNow = freed
            runOnUiThread {
                deleting = false
                dialog.dismiss()
                if (isDestroyed) return@runOnUiThread
                try {
                    MediaScannerConnection.scanFile(applicationContext, gone.toTypedArray(), null, null)
                } catch (e: Exception) {
                    // the gallery will catch up later
                }
                for (s in states) s.removeDeleted(gone)
                states = states.filter { it.files.size >= 2 }
                adapter.submit(states)
                Toast.makeText(
                    this,
                    getString(R.string.dup_deleted, gone.size, Formatter.formatShortFileSize(this, freedNow)),
                    Toast.LENGTH_LONG
                ).show()
                if (skipped > 0) Toast.makeText(this, getString(R.string.dup_skipped_changed, skipped), Toast.LENGTH_LONG).show()
                if (states.isEmpty()) {
                    status.text = getString(R.string.dup_none)
                    showOptions()
                } else {
                    updateSummary()
                }
                invalidateOptionsMenu()
            }
        }
    }
}
