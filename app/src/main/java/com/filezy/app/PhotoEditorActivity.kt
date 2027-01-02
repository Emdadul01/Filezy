package com.filezy.app

import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.filezy.app.photo.Adjust
import com.filezy.app.photo.ColorParams
import com.filezy.app.photo.EditOp
import com.filezy.app.photo.EditorView
import com.filezy.app.photo.Filter
import com.filezy.app.photo.PhotoIO
import com.filezy.app.photo.Renderer
import com.filezy.app.photo.Shape
import com.filezy.app.photo.ShapeType
import com.filezy.app.photo.Turn
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Photo editor: crop, rotate and flip, draw, adjust, filters, free edit and distort. Built in code, always dark. */
class PhotoEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_SAVED = "saved"
        private const val PREVIEW_SIDE = 1440
        private const val PREVIEW_PIXELS = 2_100_000

        /** Longest side of the quick preview shown while a slider moves. */
        private const val LIVE_SIDE = 900
    }

    private enum class Tool(val title: Int, val icon: Int) {
        CROP(R.string.pe_crop, R.drawable.ic_pe_crop),
        ROTATE(R.string.pe_rotate, R.drawable.ic_pe_rotate),
        DRAW(R.string.pe_draw, R.drawable.ic_pe_draw),
        ADJUST(R.string.pe_adjust, R.drawable.ic_pe_adjust),
        FILTERS(R.string.pe_filters, R.drawable.ic_pe_filters),
        FREE(R.string.pe_free, R.drawable.ic_pe_free),
        DISTORT(R.string.pe_distort, R.drawable.ic_pe_distort)
    }

    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var source: File
    private var base: Bitmap? = null

    /** The preview with every applied step. */
    private var current: Bitmap? = null

    /** Applied steps (one per "Apply"), and the ones taken back. */
    private var steps: List<List<EditOp>> = emptyList()
    private val redo = ArrayList<List<EditOp>>()

    private var tool: Tool? = null
    private var busy = false
    // live preview: one render runs at a time, and only the newest waiting request is kept
    private var previewEpoch = 0
    private var previewRunning = false
    private var previewWaiting: Pair<List<EditOp>, Boolean>? = null
    private var smallFrom: Bitmap? = null
    private var small: Bitmap? = null

    // state of the open tool
    private val turns = ArrayList<Turn>()
    private var straighten = 0f
    private var params = ColorParams()

    private lateinit var editor: EditorView
    private lateinit var progress: ProgressBar
    private lateinit var topBar: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var bottom: LinearLayout
    private lateinit var undoButton: ImageView
    private lateinit var redoButton: ImageView
    private lateinit var saveButton: TextView

    private val accent by lazy { ContextCompat.getColor(this, R.color.fz_accent) }
    private val dim = Color.rgb(150, 152, 158)
    private val chipColor = Color.rgb(38, 39, 43)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH)
        if (path == null) {
            finish()
            return
        }
        source = File(path)
        buildScreen()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        setBusy(true)
        worker.execute {
            val loaded = try {
                PhotoIO.preview(source.path, PREVIEW_SIDE)
            } catch (e: Throwable) {
                null
            }
            ui {
                if (loaded == null) {
                    Toast.makeText(this, R.string.pe_open_failed, Toast.LENGTH_LONG).show()
                    finish()
                } else {
                    base = loaded
                    current = loaded
                    editor.setImage(loaded)
                    setBusy(false)
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        editor.resetView()
    }

    override fun onDestroy() {
        // a save that is already running is allowed to finish
        worker.shutdown()
        super.onDestroy()
    }

    private fun ui(block: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed) block() }

    // ---------------------------------------------------------------- screen

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun scrolling(content: LinearLayout): HorizontalScrollView = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        content.gravity = Gravity.CENTER
        content.setPadding(dp(8), 0, dp(8), 0)
        addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun label(text: CharSequence, size: Float = 13f, color: Int = Color.WHITE): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    private fun rounded(color: Int, radius: Int = 18): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun iconButton(icon: Int, description: Int, action: () -> Unit): ImageView = ImageView(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        contentDescription = getString(description)
        scaleType = ImageView.ScaleType.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        setOnClickListener { if (!busy) action() }
    }

    /** Icon above a small caption. */
    private fun toolButton(icon: Int, title: Int, selected: Boolean, action: () -> Unit): TextView =
        label(getString(title), 11f, if (selected) accent else Color.WHITE).apply {
            val d = ContextCompat.getDrawable(context, icon)!!.mutate()
            d.setTint(if (selected) accent else Color.WHITE)
            setCompoundDrawablesWithIntrinsicBounds(null, d, null, null)
            compoundDrawablePadding = dp(4)
            maxLines = 1
            minWidth = dp(66)
            setPadding(dp(6), dp(8), dp(6), dp(8))
            setOnClickListener { if (!busy) action() }
        }

    private fun chip(text: CharSequence, selected: Boolean, action: () -> Unit): TextView = label(text).apply {
        background = rounded(if (selected) accent else chipColor)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        setOnClickListener { if (!busy) action() }
    }

    /** A row of chips of which one is selected. */
    private fun chips(names: List<String>, selected: Int, action: (Int) -> Unit): View {
        val content = row()
        val views = ArrayList<TextView>()
        names.forEachIndexed { i, name ->
            val v = chip(name, i == selected) {
                views.forEachIndexed { j, other -> other.background = rounded(if (i == j) accent else chipColor) }
                action(i)
            }
            views.add(v)
            content.addView(v)
        }
        return scrolling(content)
    }

    /** One labelled slider with its value and a button that puts it back to [default]. */
    private inner class Slider(
        title: CharSequence, private var min: Int, max: Int, private var default: Int, start: Int,
        private val format: (Int) -> String, private val onRelease: () -> Unit, private val onChange: (Int) -> Unit
    ) {
        val view: LinearLayout = row()
        private val name = label(title, 12f, dim)
        private val bar = SeekBar(this@PhotoEditorActivity)
        private val value = label("", 12f)
        private val reset = ImageView(this@PhotoEditorActivity)

        init {
            view.setPadding(dp(16), dp(2), dp(8), dp(2))
            name.gravity = Gravity.START
            name.maxLines = 1
            view.addView(name, LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT))
            bar.progressTintList = ColorStateList.valueOf(accent)
            bar.thumbTintList = ColorStateList.valueOf(accent)
            bar.progressBackgroundTintList = ColorStateList.valueOf(Color.GRAY)
            view.addView(bar, LinearLayout.LayoutParams(0, dp(40), 1f))
            value.gravity = Gravity.END
            view.addView(value, LinearLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT))
            reset.setImageResource(R.drawable.ic_refresh)
            reset.imageTintList = ColorStateList.valueOf(Color.WHITE)
            reset.scaleType = ImageView.ScaleType.CENTER
            reset.contentDescription = getString(R.string.pe_reset)
            reset.setOnClickListener {
                val current = bar.progress + this.min
                if (!busy && current != this.default) {
                    set(this.default)
                    this.onChange(this.default)
                    this.onRelease()
                }
            }
            view.addView(reset, LinearLayout.LayoutParams(dp(40), dp(40)))
            range(min, max, default, start)
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    // this@Slider.min, not the value the slider was made with: Adjust moves the range
                    val v = progress + this@Slider.min
                    show(v)
                    if (fromUser) this@Slider.onChange(v)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) = this@Slider.onRelease()
            })
        }

        private fun show(v: Int) {
            value.text = format(v)
            reset.alpha = if (v == default) 0.3f else 1f
        }

        /** Moves the slider without telling [onChange]. */
        fun set(v: Int) {
            bar.progress = v - min
            show(v)
        }

        fun range(newMin: Int, newMax: Int, newDefault: Int, v: Int) {
            min = newMin
            default = newDefault
            bar.max = newMax - newMin
            set(v)
        }

        fun title(text: CharSequence) {
            name.text = text
        }
    }

    private fun slider(
        title: CharSequence, min: Int, max: Int, start: Int,
        format: (Int) -> String = { it.toString() },
        default: Int = start,
        onRelease: () -> Unit = {},
        onChange: (Int) -> Unit
    ): Slider = Slider(title, min, max, default, start, format, onRelease, onChange)

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        topBar = row()
        topBar.addView(iconButton(R.drawable.ic_pe_close, R.string.cancel) { goBack() })
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        undoButton = iconButton(R.drawable.ic_undo, R.string.undo) { undo() }
        redoButton = iconButton(R.drawable.ic_redo, R.string.redo) { redo() }
        topBar.addView(undoButton)
        topBar.addView(redoButton)
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        saveButton = chip(getString(R.string.save), true) { askSave() }
        topBar.addView(saveButton)
        root.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        val stage = FrameLayout(this)
        editor = EditorView(this)
        stage.addView(editor, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        progress = ProgressBar(this)
        progress.indeterminateTintList = ColorStateList.valueOf(accent)
        stage.addView(progress, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        root.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(panel)
        bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bottom)
        setContentView(root)

        editor.onDrawChanged = { updateHistoryButtons() }
        editor.onTextRequest = { x, y -> askText(x, y, null) }
        editor.onCompare = { on ->
            if (tool == null) {
                editor.setImage(if (on) base else current)
            } else if ((tool == Tool.ADJUST || tool == Tool.FILTERS) && !params.isIdentity) {
                if (on) {
                    stopPreview()
                    editor.setImage(current)
                } else {
                    preview(listOf(EditOp.Tune(params)))
                }
            }
        }
        showMainBar()
    }

    private fun setBusy(value: Boolean) {
        busy = value
        progress.visibility = if (value) View.VISIBLE else View.GONE
        editor.isEnabled = !value
        updateHistoryButtons()
    }

    private fun updateHistoryButtons() {
        val drawing = tool == Tool.DRAW
        val canUndo = !busy && if (drawing) editor.canUndoDraw else tool == null && steps.isNotEmpty()
        val canRedo = !busy && if (drawing) editor.canRedoDraw else tool == null && redo.isNotEmpty()
        undoButton.alpha = if (canUndo) 1f else 0.3f
        redoButton.alpha = if (canRedo) 1f else 0.3f
        saveButton.visibility = if (tool == null) View.VISIBLE else View.INVISIBLE
        saveButton.alpha = if (!busy && steps.isNotEmpty()) 1f else 0.4f
        if (drawing) refreshDrawOptions()
    }

    private fun showMainBar() {
        panel.removeAllViews()
        bottom.removeAllViews()
        if (steps.isNotEmpty()) panel.addView(label(getString(R.string.pe_compare_hint), 11f, dim))
        val content = row()
        for (t in Tool.values()) content.addView(toolButton(t.icon, t.title, false) { openTool(t) })
        bottom.addView(scrolling(content))
    }

    private fun showApplyBar(t: Tool) {
        bottom.removeAllViews()
        val bar = row()
        bar.addView(iconButton(R.drawable.ic_pe_close, R.string.cancel) { cancelTool() })
        bar.addView(label(getString(t.title), 15f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(iconButton(R.drawable.ic_pe_check, R.string.pe_apply) { applyTool() })
        bottom.addView(bar)
    }

    // ---------------------------------------------------------------- tools

    private fun openTool(t: Tool) {
        if (current == null) return
        tool = t
        panel.removeAllViews()
        showApplyBar(t)
        turns.clear()
        straighten = 0f
        params = ColorParams()
        editor.setImage(current)
        editor.setMode(
            when (t) {
                Tool.CROP -> EditorView.Mode.CROP
                Tool.DRAW -> EditorView.Mode.DRAW
                Tool.FREE -> EditorView.Mode.FREE
                Tool.DISTORT -> EditorView.Mode.DISTORT
                else -> EditorView.Mode.VIEW
            }
        )
        when (t) {
            Tool.CROP -> cropPanel()
            Tool.ROTATE -> rotatePanel()
            Tool.DRAW -> drawPanel()
            Tool.ADJUST -> adjustPanel(Adjust.BRIGHTNESS)
            Tool.FILTERS -> filterPanel()
            Tool.FREE -> freePanel()
            Tool.DISTORT -> distortPanel()
        }
        updateHistoryButtons()
    }

    private fun closeTool() {
        tool = null
        stopPreview()
        editor.setMode(EditorView.Mode.VIEW)
        editor.setImage(current)
        showMainBar()
        updateHistoryButtons()
    }

    private fun cancelTool() = closeTool()

    private fun applyTool() {
        val t = tool ?: return
        val ops: List<EditOp> = when (t) {
            Tool.CROP -> listOfNotNull(editor.cropResult()?.let { EditOp.Crop(it) })
            Tool.ROTATE -> turns.map<Turn, EditOp> { EditOp.Rotate(it) } +
                (if (straighten != 0f) listOf(EditOp.Straighten(straighten)) else emptyList())
            Tool.DRAW -> if (editor.shapes.isEmpty()) emptyList() else listOf(EditOp.Draw(editor.shapes))
            Tool.ADJUST, Tool.FILTERS -> if (params.isIdentity) emptyList() else listOf(EditOp.Tune(params))
            Tool.FREE -> listOfNotNull(
                editor.freeResult()?.let { EditOp.Warp(it, true, editor.freeBackground) }
            )
            Tool.DISTORT -> listOfNotNull(editor.distortResult()?.let { EditOp.Warp(it, false, 0) })
        }
        if (ops.isEmpty()) {
            closeTool()
            return
        }
        val from = current ?: return
        stopPreview()
        setBusy(true)
        worker.execute {
            val result = runOps(from, ops, PREVIEW_PIXELS)
            ui {
                setBusy(false)
                if (result == null) {
                    toast(R.string.pe_no_memory)
                } else {
                    steps = steps + listOf(ops)
                    redo.clear()
                    current = result
                    closeTool()
                }
            }
        }
    }

    /** null when there is not enough memory. */
    private fun runOps(from: Bitmap, ops: List<EditOp>, maxPixels: Int): Bitmap? = try {
        var b = from
        for (op in ops) b = Renderer.apply(b, op, maxPixels)
        b
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: Exception) {
        null
    }

    /**
     * Shows [ops] on the applied picture. [live] = a finger is still on the slider, so a smaller copy is used. Every
     * finished render is shown, also when a newer value is already waiting: the picture follows the finger.
     */
    private fun preview(ops: List<EditOp>, live: Boolean = false) {
        previewWaiting = ops to live
        runPreview()
    }

    private fun runPreview() {
        if (previewRunning) return
        val (ops, live) = previewWaiting ?: return
        val from = current ?: return
        previewWaiting = null
        previewRunning = true
        val epoch = previewEpoch
        worker.execute {
            val result = runOps(if (live) smallCopy(from) else from, ops, PREVIEW_PIXELS)
            ui {
                previewRunning = false
                if (epoch == previewEpoch && result != null) editor.setImage(result)
                runPreview()
            }
        }
    }

    /** Forgets waiting and running previews, for when the tool is left. */
    private fun stopPreview() {
        previewEpoch++
        previewWaiting = null
    }

    /** Worker thread only. */
    private fun smallCopy(of: Bitmap): Bitmap {
        small?.let { if (smallFrom === of) return it }
        val longest = max(of.width, of.height)
        val made = if (longest <= LIVE_SIDE) {
            of
        } else {
            val k = LIVE_SIDE.toFloat() / longest
            Bitmap.createScaledBitmap(of, max(1, (of.width * k).toInt()), max(1, (of.height * k).toInt()), true)
        }
        smallFrom = of
        small = made
        return made
    }

    private fun cropPanel() {
        val bm = current ?: return
        val names = listOf(
            getString(R.string.pe_ratio_free), getString(R.string.pe_ratio_original),
            "1:1", "4:3", "3:4", "16:9", "9:16", "3:2", "2:3"
        )
        val ratios = floatArrayOf(
            0f, bm.width.toFloat() / bm.height, 1f, 4f / 3f, 3f / 4f, 16f / 9f, 9f / 16f, 3f / 2f, 2f / 3f
        )
        panel.addView(chips(names, 0) { editor.setCropRatio(ratios[it]) })
    }

    private fun rotatePanel() {
        val angle = slider(getString(R.string.pe_straighten), -45, 45, 0, { "$it°" }) {
            straighten = it.toFloat()
            editor.tilt = straighten
        }
        panel.addView(angle.view)
        val content = row()
        val buttons = listOf(
            Triple(R.drawable.ic_pe_rotate_left, R.string.pe_rotate_left, Turn.LEFT),
            Triple(R.drawable.ic_pe_rotate_right, R.string.pe_rotate_right, Turn.RIGHT),
            Triple(R.drawable.ic_pe_flip_h, R.string.pe_flip_h, Turn.FLIP_HORIZONTAL),
            Triple(R.drawable.ic_pe_flip_v, R.string.pe_flip_v, Turn.FLIP_VERTICAL)
        )
        for ((icon, title, turn) in buttons) {
            content.addView(toolButton(icon, title, false) {
                turns.add(turn)
                // a mirror image leans the other way
                if (turn == Turn.FLIP_HORIZONTAL || turn == Turn.FLIP_VERTICAL) {
                    straighten = -straighten
                    angle.set(straighten.roundToInt())
                    editor.tilt = straighten
                }
                preview(turns.map<Turn, EditOp> { EditOp.Rotate(it) })
            })
        }
        panel.addView(scrolling(content))
    }

    private fun adjustName(a: Adjust): Int = when (a) {
        Adjust.BRIGHTNESS -> R.string.pe_brightness
        Adjust.CONTRAST -> R.string.pe_contrast
        Adjust.SATURATION -> R.string.pe_saturation
        Adjust.EXPOSURE -> R.string.pe_exposure
        Adjust.HIGHLIGHTS -> R.string.pe_highlights
        Adjust.SHADOWS -> R.string.pe_shadows
        Adjust.WARMTH -> R.string.pe_warmth
        Adjust.TINT -> R.string.pe_tint
        Adjust.SHARPEN -> R.string.pe_sharpen
        Adjust.FADE -> R.string.pe_fade
        Adjust.VIGNETTE -> R.string.pe_vignette
    }

    private fun adjustPanel(selected: Adjust) {
        panel.removeAllViews()
        var active = selected
        val s = slider(
            getString(adjustName(active)), active.min, 100, params[active], default = 0,
            onRelease = { preview(listOf(EditOp.Tune(params))) }
        ) {
            params = params.with(active, it)
            preview(listOf(EditOp.Tune(params)), live = true)
        }
        panel.addView(s.view)
        val names = Adjust.values().map { getString(adjustName(it)) } + getString(R.string.pe_reset)
        panel.addView(chips(names, active.ordinal) { i ->
            if (i == Adjust.values().size) {
                params = ColorParams()
                preview(emptyList())
                adjustPanel(Adjust.BRIGHTNESS)
            } else {
                active = Adjust.values()[i]
                s.title(getString(adjustName(active)))
                s.range(active.min, 100, 0, params[active])
            }
        })
    }

    private fun filterName(f: Filter): Int = when (f) {
        Filter.NONE -> R.string.pe_f_none
        Filter.VIVID -> R.string.pe_f_vivid
        Filter.CHROME -> R.string.pe_f_chrome
        Filter.WARM -> R.string.pe_f_warm
        Filter.COOL -> R.string.pe_f_cool
        Filter.MONO -> R.string.pe_f_mono
        Filter.NOIR -> R.string.pe_f_noir
        Filter.SEPIA -> R.string.pe_f_sepia
        Filter.VINTAGE -> R.string.pe_f_vintage
        Filter.FADED -> R.string.pe_f_faded
        Filter.DRAMA -> R.string.pe_f_drama
        Filter.TEAL_ORANGE -> R.string.pe_f_teal_orange
        Filter.INVERT -> R.string.pe_f_invert
    }

    private fun filterPanel() {
        val bm = current ?: return
        val strength = slider(
            getString(R.string.pe_strength), 0, 100, params.strength, default = 100,
            onRelease = { preview(listOf(EditOp.Tune(params))) }
        ) {
            params = params.with(params.filter, it)
            preview(listOf(EditOp.Tune(params)), live = true)
        }
        panel.addView(strength.view)
        val content = row()
        val names = ArrayList<TextView>()
        val pictures = ArrayList<ImageView>()
        Filter.values().forEachIndexed { i, filter ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            val picture = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(chipColor)
            }
            val name = label(getString(filterName(filter)), 11f, if (filter == params.filter) accent else Color.WHITE)
            name.maxLines = 1
            cell.addView(picture, LinearLayout.LayoutParams(dp(64), dp(64)))
            cell.addView(name, LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT))
            cell.setOnClickListener {
                if (!busy) {
                    names.forEachIndexed { j, v -> v.setTextColor(if (i == j) accent else Color.WHITE) }
                    params = params.with(filter, 100)
                    strength.set(100)
                    preview(listOf(EditOp.Tune(params)))
                }
            }
            names.add(name)
            pictures.add(picture)
            content.addView(cell)
        }
        panel.addView(scrolling(content))
        // small samples, made one after another in the background
        worker.execute {
            val k = min(1f, 160f / max(bm.width, bm.height))
            val small = Bitmap.createScaledBitmap(bm, max(1, (bm.width * k).toInt()), max(1, (bm.height * k).toInt()), true)
            Filter.values().forEachIndexed { i, filter ->
                val sample = runOps(small, listOf(EditOp.Tune(ColorParams().with(filter, 100))), PREVIEW_PIXELS)
                ui { pictures[i].setImageBitmap(sample) }
            }
        }
    }

    private fun freePanel() {
        panel.addView(label(getString(R.string.pe_free_hint), 11f, dim))
        val angle = slider(getString(R.string.pe_angle), -180, 180, 0, { "$it°" }) { editor.setFree(angle = it.toFloat()) }
        val lowest = (EditorView.MIN_STRETCH * 100).roundToInt()
        val highest = (EditorView.MAX_STRETCH * 100).roundToInt()
        val width = slider(getString(R.string.pe_width), lowest, highest, 100, { "$it%" }) { editor.setFree(sx = it / 100f) }
        val height = slider(getString(R.string.pe_height), lowest, highest, 100, { "$it%" }) { editor.setFree(sy = it / 100f) }
        panel.addView(angle.view)
        panel.addView(width.view)
        panel.addView(height.view)
        editor.onFreeChanged = {
            angle.set(editor.freeAngle.roundToInt())
            width.set((editor.stretchX * 100).roundToInt())
            height.set((editor.stretchY * 100).roundToInt())
        }
        editor.setFree(background = 0)
        val colors = intArrayOf(0, Color.WHITE, Color.BLACK)
        val names = listOf(
            getString(R.string.pe_bg_clear), getString(R.string.pe_bg_white),
            getString(R.string.pe_bg_black), getString(R.string.pe_reset)
        )
        val content = row()
        val views = ArrayList<TextView>()
        names.forEachIndexed { i, name ->
            val v = chip(name, i == 0) {
                if (i < colors.size) {
                    editor.setFree(background = colors[i])
                    views.forEachIndexed { j, other ->
                        if (j < colors.size) other.background = rounded(if (j == i) accent else chipColor)
                    }
                } else {
                    editor.resetFree()
                    angle.set(0)
                    width.set(100)
                    height.set(100)
                }
            }
            views.add(v)
            content.addView(v)
        }
        panel.addView(scrolling(content))
    }

    private fun distortPanel() {
        panel.addView(label(getString(R.string.pe_distort_hint), 11f, dim))
        val content = row()
        content.addView(chip(getString(R.string.pe_reset), false) { editor.resetQuad() })
        panel.addView(scrolling(content))
    }

    // ---------------------------------------------------------------- draw tool

    private val swatches = intArrayOf(
        Color.rgb(229, 72, 12), Color.rgb(229, 30, 55), Color.rgb(255, 204, 0), Color.rgb(52, 199, 89),
        Color.rgb(0, 190, 210), Color.rgb(47, 98, 217), Color.rgb(175, 82, 222), Color.WHITE, Color.BLACK
    )
    private var drawExtras: LinearLayout? = null
    private var toolViews: List<TextView> = emptyList()
    private var sizeSlider: Slider? = null
    private var sizeShownFor: Shape? = null

    private fun drawPanel() {
        val tools = listOf(
            Triple(EditorView.DrawTool.SELECT, R.drawable.ic_pe_select, R.string.pe_select),
            Triple(EditorView.DrawTool.PEN, R.drawable.ic_pe_draw, R.string.pe_pen),
            Triple(EditorView.DrawTool.MARKER, R.drawable.ic_pe_marker, R.string.pe_marker),
            Triple(EditorView.DrawTool.ARROW, R.drawable.ic_pe_arrow, R.string.pe_arrow),
            Triple(EditorView.DrawTool.DOUBLE_ARROW, R.drawable.ic_pe_double_arrow, R.string.pe_double_arrow),
            Triple(EditorView.DrawTool.LINE, R.drawable.ic_pe_line, R.string.pe_line),
            Triple(EditorView.DrawTool.RECT, R.drawable.ic_pe_rect, R.string.pe_rect),
            Triple(EditorView.DrawTool.OVAL, R.drawable.ic_pe_oval, R.string.pe_oval),
            Triple(EditorView.DrawTool.TRIANGLE, R.drawable.ic_pe_triangle, R.string.pe_triangle),
            Triple(EditorView.DrawTool.STAR, R.drawable.ic_pe_star, R.string.pe_star),
            Triple(EditorView.DrawTool.TEXT, R.drawable.ic_pe_text, R.string.pe_text),
            Triple(EditorView.DrawTool.PIXELATE, R.drawable.ic_pe_pixelate, R.string.pe_pixelate),
            Triple(EditorView.DrawTool.ERASER, R.drawable.ic_pe_eraser, R.string.pe_eraser)
        )
        // selected-shape buttons (delete, fill, edit text)
        val extras = row()
        drawExtras = extras
        panel.addView(scrolling(extras))

        val colorRow = row()
        val dots = ArrayList<View>()
        fun dot(color: Int): View = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(dp(if (color == editor.drawColor) 3 else 1), if (color == editor.drawColor) accent else Color.GRAY)
            }
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { setMargins(dp(5), dp(4), dp(5), dp(4)) }
        }

        fun mark(color: Int) {
            dots.forEachIndexed { i, v ->
                val on = swatches[i] == color
                (v.background as GradientDrawable).setStroke(dp(if (on) 3 else 1), if (on) accent else Color.GRAY)
            }
        }

        // hue, saturation and brightness sliders, opened by the Colour button; the drawing changes as they move
        val hsv = FloatArray(3)
        val mixer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        fun mix() {
            val color = Color.HSVToColor(hsv)
            editor.drawColor = color
            editor.liveChange { it.copy(color = color) }
            editor.showBrush = editor.selectedShape() == null
            mark(color)
        }

        fun done() {
            editor.showBrush = false
            editor.endLiveChange()
        }

        fun pick(color: Int) {
            mixer.visibility = View.GONE
            editor.drawColor = color
            editor.changeSelected { it.copy(color = color) }
            mark(color)
        }

        fun openMixer() {
            if (mixer.visibility == View.VISIBLE) {
                mixer.visibility = View.GONE
                return
            }
            Color.colorToHSV(editor.selectedShape()?.color ?: editor.drawColor, hsv)
            mixer.removeAllViews()
            mixer.addView(slider(getString(R.string.pe_hue), 0, 360, hsv[0].roundToInt(), onRelease = { done() }) {
                hsv[0] = it.toFloat()
                mix()
            }.view)
            mixer.addView(
                slider(getString(R.string.pe_saturation), 0, 100, (hsv[1] * 100).roundToInt(), onRelease = { done() }) {
                    hsv[1] = it / 100f
                    mix()
                }.view
            )
            mixer.addView(
                slider(getString(R.string.pe_brightness), 0, 100, (hsv[2] * 100).roundToInt(), onRelease = { done() }) {
                    hsv[2] = it / 100f
                    mix()
                }.view
            )
            mixer.visibility = View.VISIBLE
        }
        for (c in swatches) {
            val v = dot(c)
            v.setOnClickListener { pick(c) }
            dots.add(v)
            colorRow.addView(v)
        }
        colorRow.addView(chip(getString(R.string.pe_color), false) { openMixer() })
        panel.addView(scrolling(colorRow))
        panel.addView(mixer)

        val size = slider(
            getString(R.string.pe_size), 1, 50, sliderSize(editor.drawWidth), default = 8,
            onRelease = {
                editor.showBrush = false
                editor.endLiveChange()
            }
        ) { v ->
            val w = v / 1000f
            editor.drawWidth = w
            editor.liveChange {
                if (it.type == ShapeType.TEXT) it.withTextSize(Shape.textSizeFor(w)).copy(width = w) else it.copy(width = w)
            }
            // with nothing selected the dot shows how thick the next line will be
            editor.showBrush = editor.selectedShape() == null
        }
        sizeSlider = size
        sizeShownFor = null
        panel.addView(size.view)

        val content = row()
        val views = ArrayList<TextView>()
        for ((drawTool, icon, title) in tools) {
            val v = toolButton(icon, title, drawTool == editor.drawTool) { editor.drawTool = drawTool }
            views.add(v)
            content.addView(v)
        }
        toolViews = views
        panel.addView(scrolling(content))
        refreshDrawOptions()
    }

    private var extrasState = ""

    /** Keeps the highlighted tool and the buttons of the selected shape up to date. */
    private fun refreshDrawOptions() {
        val extras = drawExtras ?: return
        toolViews.forEachIndexed { i, v ->
            val on = i == drawToolOrder.indexOf(editor.drawTool)
            v.setTextColor(if (on) accent else Color.WHITE)
            v.compoundDrawables[1]?.setTint(if (on) accent else Color.WHITE)
        }
        val s = editor.selectedShape()
        // the size slider shows the selected shape's own size
        if (s !== sizeShownFor) {
            sizeShownFor = s
            val w = when {
                s == null -> editor.drawWidth
                s.type == ShapeType.TEXT -> Shape.widthForTextSize(s.textSize())
                else -> s.width
            }
            sizeSlider?.set(sliderSize(w))
        }
        val fillable = s?.type?.fillable ?: (editor.drawTool.shape?.fillable == true)
        val filled = s?.filled ?: editor.drawFilled
        val state = "$fillable $filled ${s?.type}"
        if (state == extrasState && extras.childCount > 0) return
        extrasState = state
        extras.removeAllViews()
        if (fillable) {
            extras.addView(chip(getString(R.string.pe_fill), filled) {
                val next = !filled
                editor.drawFilled = next
                if (editor.selectedShape() != null) editor.changeSelected { it.copy(filled = next) } else refreshDrawOptions()
            })
        }
        if (s != null) {
            if (s.type == ShapeType.TEXT) extras.addView(chip(getString(R.string.pe_edit_text), false) {
                // another text may be selected by now: ask the view, not the shape this button was made for
                editor.selectedShape()?.takeIf { it.type == ShapeType.TEXT }?.let { askText(0f, 0f, it) }
            })
            extras.addView(chip(getString(R.string.delete), false) { editor.deleteSelected() })
        }
        // keeps the row from jumping when it has no buttons
        if (extras.childCount == 0) extras.addView(chip(" ", false) {}.apply { visibility = View.INVISIBLE })
    }

    private fun sliderSize(width: Float) = (width * 1000).roundToInt().coerceIn(1, 50)

    private val drawToolOrder = listOf(
        EditorView.DrawTool.SELECT, EditorView.DrawTool.PEN, EditorView.DrawTool.MARKER, EditorView.DrawTool.ARROW,
        EditorView.DrawTool.DOUBLE_ARROW, EditorView.DrawTool.LINE, EditorView.DrawTool.RECT, EditorView.DrawTool.OVAL,
        EditorView.DrawTool.TRIANGLE, EditorView.DrawTool.STAR, EditorView.DrawTool.TEXT, EditorView.DrawTool.PIXELATE,
        EditorView.DrawTool.ERASER
    )

    /** New text centred on (x, y) in picture units, or new words for [old]. */
    private fun askText(x: Float, y: Float, old: Shape?) {
        val bm = current ?: return
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.hint = getString(R.string.pe_text_hint)
        input.setText(old?.text ?: "")
        val holder = FrameLayout(this)
        holder.setPadding(dp(20), dp(8), dp(20), 0)
        holder.addView(input)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pe_text)
            .setView(holder)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val words = input.text.toString().trim()
                if (words.isEmpty()) return@setPositiveButton
                val lines = words.split('\n')
                val longSide = max(bm.width, bm.height).toFloat()
                val oldBox = old?.bounds()
                var size = old?.textSize() ?: Shape.textSizeFor(editor.drawWidth)
                val paint = Renderer.textPaint(100f, Color.WHITE)
                val widest = lines.maxOf { paint.measureText(it) } / 100f
                // long lines shrink so that they start inside the picture
                if (old == null) size = min(size, bm.width / longSide * 0.9f / max(widest, 0.01f))
                val w = widest * size
                val h = lines.size * size * Shape.LINE_HEIGHT
                val cx = oldBox?.cx ?: x
                val cy = oldBox?.cy ?: y
                val points = floatArrayOf(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
                if (old != null) {
                    editor.changeSelected { it.copy(points = points, text = words) }
                } else {
                    editor.addShape(Shape(ShapeType.TEXT, points, editor.drawColor, editor.drawWidth, text = words))
                }
            }
            .show()
    }

    // ---------------------------------------------------------------- undo, back

    private fun undo() {
        if (tool == Tool.DRAW) {
            editor.undoDraw()
            return
        }
        if (tool != null || steps.isEmpty()) return
        val next = steps.dropLast(1)
        rebuild(next) { redo.add(steps.last()) }
    }

    private fun redo() {
        if (tool == Tool.DRAW) {
            editor.redoDraw()
            return
        }
        if (tool != null || redo.isEmpty()) return
        rebuild(steps + listOf(redo.last())) { redo.removeAt(redo.size - 1) }
    }

    private fun rebuild(next: List<List<EditOp>>, done: () -> Unit) {
        val from = base ?: return
        setBusy(true)
        worker.execute {
            val result = runOps(from, next.flatten(), PREVIEW_PIXELS)
            ui {
                setBusy(false)
                if (result == null) {
                    toast(R.string.pe_no_memory)
                } else {
                    done()
                    steps = next
                    current = result
                    editor.setImage(result)
                    showMainBar()
                    updateHistoryButtons()
                }
            }
        }
    }

    private fun goBack() {
        if (busy) {
            // leaving while loading is fine; a running save or apply is left to finish
            if (base == null) finish()
            return
        }
        if (tool != null) {
            cancelTool()
            return
        }
        if (steps.isEmpty()) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.pe_discard)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.discard) { _, _ -> finish() }
            .show()
    }

    // ---------------------------------------------------------------- saving

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    private fun askSave() {
        if (busy) return
        if (steps.isEmpty()) {
            toast(R.string.pe_no_changes)
            return
        }
        val clear = steps.flatten().any { it is EditOp.Warp && (!it.keepFrame || it.background == 0) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val formats = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val jpg = RadioButton(this).apply {
            id = View.generateViewId()
            text = "JPG"
        }
        val png = RadioButton(this).apply {
            id = View.generateViewId()
            text = "PNG"
        }
        formats.addView(jpg)
        formats.addView(png)
        box.addView(formats)
        val note = TextView(this).apply {
            setText(R.string.pe_jpg_note)
            textSize = 12f
        }
        box.addView(note)
        val replace = CheckBox(this).apply { setText(R.string.pe_replace) }
        box.addView(replace)

        fun update(usePng: Boolean) {
            val allowed = PhotoIO.canReplace(source, usePng)
            replace.isEnabled = allowed
            if (!allowed) replace.isChecked = false
            note.visibility = if (clear && !usePng) View.VISIBLE else View.GONE
        }
        val startPng = clear || source.extension.equals("png", true)
        formats.check(if (startPng) png.id else jpg.id)
        update(startPng)
        formats.setOnCheckedChangeListener { _, id -> update(id == png.id) }

        val dialog: AlertDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.save)
            .setView(box)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ -> save(formats.checkedRadioButtonId == png.id, replace.isChecked) }
            .create()
        dialog.show()
    }

    private fun save(png: Boolean, replace: Boolean) {
        val ops = steps.flatten()
        setBusy(true)
        Toast.makeText(this, R.string.pe_saving, Toast.LENGTH_SHORT).show()
        worker.execute {
            var saved: File? = null
            var width = 0
            var height = 0
            var error: String? = null
            var limit = PhotoIO.maxPixels()
            // on a phone that runs short of memory, try again with a smaller picture
            for (attempt in 0 until 3) {
                try {
                    val full = PhotoIO.load(source.path, 16384, limit)?.bitmap
                        ?: throw IllegalStateException(getString(R.string.pe_open_failed))
                    var b = full
                    for (op in ops) {
                        val next = Renderer.apply(b, op, limit)
                        if (next !== b) b.recycle()
                        b = next
                    }
                    val target = if (replace) source else PhotoIO.copyTarget(source, png)
                    PhotoIO.save(b, source, target, png, 95, cacheDir)
                    saved = target
                    width = b.width
                    height = b.height
                    b.recycle()
                    error = null
                    break
                } catch (e: OutOfMemoryError) {
                    error = getString(R.string.pe_no_memory)
                    limit /= 2
                } catch (e: Exception) {
                    error = e.message ?: e.javaClass.simpleName
                    break
                }
            }
            val file = saved
            // also when the screen was closed meanwhile, other apps should see the new picture
            if (file != null) MediaScannerConnection.scanFile(applicationContext, arrayOf(file.path), null, null)
            ui {
                setBusy(false)
                if (file == null) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.failed)
                        .setMessage(error ?: "")
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                } else {
                    Toast.makeText(this, getString(R.string.pe_saved, file.name, width, height), Toast.LENGTH_LONG).show()
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_SAVED, file.path))
                    finish()
                }
            }
        }
    }
}
