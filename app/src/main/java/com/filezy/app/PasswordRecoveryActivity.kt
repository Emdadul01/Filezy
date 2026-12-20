package com.filezy.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * ZIP password recovery: tries passwords against a password-protected archive and reports, live, how many it has
 * tried, how fast and what it is trying right now. Two ways to generate candidates:
 *  - brute-force over a chosen character set (numbers / lowercase / uppercase / symbols, any combination) and
 *    length range
 *  - a wordlist file, one password per line (picked with Filezy's own file picker)
 *
 * The heavy lifting is [PasswordRecovery.Runner]; this activity is just the options form, the live counters, and
 * the found/not-found dialogs.
 */
class PasswordRecoveryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ARCHIVE_PATH = "archive_path"
        private const val WORDLIST_CACHE_NAME = "pwd_wordlist_cache.tmp"
    }

    private lateinit var prefs: Prefs
    private lateinit var archive: File

    private lateinit var archiveName: TextView

    private lateinit var optionsScroll: View
    private lateinit var modeGroup: ChipGroup
    private lateinit var modeBrute: Chip
    private lateinit var modeDict: Chip
    private lateinit var brutePanel: View
    private lateinit var dictPanel: View
    private lateinit var chkNumbers: CheckBox
    private lateinit var chkLower: CheckBox
    private lateinit var chkUpper: CheckBox
    private lateinit var chkSymbols: CheckBox
    private lateinit var minLenEt: TextInputEditText
    private lateinit var maxLenEt: TextInputEditText
    private lateinit var hintGrid: GridLayout
    private lateinit var combinations: TextView
    private lateinit var pickWordlist: Button
    private lateinit var wordlistInfo: TextView
    private lateinit var startBtn: Button

    private lateinit var runPanel: View
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var percentText: TextView
    private lateinit var statsText: TextView
    private lateinit var lastTriedText: TextView
    private lateinit var pauseBtn: Button
    private lateinit var stopBtn: Button

    private var dictionarySource: PasswordRecovery.Source.Dictionary? = null
    private var dictionaryLabel: String = ""
    private var runner: PasswordRecovery.Runner? = null
    private var running = false
    private val main = Handler(Looper.getMainLooper())

    // one single-character box per password position (1st, 2nd, 3rd...), rebuilt whenever max length changes
    private val hintEdits = LinkedHashMap<Int, EditText>()
    private var syncingLength = false

    private val pickWordlistLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data ?: return@registerForActivityResult
        loadDictionary(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Appearance.apply(this, prefs)

        val path = intent.getStringExtra(EXTRA_ARCHIVE_PATH)
        if (path.isNullOrEmpty() || !File(path).isFile) {
            finish()
            return
        }
        archive = File(path)

        setContentView(R.layout.activity_pwd_recovery)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.pwd_recovery_title)

        bindViews()
        wire()
        updateCombinations()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (running) confirmStop { finish() } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    // The toolbar's "up" arrow (setDisplayHomeAsUpEnabled) has no parent activity declared for this screen, so
    // without this AppCompat has nothing to do when it's tapped. Routing it through the same back-press
    // dispatcher as the system back button keeps both buttons behaving identically, confirm-stop included.
    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun bindViews() {
        archiveName = findViewById(R.id.pwdArchiveName)
        archiveName.text = archive.name
        optionsScroll = findViewById(R.id.pwdOptionsScroll)
        modeGroup = findViewById(R.id.pwdModeGroup)
        modeBrute = findViewById(R.id.pwdModeBrute)
        modeDict = findViewById(R.id.pwdModeDict)
        brutePanel = findViewById(R.id.pwdBrutePanel)
        dictPanel = findViewById(R.id.pwdDictPanel)
        chkNumbers = findViewById(R.id.pwdChkNumbers)
        chkLower = findViewById(R.id.pwdChkLower)
        chkUpper = findViewById(R.id.pwdChkUpper)
        chkSymbols = findViewById(R.id.pwdChkSymbols)
        minLenEt = findViewById(R.id.pwdMinLen)
        maxLenEt = findViewById(R.id.pwdMaxLen)
        hintGrid = findViewById(R.id.pwdHintGrid)
        combinations = findViewById(R.id.pwdCombinations)
        pickWordlist = findViewById(R.id.pwdPickWordlist)
        wordlistInfo = findViewById(R.id.pwdWordlistInfo)
        startBtn = findViewById(R.id.pwdStart)

        runPanel = findViewById(R.id.pwdRunPanel)
        statusText = findViewById(R.id.pwdStatus)
        progressBar = findViewById(R.id.pwdProgress)
        percentText = findViewById(R.id.pwdPercent)
        statsText = findViewById(R.id.pwdStats)
        lastTriedText = findViewById(R.id.pwdLastTried)
        pauseBtn = findViewById(R.id.pwdPause)
        stopBtn = findViewById(R.id.pwdStop)
    }

    private fun wire() {
        modeGroup.setOnCheckedStateChangeListener { _, _ ->
            val dict = modeDict.isChecked
            brutePanel.visibility = if (dict) View.GONE else View.VISIBLE
            dictPanel.visibility = if (dict) View.VISIBLE else View.GONE
        }
        chkNumbers.setOnCheckedChangeListener { _, _ -> updateCombinations() }
        chkLower.setOnCheckedChangeListener { _, _ -> updateCombinations() }
        chkUpper.setOnCheckedChangeListener { _, _ -> updateCombinations() }
        chkSymbols.setOnCheckedChangeListener { _, _ -> updateCombinations() }
        minLenEt.doAfterText { _, _, _, _ -> onMinLenEdited() }
        maxLenEt.doAfterText { _, _, _, _ -> onMaxLenEdited() }
        rebuildHintBoxes(effectiveMaxLen())

        pickWordlist.setOnClickListener {
            // no mime filter: real-world wordlists show up as .txt, .lst, .dic or nothing at all
            pickWordlistLauncher.launch(Intent(this, PickerActivity::class.java))
        }

        startBtn.setOnClickListener { onStartClicked() }
        pauseBtn.setOnClickListener { onPauseResume() }
        stopBtn.setOnClickListener { confirmStop { } }
    }

    private fun EditText.doAfterText(cb: (CharSequence?, Int, Int, Int) -> Unit) {
        addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {}
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = cb(s, start, before, count)
        })
    }

    // ------------------------------------------------------------------ brute-force options

    private fun selectedCharset(): String {
        val sb = StringBuilder()
        if (chkNumbers.isChecked) sb.append(PasswordRecovery.CH_DIGITS)
        if (chkLower.isChecked) sb.append(PasswordRecovery.CH_LOWER)
        if (chkUpper.isChecked) sb.append(PasswordRecovery.CH_UPPER)
        if (chkSymbols.isChecked) sb.append(PasswordRecovery.CH_SYMBOLS)
        return sb.toString()
    }

    private fun lenOf(et: TextInputEditText, fallback: Int): Int =
        et.text?.toString()?.trim()?.toIntOrNull()?.takeIf { it in 1..32 } ?: fallback

    /** Same as [lenOf] but with no fallback — null means "not a valid length right now" (e.g. mid-edit). */
    private fun rawLen(et: TextInputEditText): Int? =
        et.text?.toString()?.trim()?.toIntOrNull()?.takeIf { it in 1..32 }

    private fun effectiveMaxLen(): Int = rawLen(maxLenEt) ?: lenOf(maxLenEt, 6)

    /**
     * Keeps min length <= max length at all times, without fighting the field the person is actually typing in:
     * raising min past the current max drags max up to match, and lowering max below the current min drags min
     * down to match. [syncingLength] stops the setText() call this does on the *other* field from re-entering
     * this same logic (its own watcher sees the flag and bails out immediately).
     */
    private fun onMinLenEdited() {
        if (syncingLength) return
        val min = rawLen(minLenEt)
        val max = rawLen(maxLenEt)
        if (min != null && max != null && min > max) {
            syncingLength = true
            maxLenEt.setText(min.toString())
            syncingLength = false
        }
        rebuildHintBoxesIfNeeded(effectiveMaxLen())
        updateCombinations()
    }

    private fun onMaxLenEdited() {
        if (syncingLength) return
        val min = rawLen(minLenEt)
        val max = rawLen(maxLenEt)
        if (min != null && max != null && max < min) {
            syncingLength = true
            minLenEt.setText(max.toString())
            syncingLength = false
        }
        rebuildHintBoxesIfNeeded(effectiveMaxLen())
        updateCombinations()
    }

    private fun updateCombinations() {
        if (!::combinations.isInitialized) return
        val minLen = lenOf(minLenEt, 4)
        val maxLen = lenOf(maxLenEt, 6)
        if (minLen > maxLen) {
            combinations.text = getString(R.string.pwd_bad_length)
            return
        }
        val spec = PasswordRecovery.Source.Brute(selectedCharset(), minLen, maxLen, collectHints())
        if (spec.total <= 0L) {
            combinations.text = getString(R.string.pwd_select_charset)
            return
        }
        val warn = if (spec.total == Long.MAX_VALUE || spec.total > 2_000_000_000L) "\n" + getString(R.string.pwd_combinations_warning) else ""
        combinations.text = getString(R.string.pwd_combinations, spec.displayTotal()) + warn
    }

    // ------------------------------------------------------------------ per-position hints

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** "1st", "2nd", "3rd", "4th", ... "11th", "12th", "13th", "21st", ... */
    private fun ordinal(n: Int): String {
        if (n % 100 in 11..13) return "${n}th"
        return when (n % 10) {
            1 -> "${n}st"
            2 -> "${n}nd"
            3 -> "${n}rd"
            else -> "${n}th"
        }
    }

    /** Only rebuilds (which would drop any text mid-edit) when the number of boxes actually needs to change. */
    private fun rebuildHintBoxesIfNeeded(maxLen: Int) {
        if (maxLen == hintEdits.size && maxLen > 0) return
        rebuildHintBoxes(maxLen)
    }

    /**
     * One box per position 1..maxLen, each a single-character field labelled with its ordinal. Any character
     * already typed for a position that still exists is kept; boxes for positions beyond the new max are dropped.
     *
     * Each box is inflated from [R.layout.item_pwd_hint_box] — a plain TextView + EditText, no Material
     * TextInputLayout — because that layout is reused as-is rather than assembled from scratch in code: a
     * hand-built view tree is easy to get subtly wrong in ways that only show up on some themes/devices, while
     * an inflated layout is exercised by the normal inflater path and fails loudly at build time (missing
     * resource) instead of at runtime.
     */
    private fun rebuildHintBoxes(maxLen: Int) {
        val kept = hintEdits.mapNotNull { (pos, et) -> et.text?.toString()?.firstOrNull()?.let { pos to it } }.toMap()
        hintGrid.removeAllViews()
        hintEdits.clear()
        hintGrid.columnCount = maxLen.coerceAtLeast(1).coerceAtMost(8)
        val margin = dp(4)
        for (pos in 1..maxLen) {
            val cellView = layoutInflater.inflate(R.layout.item_pwd_hint_box, hintGrid, false)
            val edit = cellView.findViewById<EditText>(R.id.pwdHintBoxEdit)
            cellView.findViewById<TextView>(R.id.pwdHintBoxLabel).text = ordinal(pos)
            kept[pos]?.let { edit.setText(it.toString()) }
            edit.doAfterText { _, _, _, _ -> updateCombinations() }
            hintGrid.addView(cellView, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED)).apply {
                setMargins(margin, margin, margin, margin)
            })
            hintEdits[pos] = edit
        }
    }

    /** Position (1-based, "1st" = 1) -> the one character the person said belongs there. Empty boxes are skipped. */
    private fun collectHints(): Map<Int, Char> {
        val map = LinkedHashMap<Int, Char>()
        for ((pos, et) in hintEdits) {
            val c = et.text?.toString()?.firstOrNull()
            if (c != null) map[pos] = c
        }
        return map
    }

    // ------------------------------------------------------------------ wordlist

    /**
     * Copies the picked wordlist into the app's cache dir (a `content://` stream can't be memory-mapped or
     * random-accessed directly, and a real local file can), then hands it to [PasswordRecovery.Source.Dictionary],
     * which maps it and indexes line offsets instead of loading every line as its own `String` — so the whole
     * file is used, not just a capped prefix (a list the size of rockyou.txt, ~14.3M lines, would otherwise cost
     * several hundred MB as individual Java strings).
     */
    private fun loadDictionary(uri: Uri) {
        wordlistInfo.text = getString(R.string.pwd_loading_wordlist)
        thread {
            val cacheFile = File(cacheDir, WORDLIST_CACHE_NAME)
            try {
                val copied = contentResolver.openInputStream(uri)?.use { ins ->
                    cacheFile.outputStream().use { out -> ins.copyTo(out) }
                    true
                } ?: false
                if (!copied) throw java.io.IOException("could not open wordlist")
            } catch (e: Exception) {
                main.post { wordlistInfo.text = getString(R.string.pwd_wordlist_error) }
                return@thread
            }
            val loaded = try {
                PasswordRecovery.Source.Dictionary.load(cacheFile)
            } catch (e: Exception) {
                main.post { wordlistInfo.text = getString(R.string.pwd_wordlist_error) }
                return@thread
            }
            val name = displayNameOf(uri)
            main.post {
                dictionarySource = loaded
                dictionaryLabel = name
                wordlistInfo.text = getString(R.string.pwd_wordlist_chosen, name, loaded.total)
            }
        }
    }

    private fun displayNameOf(uri: Uri): String {
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) return c.getString(i)
            }
        } catch (e: Exception) {
        }
        return uri.lastPathSegment ?: "wordlist"
    }

    // ------------------------------------------------------------------ run

    private fun onStartClicked() {
        val source: PasswordRecovery.Source
        if (modeDict.isChecked) {
            val d = dictionarySource
            if (d == null || d.total <= 0L) {
                Toast.makeText(this, R.string.pwd_no_wordlist, Toast.LENGTH_SHORT).show()
                return
            }
            source = d
        } else {
            val minLen = lenOf(minLenEt, 4)
            val maxLen = lenOf(maxLenEt, 6)
            if (minLen > maxLen) {
                Toast.makeText(this, R.string.pwd_bad_length, Toast.LENGTH_SHORT).show()
                return
            }
            val brute = PasswordRecovery.Source.Brute(selectedCharset(), minLen, maxLen, collectHints())
            if (brute.total <= 0L) {
                Toast.makeText(this, R.string.pwd_select_charset, Toast.LENGTH_SHORT).show()
                return
            }
            source = brute
        }

        running = true
        optionsScroll.visibility = View.GONE
        runPanel.visibility = View.VISIBLE
        statusText.text = getString(R.string.pwd_status_running)
        pauseBtn.text = getString(R.string.pwd_pause)
        pauseBtn.isEnabled = true
        statsText.text = ""
        lastTriedText.text = ""
        progressBar.isIndeterminate = false
        progressBar.progress = 0

        val r = PasswordRecovery.Runner(archive, applicationContext)
        runner = r

        thread {
            val result = r.run(source, { p -> main.post { renderProgress(p) } })
            main.post { onResult(result) }
        }
    }

    private fun renderProgress(p: PasswordRecovery.Progress) {
        if (!running) return
        val pct = if (p.total in 1..1_000_000_000L) (p.tried * 10000L / p.total).toInt().coerceIn(0, 10000) else 0
        progressBar.progress = pct
        percentText.text = if (p.total > 1_000_000_000L) "" else String.format("%.2f%%", pct / 100.0)
        val etaMs = if (p.perSecond > 0.5 && p.total < Long.MAX_VALUE) {
            ((p.total - p.tried) / p.perSecond * 1000).toLong().coerceAtLeast(0)
        } else -1L
        statsText.text = getString(
            R.string.pwd_stats,
            PasswordRecovery.readable(p.tried),
            PasswordRecovery.readable(p.total),
            String.format("%.0f", p.perSecond),
            formatDuration(p.elapsedMs),
            if (etaMs >= 0) formatDuration(etaMs) else getString(R.string.pwd_eta_unknown)
        )
        if (p.lastTried.isNotEmpty()) lastTriedText.text = getString(R.string.pwd_last_tried, p.lastTried)
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = ms / 1000
        val h = TimeUnit.SECONDS.toHours(totalSec)
        val m = TimeUnit.SECONDS.toMinutes(totalSec) % 60
        val s = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }

    private fun onPauseResume() {
        val r = runner ?: return
        r.paused = !r.paused
        pauseBtn.text = getString(if (r.paused) R.string.pwd_resume else R.string.pwd_pause)
        statusText.text = getString(if (r.paused) R.string.pwd_status_paused else R.string.pwd_status_running)
    }

    private fun confirmStop(afterStopped: () -> Unit) {
        if (!running) {
            afterStopped()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.pwd_confirm_stop)
            .setPositiveButton(R.string.pwd_stop) { _, _ ->
                runner?.cancelled = true
                afterStopped()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun onResult(result: PasswordRecovery.Result) {
        running = false
        when {
            result.password != null -> showFound(result.password, result.tried, result.elapsedMs)
            result.error == "cancelled" -> backToOptions()
            result.error == "no_entries" -> {
                showError(getString(R.string.pwd_no_entries))
            }
            result.error == "empty_source" -> {
                showError(getString(R.string.pwd_select_charset))
            }
            result.error == "low_memory" -> {
                backToOptions()
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.pwd_not_found_title)
                    .setMessage(
                        getString(R.string.pwd_low_memory_message, PasswordRecovery.readable(result.tried), formatDuration(result.elapsedMs))
                    )
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            else -> showNotFound(result.tried, result.elapsedMs, result.error, result.diagnostic)
        }
    }

    private fun backToOptions() {
        runPanel.visibility = View.GONE
        optionsScroll.visibility = View.VISIBLE
    }

    private fun showError(message: String) {
        backToOptions()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pwd_bad_archive)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showNotFound(tried: Long, elapsedMs: Long, error: String?, diagnostic: String? = null) {
        backToOptions()
        val base = getString(R.string.pwd_not_found_message, PasswordRecovery.readable(tried), formatDuration(elapsedMs))
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pwd_not_found_title)
            .setPositiveButton(android.R.string.ok, null)
        if (diagnostic != null) {
            // Only ever present for a handful of candidates (see DIAGNOSE_MAX in PasswordRecoveryEngine.kt) — almost
            // always someone testing one password they are sure is right. Showing "not found" alone here, with no
            // way to see what the app actually did with that exact password against the real archive, is the
            // complaint that keeps coming back; this gives something concrete to check, or to send along.
            builder.setMessage(base + "\n\n" + getString(R.string.pwd_diagnostic_hint))
            builder.setNeutralButton(R.string.pwd_copy_diagnostic) { _, _ -> copyDiagnostic(diagnostic) }
        } else {
            builder.setMessage(base)
        }
        builder.show()
    }

    private fun copyDiagnostic(diagnostic: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("diagnostic", diagnostic))
        Toast.makeText(this, R.string.pwd_diagnostic_copied, Toast.LENGTH_SHORT).show()
    }

    private fun showFound(password: String, tried: Long, elapsedMs: Long) {
        backToOptions()
        val message = getString(R.string.pwd_found_message, password) + "\n\n" +
            getString(R.string.pwd_tried_summary, PasswordRecovery.readable(tried), formatDuration(elapsedMs))
        val d = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pwd_found_title)
            .setMessage(message)
            .setCancelable(false)
            .setNegativeButton(R.string.close, null)
            .setNeutralButton(R.string.pwd_copy) { _, _ -> copyPassword(password) }
            .setPositiveButton(R.string.pwd_extract_now) { _, _ -> extractWith(password) }
            .create()
        d.show()
    }

    private fun copyPassword(password: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("password", password))
        Toast.makeText(this, R.string.pwd_copied, Toast.LENGTH_SHORT).show()
    }

    private fun extractWith(password: String) {
        val dest = FileOps.uniqueTarget(archive.parentFile ?: archive, Archives.folderNameFor(archive.name)) { it.exists() }
        val job = Job()
        var error: Throwable? = null
        val progress = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.extract_here)
            .setView(ProgressBar(this).apply { isIndeterminate = true; setPadding(48, 48, 48, 48) })
            .setCancelable(false)
            .create()
        progress.show()
        thread {
            try {
                Archives.extract(archive, ArchiveType.ZIP, password, dest, job)
            } catch (e: Exception) {
                error = e
            }
            main.post {
                progress.dismiss()
                if (error == null) {
                    Toast.makeText(this, getString(R.string.extract_to_folder, dest.name), Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    Toast.makeText(this, error?.message ?: getString(R.string.pwd_extract_failed), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
