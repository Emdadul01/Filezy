package com.filezy.app.convert

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.filezy.app.CancelledException
import com.filezy.app.FolderPicker
import com.filezy.app.JobQueue
import com.filezy.app.PickerActivity
import com.filezy.app.Prefs
import com.filezy.app.R
import com.google.android.material.appbar.MaterialToolbar
import java.io.File

/** Tools > Convert: choose video or audio files, a format and a quality. The work runs in the background. */
class ConvertActivity : AppCompatActivity() {

    private var files: List<File> = emptyList()
    private var format: OutFormat = ConvertFormats.VIDEO.first()
    private var quality = Quality.ORIGINAL
    private var folder: File? = null // null = next to the source file

    private val handler = Handler(Looper.getMainLooper())
    private val formatChips = LinkedHashMap<OutFormat, TextView>()
    private val qualityChips = LinkedHashMap<Quality, TextView>()

    private val pick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val paths = result.data?.getStringArrayListExtra(PickerActivity.EXTRA_PATHS) ?: return@registerForActivityResult
        files = paths.map { File(it) }
        showFiles()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_convert)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setTitle(R.string.tool_convert)
        toolbar.setNavigationIcon(R.drawable.ic_nav_back)
        toolbar.setNavigationOnClickListener { finish() }

        savedInstanceState?.let { state ->
            files = state.getStringArray("files").orEmpty().map { File(it) }
            folder = state.getString("folder")?.let { File(it) }
            quality = Quality.values()[state.getInt("quality")]
            val ext = state.getString("format")
            format = (ConvertFormats.VIDEO + ConvertFormats.AUDIO).firstOrNull { it.ext == ext } ?: format
        }

        buildGrid(findViewById(R.id.convVideo), ConvertFormats.VIDEO)
        buildGrid(findViewById(R.id.convAudio), ConvertFormats.AUDIO)
        buildQuality(findViewById(R.id.convQuality))

        findViewById<View>(R.id.convPick).setOnClickListener {
            pick.launch(
                Intent(this, PickerActivity::class.java)
                    .setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            )
        }
        findViewById<View>(R.id.convFolder).setOnClickListener {
            val start = folder ?: files.firstOrNull()?.parentFile ?: Environment.getExternalStorageDirectory()
            FolderPicker.show(this, start, Prefs(this).showHidden, onReset = { folder = null; showFolder() }) {
                folder = it
                showFolder()
            }
        }
        findViewById<View>(R.id.convStart).setOnClickListener { start() }
        findViewById<View>(R.id.convCancel).setOnClickListener { task?.job?.cancelled = true }

        showFiles()
        showFolder()

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArray("files", files.map { it.absolutePath }.toTypedArray())
        outState.putString("folder", folder?.absolutePath)
        outState.putInt("quality", quality.ordinal)
        outState.putString("format", format.ext)
    }

    override fun onResume() {
        super.onResume()
        watch()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacksAndMessages(null)
    }

    // ------------------------------------------------------------------ chips

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun chip(text: CharSequence, action: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 14f
        setPadding(dp(4), dp(11), dp(4), dp(11))
        setBackgroundResource(R.drawable.bg_chip)
        setTextColor(ContextCompat.getColorStateList(this@ConvertActivity, R.color.fz_chip_text))
        setOnClickListener { action() }
    }

    /** Rows of four buttons of the same width. */
    private fun addRows(box: LinearLayout, chips: List<TextView>) {
        for (group in chips.chunked(4)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until 4) {
                val view = group.getOrNull(i) ?: View(this)
                row.addView(view, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            box.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun buildGrid(box: LinearLayout, formats: List<OutFormat>) {
        val chips = formats.map { f -> chip(f.label) { format = f; showSelection() }.also { formatChips[f] = it } }
        addRows(box, chips)
    }

    private fun buildQuality(box: LinearLayout) {
        val names = mapOf(
            Quality.ORIGINAL to R.string.conv_q_original,
            Quality.HIGH to R.string.conv_q_high,
            Quality.MEDIUM to R.string.conv_q_medium,
            Quality.SMALL to R.string.conv_q_small
        )
        val chips = Quality.values().map { q ->
            chip(getString(names.getValue(q))) { quality = q; showSelection() }.also { qualityChips[q] = it }
        }
        addRows(box, chips)
    }

    private fun showSelection() {
        formatChips.forEach { (f, view) -> view.isSelected = f.ext == format.ext }
        qualityChips.forEach { (q, view) -> view.isSelected = q == quality }
    }

    // ------------------------------------------------------------------ screen state

    private fun showFiles() {
        val onlySound = files.isNotEmpty() && files.all { it.extension.lowercase() in ConvertFormats.AUDIO_ONLY_EXT }
        findViewById<View>(R.id.convVideoBlock).visibility = if (onlySound) View.GONE else View.VISIBLE
        if (onlySound && format.video) format = ConvertFormats.AUDIO.first()
        findViewById<TextView>(R.id.convFiles).text = when {
            files.isEmpty() -> getString(R.string.conv_no_files)
            files.size <= 5 -> files.joinToString("\n") { it.name }
            else -> files.take(5).joinToString("\n") { it.name } + "\n+" + (files.size - 5)
        }
        showSelection()
    }

    private fun showFolder() {
        findViewById<TextView>(R.id.convFolderPath).text = folder?.absolutePath ?: getString(R.string.conv_same_folder)
    }

    // ------------------------------------------------------------------ work

    private fun start() {
        if (files.isEmpty()) {
            Toast.makeText(this, R.string.conv_no_files, Toast.LENGTH_SHORT).show()
            return
        }
        // copies, so that changing the screen later does not change the running job
        val app = applicationContext
        val list = files.toList()
        val out = format
        val level = quality
        val dir = folder
        val title = getString(R.string.conv_task, out.label)
        task = JobQueue.enqueue(this, title, JobQueue.KIND_CONVERT) { job ->
            Converter.run(app, job, list, out, level, dir)
        }
        watch()
    }

    /** Shows how far the newest conversion is, also after leaving the screen and coming back. */
    private fun watch() {
        handler.removeCallbacksAndMessages(null)
        val t = task ?: return
        val box = findViewById<View>(R.id.convProgressBox)
        val text = findViewById<TextView>(R.id.convStatus)
        val bar = findViewById<ProgressBar>(R.id.convProgress)
        val cancel = findViewById<View>(R.id.convCancel)
        box.visibility = View.VISIBLE
        val running = t.state < 2
        bar.visibility = if (running) View.VISIBLE else View.GONE
        cancel.visibility = if (running) View.VISIBLE else View.GONE
        if (running) {
            bar.isIndeterminate = t.percent < 0
            if (t.percent >= 0) bar.progress = t.percent
            text.text = when {
                t.state == 0 -> getString(R.string.conv_waiting)
                t.percent >= 0 -> t.text + "  " + t.percent + "%"
                else -> t.text
            }
            handler.postDelayed({ watch() }, 300)
            return
        }
        val error = t.error
        text.text = when {
            error is CancelledException -> getString(R.string.cancelled)
            error != null -> error.message ?: error.javaClass.simpleName
            else -> {
                val made = (t.result as? List<*>).orEmpty().filterIsInstance<File>()
                getString(R.string.conv_done) + "\n" + made.joinToString("\n") { it.absolutePath }
            }
        }
    }

    companion object {
        private var task: JobQueue.Task? = null
    }
}
