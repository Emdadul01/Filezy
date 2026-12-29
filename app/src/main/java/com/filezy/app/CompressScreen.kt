package com.filezy.app

import android.app.Activity
import android.app.Dialog
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import java.io.File

/** A row (or grid) of choices where exactly one is selected. */
class Segments(
    private val box: LinearLayout,
    labels: List<String>,
    columns: Int,
    initial: Int,
    private val onChange: (Int) -> Unit = {}
) {
    private val cells = ArrayList<TextView>()
    private val thumb = ContextCompat.getDrawable(box.context, R.drawable.bg_seg_on)!!
    private val thumbRect = android.graphics.Rect()
    private var slide: android.animation.ValueAnimator? = null

    var selected = initial.coerceIn(0, labels.size - 1)
        private set

    init {
        val context = box.context
        val dp = context.resources.displayMetrics.density
        box.removeAllViews()
        box.orientation = LinearLayout.VERTICAL
        val track = object : android.graphics.drawable.LayerDrawable(
            arrayOf(ContextCompat.getDrawable(context, R.drawable.bg_seg)!!)
        ) {
            override fun draw(canvas: android.graphics.Canvas) {
                super.draw(canvas)
                thumb.bounds = thumbRect
                thumb.draw(canvas)
            }
        }
        box.background = track
        box.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> moveThumb(false) }
        val pad = (3 * dp).toInt()
        box.setPadding(pad, pad, pad, pad)
        var row: LinearLayout? = null
        labels.forEachIndexed { i, label ->
            if (i % columns == 0) {
                row = LinearLayout(context).also {
                    box.addView(it, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
            }
            val cell = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12f
                maxLines = 2
                minHeight = (40 * dp).toInt()
                setPadding((4 * dp).toInt(), 0, (4 * dp).toInt(), 0)
                setOnClickListener { select(i) }
            }
            cells.add(cell)
            row?.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        // a short last row keeps the same cell width
        val missing = (columns - labels.size % columns) % columns
        repeat(missing) { row?.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) }
        paint()
    }

    fun select(index: Int) {
        if (index == selected || index !in cells.indices) return
        selected = index
        paint()
        moveThumb(true)
        onChange(index)
    }

    var enabled: Boolean = true
        set(value) {
            field = value
            box.alpha = if (value) 1f else 0.4f
            cells.forEach { it.isEnabled = value }
        }

    private fun moveThumb(animate: Boolean) {
        val cell = cells.getOrNull(selected) ?: return
        val row = cell.parent as? View ?: return
        val to = android.graphics.Rect(cell.left, cell.top, cell.right, cell.bottom)
        to.offset(row.left, row.top)
        slide?.cancel()
        if (!animate) {
            thumbRect.set(to)
            box.invalidate()
            return
        }
        slide = android.animation.ValueAnimator.ofObject(
            android.animation.RectEvaluator(), android.graphics.Rect(thumbRect), to
        ).apply {
            duration = 280
            interpolator = android.view.animation.DecelerateInterpolator(2f)
            addUpdateListener {
                thumbRect.set(it.animatedValue as android.graphics.Rect)
                box.invalidate()
            }
            start()
        }
    }

    private fun paint() {
        cells.forEachIndexed { i, cell ->
            val on = i == selected
            cell.setTextColor(ContextCompat.getColor(cell.context, if (on) R.color.fz_ink else R.color.fz_muted))
        }
    }
}

class CompressOptions(
    val name: String,
    val type: ArchiveType,
    val level: Int,
    val password: String?,
    val encryption: Int,
    val volumeBytes: Long,
    val deleteSources: Boolean
)

/** The full-screen "New archive" form, shared by the homepage and the two-pane screen. */
object CompressScreen {

    fun show(
        activity: Activity,
        prefs: Prefs,
        items: List<FileEntry>,
        currentDir: File,
        onCreate: (CompressOptions) -> Unit
    ) {
        if (items.isEmpty()) return
        val dialog = Dialog(activity, R.style.Theme_Filezy_FullScreen)
        val v = activity.layoutInflater.inflate(R.layout.screen_compress, null)
        dialog.setContentView(v)

        val nameEt = v.findViewById<EditText>(R.id.c_name)
        val passEt = v.findViewById<EditText>(R.id.c_pass)
        val splitEt = v.findViewById<EditText>(R.id.c_split_custom)
        val deleteSwitch = v.findViewById<SwitchCompat>(R.id.c_delete)

        val types = listOf(
            ArchiveType.ZIP, ArchiveType.SEVENZ, ArchiveType.TAR,
            ArchiveType.TAR_GZ, ArchiveType.TAR_BZ2, ArchiveType.TAR_XZ
        )
        val mb = 1024L * 1024L
        // No, 100 MB, 650 MB, 1 GB, 2 GB, 4 GB (max FAT32 file), custom
        val splitSizes = longArrayOf(0L, 100 * mb, 650 * mb, 1024 * mb, 2048 * mb, 4096 * mb - 1, -1L)

        val first = items[0]
        val base = if (items.size == 1) {
            if (first.isDir) first.name else first.name.substringBeforeLast('.', first.name)
        } else {
            currentDir.name.ifEmpty { "archive" }
        }
        nameEt.setText(base)
        v.findViewById<TextView>(R.id.c_subtitle).text =
            if (items.size == 1) first.name else activity.getString(R.string.selected_count, items.size)

        val dir = if (prefs.useArchiveFolder && prefs.archiveFolder.isNotEmpty()) File(prefs.archiveFolder) else currentDir
        v.findViewById<TextView>(R.id.c_dir).text = dir.absolutePath

        val levels = Segments(
            v.findViewById(R.id.c_level), activity.resources.getStringArray(R.array.compress_levels_short).toList(),
            3, prefs.zipLevel.coerceIn(0, 5)
        )
        val encryption = Segments(
            v.findViewById(R.id.c_enc), activity.resources.getStringArray(R.array.zip_encryption).toList(),
            3, prefs.zipEncryption.coerceIn(0, 2)
        )
        val split = Segments(
            v.findViewById(R.id.c_split), activity.resources.getStringArray(R.array.split_volume_sizes).toList(),
            4, 0
        ) { splitEt.visibility = if (splitSizes[it] < 0) View.VISIBLE else View.GONE }
        val format = Segments(
            v.findViewById(R.id.c_format), activity.resources.getStringArray(R.array.archive_formats).toList(),
            4, 0
        ) {
            val zip = types[it] == ArchiveType.ZIP
            passEt.isEnabled = zip
            passEt.alpha = if (zip) 1f else 0.4f
            encryption.enabled = zip
            if (!zip) passEt.setText("")
            val level = if (types[it] == ArchiveType.SEVENZ) prefs.sevenZLevel else prefs.zipLevel
            levels.select(level.coerceIn(0, 5))
        }
        deleteSwitch.isChecked = prefs.deleteAfterCompress

        val create = v.findViewById<View>(R.id.c_create)
        fun checkName() {
            val name = nameEt.text.toString().trim()
            val ok = name.isNotEmpty() && !name.contains('/')
            create.isEnabled = ok
            create.alpha = if (ok) 1f else 0.4f
        }
        nameEt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = checkName()
        })
        checkName()

        v.findViewById<View>(R.id.c_close).setOnClickListener { dialog.dismiss() }
        create.setOnClickListener {
            val type = types[format.selected]
            var volume = splitSizes[split.selected]
            if (volume < 0) {
                val customMb = splitEt.text.toString().toLongOrNull() ?: 0L
                if (customMb <= 0L) {
                    Toast.makeText(activity, R.string.split_custom_invalid, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                volume = customMb * mb
            }
            val deleteSources = deleteSwitch.isChecked
            prefs.deleteAfterCompress = deleteSources
            if (type == ArchiveType.ZIP) {
                prefs.zipLevel = levels.selected
                prefs.zipEncryption = encryption.selected
            } else if (type == ArchiveType.SEVENZ) {
                prefs.sevenZLevel = levels.selected
            }
            dialog.dismiss()
            onCreate(
                CompressOptions(
                    nameEt.text.toString().trim(), type, levels.selected,
                    passEt.text.toString().ifEmpty { null }, encryption.selected, volume, deleteSources
                )
            )
        }
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
}
