package com.filezy.app

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.filezy.app.photo.Adjust
import com.filezy.app.photo.ColorParams
import com.filezy.app.photo.Filter
import com.filezy.app.video.Exporter
import com.filezy.app.video.FastPlayer
import com.filezy.app.video.Preview
import com.filezy.app.video.Ratio
import com.filezy.app.video.TextArt
import com.filezy.app.video.TextLayer
import com.filezy.app.video.TrimBar
import com.filezy.app.video.VideoEdit
import com.filezy.app.video.VideoInfo
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Video editor: cut, speed, volume, reverse, extract audio, add sound, text, ratio, adjust and filters. */
class VideoEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
    }

    private enum class Tool(val title: Int, val icon: Int) {
        CUT(R.string.ve_cut, R.drawable.ic_cut),
        SPEED(R.string.ve_speed, R.drawable.ic_clock),
        VOLUME(R.string.ve_volume, R.drawable.ic_audio),
        REVERSE(R.string.ve_reverse, R.drawable.ic_pe_flip_h),
        EXTRACT(R.string.ve_extract, R.drawable.ic_unarchive),
        SOUND(R.string.ve_sound, R.drawable.ic_add),
        TEXT(R.string.ve_text, R.drawable.ic_pe_text),
        RATIO(R.string.ve_ratio, R.drawable.ic_pe_crop),
        ADJUST(R.string.pe_adjust, R.drawable.ic_pe_adjust),
        FILTERS(R.string.pe_filters, R.drawable.ic_pe_filters)
    }

    private lateinit var source: File
    private lateinit var info: VideoInfo
    private var tool = Tool.CUT

    // the edit
    private var startMs = 0L
    private var endMs = 0L
    private var removeSelection = false
    private var speed = 1f
    private var volume = 100
    private var reverse = false
    private var sound: File? = null
    private var soundName = ""
    private var soundVolume = 100
    private var soundLoop = true
    private val texts = ArrayList<TextLayer>()
    private var selectedText = -1
    private var ratio = Ratio.ORIGINAL
    private var fill = true
    private var color = ColorParams()
    private var changed = false

    // preview
    private var preview: Preview? = null
    private var player: MediaPlayer? = null
    private var music: MediaPlayer? = null
    private var enhancer: LoudnessEnhancer? = null
    private var ready = false
    private var exporting = false
    private var playing = false
    private var position = 0L
    private var videoSurface: Surface? = null
    private var fastSurface: Surface? = null
    private var fast: FastPlayer? = null
    private var fastBroken = false
    private var fastShown = 0L
    // the video's own sound while the fast preview shows the picture
    private var voice: MediaPlayer? = null
    private var voiceReady = false
    private var voiceSynced = 0L
    private var musicReady = false
    private var seeking = false
    private var seekTarget = 0L
    private var seekSent = 0L
    private var seekDoneAt = 0L
    private var appliedSpeed = 1f
    private var errors = 0
    private var picturesLoaded = false
    private var textWaiting = false
    private val ticker = Handler(Looper.getMainLooper())
    private var poll: Runnable? = null

    private lateinit var texture: TextureView
    private lateinit var playIcon: TextView
    private lateinit var timeLabel: TextView
    private lateinit var trim: TrimBar
    private lateinit var panel: LinearLayout
    private lateinit var toolRow: LinearLayout

    private val accent by lazy { ContextCompat.getColor(this, R.color.fz_accent) }
    private val dim = Color.rgb(150, 152, 158)
    private val chipColor = Color.rgb(38, 39, 43)

    private val pickSound = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) importSound(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH)
        val read = path?.let { runCatching { VideoInfo.read(it) }.getOrNull() }
        if (path == null || read == null) {
            Toast.makeText(this, R.string.ve_open_failed, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        source = File(path)
        info = read
        endMs = info.durationMs
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // picked sounds of earlier sessions
        cacheDir.listFiles()?.forEach {
            if (it.name.startsWith("ve-sound-") && System.currentTimeMillis() - it.lastModified() > 86_400_000L) it.delete()
        }
        buildScreen()
        showTool(Tool.CUT)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
    }

    override fun onPause() {
        super.onPause()
        pause()
    }

    override fun onDestroy() {
        ticker.removeCallbacksAndMessages(null)
        pause()
        releaseVideoPlayer()
        releaseMusic()
        // the preview is released when Android takes the surface away (it may still be drawing here)
        super.onDestroy()
    }

    private fun goBack() {
        if (!changed) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.ve_discard)
            .setPositiveButton(R.string.ve_discard_ok) { _, _ -> finish() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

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

    private fun label(text: CharSequence, size: Float = 13f, textColor: Int = Color.WHITE): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(textColor)
        gravity = Gravity.CENTER
    }

    private fun rounded(fillColor: Int): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = dp(18).toFloat()
    }

    private fun chip(text: CharSequence, selected: Boolean, action: () -> Unit): TextView = label(text).apply {
        background = rounded(if (selected) accent else chipColor)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        setOnClickListener { action() }
    }

    private fun chips(vararg items: TextView) {
        val content = row()
        items.forEach { content.addView(it) }
        panel.addView(scrolling(content))
    }

    private fun slider(title: Int, low: Int, high: Int, start: Int, unit: String, onChange: (Int) -> Unit) {
        val line = row()
        line.setPadding(dp(16), dp(2), dp(12), dp(2))
        val name = label(getString(title), 12f, dim)
        name.gravity = Gravity.START
        name.maxLines = 1
        line.addView(name, LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT))
        val value = label("$start$unit", 12f)
        val bar = SeekBar(this)
        bar.max = high - low
        bar.progress = start - low
        bar.progressTintList = ColorStateList.valueOf(accent)
        bar.thumbTintList = ColorStateList.valueOf(accent)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                value.text = "${progress + low}$unit"
                if (fromUser) {
                    changed = true
                    onChange(progress + low)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        line.addView(bar, LinearLayout.LayoutParams(0, dp(40), 1f))
        line.addView(value, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(line)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val top = row()
        val close = ImageView(this).apply {
            setImageResource(R.drawable.ic_pe_close)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            contentDescription = getString(R.string.cancel)
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener { goBack() }
        }
        top.addView(close, LinearLayout.LayoutParams(dp(52), dp(52)))
        top.addView(label(getString(R.string.ve_title), 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(chip(getString(R.string.ve_export), true) { askExport() })
        top.setPadding(0, 0, dp(8), 0)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        val stage = FrameLayout(this)
        texture = TextureView(this)
        stage.addView(texture, FrameLayout.LayoutParams(-1, -1))
        playIcon = label("▶", 24f)
        playIcon.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(130, 0, 0, 0))
        }
        stage.addView(playIcon, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))
        texture.surfaceTextureListener = surfaceListener
        // a tap plays or pauses; in the text tool a drag moves the text
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var dragged = false
        texture.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    dragged = false
                }
                MotionEvent.ACTION_MOVE -> if (tool == Tool.TEXT && selectedText >= 0) {
                    if (dragged || hypot(event.x - downX, event.y - downY) > slop) {
                        dragged = true
                        moveText(event.x, event.y)
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragged) {
                    if (playing) pause() else play()
                }
            }
            true
        }
        playIcon.setOnClickListener { play() }

        timeLabel = label("", 12f, dim)
        timeLabel.setPadding(0, dp(4), 0, dp(4))
        // full width: new text 10 times a second must not lay out the whole screen again
        root.addView(timeLabel, LinearLayout.LayoutParams(-1, -2))
        trim = TrimBar(this, accent)
        trim.duration = info.durationMs
        trim.end = info.durationMs
        trim.onRange = { moved ->
            changed = true
            startMs = trim.start
            endMs = trim.end
            pause()
            seek(moved)
            updateTime()
        }
        trim.onSeek = {
            pause()
            seek(it)
            updateTime()
        }
        root.addView(trim, LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(dp(10), 0, dp(10), dp(4)) })

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(108)
            gravity = Gravity.CENTER
        }
        root.addView(panel, LinearLayout.LayoutParams(-1, -2))
        toolRow = row()
        root.addView(scrolling(toolRow))
        setContentView(root)
        updateTime()
    }

    private fun showTool(t: Tool) {
        tool = t
        toolRow.removeAllViews()
        for (item in Tool.values()) {
            val tint = if (item == t) accent else Color.WHITE
            val button = label(getString(item.title), 11f, tint)
            val icon = ContextCompat.getDrawable(this, item.icon)!!.mutate()
            icon.setTint(tint)
            icon.setBounds(0, 0, dp(24), dp(24))
            button.setCompoundDrawables(null, icon, null, null)
            button.compoundDrawablePadding = dp(4)
            button.maxLines = 1
            button.minWidth = dp(68)
            button.setPadding(dp(6), dp(8), dp(6), dp(8))
            button.setOnClickListener {
                val x = (toolRow.parent as HorizontalScrollView).scrollX
                showTool(item)
                (toolRow.parent as HorizontalScrollView).post { (toolRow.parent as HorizontalScrollView).scrollX = x }
            }
            toolRow.addView(button)
        }
        showPanel()
    }

    private fun showPanel() {
        panel.removeAllViews()
        when (tool) {
            Tool.CUT -> chips(
                chip(getString(R.string.ve_keep), !removeSelection) { setRemove(false) },
                chip(getString(R.string.ve_remove), removeSelection) { setRemove(true) },
                chip(getString(R.string.pe_reset), false) {
                    startMs = 0
                    endMs = info.durationMs
                    trim.start = 0
                    trim.end = info.durationMs
                    setRemove(false)
                }
            )
            Tool.SPEED -> {
                val values = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)
                val items = values.map { v ->
                    chip(v.toString().removeSuffix(".0") + "x", v == speed) {
                        speed = v
                        changed = true
                        if (playing) {
                            pause()
                            play()
                        }
                        updateTime()
                        showPanel()
                    }
                }
                chips(*items.toTypedArray())
                if (needsFast()) panel.addView(label(getString(R.string.ve_fast_hint), 11f, dim))
            }
            Tool.VOLUME -> {
                slider(R.string.ve_volume, 0, 200, volume, "%") {
                    volume = it
                    applyVolume()
                }
                chips(chip(getString(R.string.ve_mute), volume == 0) {
                    volume = if (volume == 0) 100 else 0
                    changed = true
                    applyVolume()
                    showPanel()
                })
            }
            Tool.REVERSE -> {
                chips(chip(getString(if (reverse) R.string.ve_reverse_on else R.string.ve_reverse_off), reverse) {
                    reverse = !reverse
                    changed = true
                    showPanel()
                })
                panel.addView(label(getString(R.string.ve_reverse_hint), 11f, dim))
            }
            Tool.EXTRACT -> {
                panel.addView(label(getString(R.string.ve_extract_hint), 11f, dim))
                chips(chip(getString(R.string.ve_save_audio), true) { save(source.nameWithoutExtension + "_audio", "m4a", 1920) })
            }
            Tool.SOUND -> soundPanel()
            Tool.TEXT -> textPanel()
            Tool.RATIO -> {
                val names = listOf(getString(R.string.pe_ratio_original), "16:9", "9:16", "1:1", "4:5", "4:3")
                val items = Ratio.values().mapIndexed { i, r ->
                    chip(names[i], r == ratio) {
                        ratio = r
                        changed = true
                        updateShape()
                        showPanel()
                    }
                }
                chips(*items.toTypedArray())
                chips(
                    chip(getString(R.string.ve_fill), fill) { setFill(true) },
                    chip(getString(R.string.ve_fit), !fill) { setFill(false) }
                )
            }
            Tool.ADJUST -> adjustPanel(Adjust.BRIGHTNESS)
            Tool.FILTERS -> filterPanel()
        }
    }

    private fun setRemove(value: Boolean) {
        pause() // the fast preview has its own copy of the kept parts
        removeSelection = value
        changed = true
        trim.removeMode = value
        trim.invalidate()
        updateTime()
        showPanel()
    }

    private fun setFill(value: Boolean) {
        fill = value
        changed = true
        updateShape()
        showPanel()
    }

    private fun adjustPanel(active: Adjust) {
        panel.removeAllViews()
        val names = listOf(
            R.string.pe_brightness, R.string.pe_contrast, R.string.pe_saturation, R.string.pe_exposure,
            R.string.pe_highlights, R.string.pe_shadows, R.string.pe_warmth, R.string.pe_tint,
            R.string.pe_sharpen, R.string.pe_fade, R.string.pe_vignette
        )
        slider(names[active.ordinal], active.min, 100, color[active], "") {
            color = color.with(active, it)
            preview?.setColor(color)
        }
        val items = Adjust.values().map { a -> chip(getString(names[a.ordinal]), a == active) { adjustPanel(a) } }
        val reset = chip(getString(R.string.pe_reset), false) {
            color = ColorParams().with(color.filter, color.strength)
            changed = true
            preview?.setColor(color)
            adjustPanel(Adjust.BRIGHTNESS)
        }
        chips(*(items + reset).toTypedArray())
    }

    private fun filterPanel() {
        val names = listOf(
            R.string.pe_f_none, R.string.pe_f_vivid, R.string.pe_f_chrome, R.string.pe_f_warm, R.string.pe_f_cool,
            R.string.pe_f_mono, R.string.pe_f_noir, R.string.pe_f_sepia, R.string.pe_f_vintage, R.string.pe_f_faded,
            R.string.pe_f_drama, R.string.pe_f_teal_orange, R.string.pe_f_invert
        )
        slider(R.string.pe_strength, 0, 100, color.strength, "") {
            color = color.with(color.filter, it)
            preview?.setColor(color)
        }
        val views = ArrayList<TextView>()
        Filter.values().forEachIndexed { i, filter ->
            views.add(chip(getString(names[i]), filter == color.filter) {
                color = color.with(filter, 100)
                changed = true
                preview?.setColor(color)
                views.forEachIndexed { j, v -> v.background = rounded(if (i == j) accent else chipColor) }
                (panel.getChildAt(0) as LinearLayout).let { line -> (line.getChildAt(1) as SeekBar).progress = 100 }
            })
        }
        chips(*views.toTypedArray())
    }

    private fun soundPanel() {
        val choose = chip(getString(R.string.ve_choose_audio), sound == null) { pickSound.launch("audio/*") }
        if (sound == null) {
            chips(choose)
            return
        }
        panel.addView(label(soundName, 12f, dim).apply { maxLines = 1 })
        slider(R.string.ve_music, 0, 200, soundVolume, "%") {
            soundVolume = it
            applyVolume()
        }
        chips(
            choose,
            chip(getString(R.string.ve_loop), soundLoop) {
                soundLoop = !soundLoop
                changed = true
                if (musicReady) music?.isLooping = soundLoop
                showPanel()
            },
            chip(getString(R.string.ve_remove_sound), false) {
                sound = null
                changed = true
                releaseMusic()
                showPanel()
            }
        )
    }

    private fun importSound(uri: Uri) {
        var name = "audio"
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0) ?: name
            }
        }
        // a private copy, so the export can still read it after this screen is closed
        val copy = File(cacheDir, "ve-sound-" + System.currentTimeMillis())
        thread {
            val ok = runCatching {
                contentResolver.openInputStream(uri)!!.use { input -> copy.outputStream().use { input.copyTo(it) } }
            }.isSuccess
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (ok) {
                    sound = copy
                    soundName = name
                    changed = true
                    prepareMusic()
                    if (tool == Tool.SOUND) showPanel()
                } else {
                    Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ---------------------------------------------------------------- text

    private fun textPanel() {
        val items = arrayListOf(chip(getString(R.string.ve_add_text), false) { askText(-1) })
        texts.forEachIndexed { i, t ->
            items.add(chip(t.text.replace('\n', ' ').take(12), i == selectedText) {
                selectedText = i
                showPanel()
            })
        }
        chips(*items.toTypedArray())
        val current = texts.getOrNull(selectedText) ?: return
        val colors = intArrayOf(
            Color.WHITE, Color.BLACK, Color.rgb(229, 30, 55), Color.rgb(255, 204, 0), Color.rgb(52, 199, 89),
            Color.rgb(0, 190, 210), Color.rgb(47, 98, 217), Color.rgb(175, 82, 222)
        )
        val dots = row()
        for (c in colors) {
            val dot = View(this)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c)
                setStroke(dp(if (c == current.color) 3 else 1), if (c == current.color) accent else Color.GRAY)
            }
            dot.setOnClickListener {
                changeText { it.copy(color = c) }
                showPanel()
            }
            dots.addView(dot, LinearLayout.LayoutParams(dp(30), dp(30)).apply { setMargins(dp(5), dp(4), dp(5), dp(4)) })
        }
        panel.addView(scrolling(dots))
        slider(R.string.pe_size, 3, 25, (current.size * 100).roundToInt(), "") { v -> changeText { it.copy(size = v / 100f) } }
        chips(
            chip(getString(R.string.ve_edit_text), false) { askText(selectedText) },
            chip(getString(R.string.ve_background_box), current.background) {
                changeText { it.copy(background = !it.background) }
                showPanel()
            },
            chip(getString(R.string.ve_delete), false) {
                texts.removeAt(selectedText)
                changed = true
                selectedText = texts.size - 1
                updateShape()
                showPanel()
            }
        )
        panel.addView(label(getString(R.string.ve_text_hint), 11f, dim))
    }

    private fun askText(index: Int) {
        val input = EditText(this)
        input.setText(texts.getOrNull(index)?.text ?: "")
        val box = FrameLayout(this)
        box.setPadding(dp(20), dp(10), dp(20), 0)
        box.addView(input)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ve_text)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    if (index in texts.indices) {
                        texts[index] = texts[index].copy(text = text)
                    } else {
                        texts.add(TextLayer(text))
                        selectedText = texts.size - 1
                    }
                    changed = true
                    updateShape()
                    showPanel()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun changeText(change: (TextLayer) -> TextLayer) {
        val t = texts.getOrNull(selectedText) ?: return
        texts[selectedText] = change(t)
        changed = true
        // drawing the text picture on every finger move is too much work: at most 20 a second
        if (!textWaiting) {
            textWaiting = true
            ticker.postDelayed({
                textWaiting = false
                updateShape()
            }, 50)
        }
    }

    /** Finger position on the preview to a place on the output picture. */
    private fun moveText(x: Float, y: Float) {
        val aspect = canvasAspect()
        var w = texture.width.toFloat()
        var h = w / aspect
        if (h > texture.height) {
            h = texture.height.toFloat()
            w = h * aspect
        }
        val tx = ((x - (texture.width - w) / 2f) / w).coerceIn(0f, 1f)
        val ty = ((y - (texture.height - h) / 2f) / h).coerceIn(0f, 1f)
        changeText { it.copy(x = tx, y = ty) }
    }

    // ---------------------------------------------------------------- preview

    private fun edit(maxSide: Int = 1920) = VideoEdit(
        startMs, endMs, removeSelection, speed, volume, reverse, sound, soundVolume, soundLoop,
        texts.toList(), ratio, fill, color, maxSide
    )

    private fun canvasAspect(): Float {
        val size = edit().canvas(info.shownWidth, info.shownHeight)
        return size.first.toFloat() / size.second
    }

    /** Ratio, crop and text. */
    private fun updateShape() {
        val size = edit(960).canvas(info.shownWidth, info.shownHeight)
        preview?.setShape(canvasAspect(), fill, TextArt.draw(texts, size.first, size.second))
    }

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            preview = Preview(surface, width, height, info.shownWidth, info.shownHeight) { normal, quick ->
                fastSurface = quick
                preparePlayer(normal)
            }
            preview?.setColor(color)
            updateShape()
        }

        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            preview?.resize(width, height)
        }

        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            releasePlayers()
            return false // Preview releases it after OpenGL is done with it
        }

        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
    }

    private fun preparePlayer(surface: Surface) {
        videoSurface = surface
        if (exporting) return // the export needs the video decoder; the preview comes back after it
        val p = MediaPlayer()
        player = p
        try {
            p.setDataSource(source.path)
            p.setSurface(surface)
            p.setOnPreparedListener {
                if (player !== it) return@setOnPreparedListener
                ready = true
                appliedSpeed = 1f
                applyVolume()
                // 1 and not 0: some phones show no picture for a seek to where they already are
                seek(max(1L, if (position > 0) position else startMs))
                prepareMusic()
                prepareVoice()
                loadPictures()
            }
            p.setOnSeekCompleteListener {
                if (player !== it) return@setOnSeekCompleteListener
                seeking = false
                seekDoneAt = System.currentTimeMillis()
                // the finger moved on while this seek was running: go to the newest place
                if (seekTarget != seekSent) runSeek()
            }
            p.setOnCompletionListener {
                if (player === it && playing) {
                    seek(firstKept())
                    it.start()
                    syncMusic()
                }
            }
            p.setOnErrorListener { broken, what, extra ->
                android.util.Log.e("Filezy", "video editor player error $what $extra")
                if (player === broken) restartPlayer()
                true
            }
            p.prepareAsync()
        } catch (e: Exception) {
            Toast.makeText(this, R.string.ve_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun restartPlayer() {
        pause()
        releaseVideoPlayer()
        val surface = videoSurface
        if (++errors <= 2 && surface != null) preparePlayer(surface)
        else Toast.makeText(this, R.string.ve_open_failed, Toast.LENGTH_LONG).show()
    }

    private fun prepareMusic() {
        releaseMusic()
        val file = sound ?: return
        val m = MediaPlayer()
        music = m
        try {
            m.setDataSource(file.path)
            m.setOnPreparedListener {
                if (music !== it) return@setOnPreparedListener
                musicReady = true
                it.isLooping = soundLoop
                applyVolume()
                if (playing) syncMusic()
            }
            m.setOnErrorListener { _, _, _ -> true }
            m.prepareAsync()
        } catch (e: Exception) {
            releaseMusic()
            Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** A second player without a screen: it plays only the sound, at any speed. */
    private fun prepareVoice() {
        releaseVoice()
        val m = MediaPlayer()
        voice = m
        try {
            m.setDataSource(source.path)
            m.setOnPreparedListener {
                if (voice !== it) return@setOnPreparedListener
                voiceReady = true
                applyVolume()
                if (fast != null) syncVoice(position)
            }
            m.setOnErrorListener { _, _, _ -> true }
            m.prepareAsync()
        } catch (e: Exception) {
            releaseVoice()
        }
    }

    private fun releaseVoice() {
        voiceReady = false
        voice?.release()
        voice = null
    }

    /** Puts the sound at source time [ms] and plays it at the chosen speed. */
    private fun syncVoice(ms: Long) {
        val m = voice ?: return
        if (!voiceReady) return
        voiceSynced = System.currentTimeMillis()
        runCatching {
            m.seekTo(ms, MediaPlayer.SEEK_CLOSEST)
            m.start()
            if (m.playbackParams.speed != speed) m.playbackParams = PlaybackParams().setSpeed(speed)
        }
    }

    private fun releaseMusic() {
        musicReady = false
        music?.release()
        music = null
    }

    private fun releaseVideoPlayer() {
        ready = false
        seeking = false
        runCatching { enhancer?.release() }
        enhancer = null
        player?.release()
        player = null
        releaseVoice()
    }

    private fun releasePlayers() {
        pause()
        releaseVideoPlayer()
        releaseMusic()
        videoSurface = null
        fastSurface = null
        preview?.release()
        preview = null
    }

    private fun applyVolume() {
        val v = volume / 100f
        player?.setVolume(min(v, 1f), min(v, 1f))
        val m = min(soundVolume / 100f, 1f)
        music?.setVolume(m, m)
        voice?.setVolume(min(v, 1f), min(v, 1f))
        val id = player?.audioSessionId ?: return
        // above 100 % the player needs an effect
        runCatching {
            if (v > 1f) {
                val e = enhancer ?: LoudnessEnhancer(id).also { enhancer = it }
                e.setTargetGain((2000 * log10(v)).toInt())
                e.setEnabled(true)
            } else {
                enhancer?.setEnabled(false)
            }
        }
    }

    /** The first moment that stays in the video. */
    private fun firstKept(): Long = when {
        !removeSelection -> startMs
        startMs > 50 -> 0L
        else -> endMs
    }

    /** Speeds that MediaPlayer cannot show smoothly: the picture just stops. */
    private fun needsFast(): Boolean = !fastBroken && (speed > 2f || speed * info.fps > 130 ||
        (speed > 1.25f && info.width * info.height > 3_000_000))

    private fun play() {
        val p = player ?: return
        if (!ready || playing) return
        val ranges = edit().ranges(info.durationMs)
        if (ranges.isEmpty()) {
            Toast.makeText(this, R.string.ve_nothing, Toast.LENGTH_SHORT).show()
            return
        }
        val outside = if (removeSelection) position in startMs until endMs else position < startMs || position >= endMs - 50
        if (outside || position >= info.durationMs - 50) {
            seek(if (removeSelection && position < info.durationMs - 50 && endMs < info.durationMs - 50) endMs else firstKept())
        }
        playing = true
        playIcon.visibility = View.GONE
        val quick = fastSurface
        if (needsFast() && quick != null) {
            // the music starts with the first picture
            fast = FastPlayer(
                source.path, quick, info.rotation, speed, info.fps, ranges, position * 1000, ::onFastFrame, ::onFastError
            )
            return
        }
        // without the fast preview MediaPlayer stays at a speed it can show
        val wanted = if (fastBroken) min(speed, 2f) else speed
        runCatching {
            p.start()
            // changing the speed makes the player buffer again, so only when it really changes
            if (wanted != appliedSpeed) {
                p.playbackParams = PlaybackParams().setSpeed(wanted)
                appliedSpeed = wanted
            }
        }
        syncMusic()
        ticker.removeCallbacks(tick)
        ticker.post(tick)
    }

    private fun onFastFrame(from: FastPlayer, ms: Long, jumped: Boolean) {
        if (fast !== from) return
        position = ms
        trim.position = ms
        if (jumped) {
            syncVoice(ms)
            syncMusic()
        } else if (voiceReady && System.currentTimeMillis() - voiceSynced > 1500) {
            // pull the sound back only when it is clearly away from the picture: every pull is heard
            val apart = runCatching { abs((voice?.currentPosition ?: 0) - ms) }.getOrDefault(0L)
            if (apart > 1500) syncVoice(ms)
        }
        if (System.currentTimeMillis() - fastShown > 100) {
            fastShown = System.currentTimeMillis()
            updateTime()
        }
    }

    private fun onFastError(from: FastPlayer) {
        if (fast !== from) return
        pause()
        fastBroken = true
        Toast.makeText(this, R.string.ve_fast_failed, Toast.LENGTH_LONG).show()
        if (tool == Tool.SPEED) showPanel()
        play()
    }

    private fun pause() {
        playing = false
        ticker.removeCallbacks(tick)
        val quick = fast
        fast = null
        quick?.stop()
        // pause() on a player that is not playing puts it into its error state: ask first
        runCatching { player?.let { if (ready && it.isPlaying) it.pause() } }
        runCatching { music?.let { if (musicReady && it.isPlaying) it.pause() } }
        runCatching { voice?.let { if (voiceReady && it.isPlaying) it.pause() } }
        // the normal player shows the place where the fast one stopped
        if (quick != null) seek(position)
        if (::playIcon.isInitialized) playIcon.visibility = View.VISIBLE
    }

    private val tick: Runnable = object : Runnable {
        private var shown = 0L

        override fun run() {
            val p = player ?: return
            if (!playing) return
            // while a seek runs the player still reports the old place
            if (!seeking && System.currentTimeMillis() - seekDoneAt > 250) {
                position = p.currentPosition.toLong()
                if (removeSelection) {
                    if (position >= startMs && position < endMs - 100) {
                        seek(if (endMs >= info.durationMs - 50) firstKept() else endMs)
                        syncMusic()
                    }
                } else if (position >= endMs || position < startMs - 500) {
                    seek(startMs)
                    syncMusic()
                }
                trim.position = position
                if (System.currentTimeMillis() - shown > 100) {
                    shown = System.currentTimeMillis()
                    updateTime()
                }
            }
            ticker.postDelayed(this, 40)
        }
    }

    /** One seek at a time: places asked for in between are replaced by the newest one. */
    private fun seek(ms: Long) {
        position = ms
        trim.position = ms
        seekTarget = ms
        if (ready && !seeking) runSeek()
    }

    private fun runSeek() {
        val p = player ?: return
        seekSent = seekTarget
        seeking = true
        try {
            p.seekTo(seekSent, MediaPlayer.SEEK_CLOSEST)
        } catch (e: IllegalStateException) {
            seeking = false
        }
    }

    /** Where source time [ms] lands in the finished video. */
    private fun outputTime(ms: Long): Long {
        val kept = if (!removeSelection) ms - startMs else min(ms, startMs) + max(0L, ms - endMs)
        return (max(0L, kept) / speed).toLong()
    }

    private fun syncMusic() {
        val m = music ?: return
        if (!musicReady) return
        val length = m.duration
        if (length <= 0) return
        var at = outputTime(position)
        if (soundLoop) at %= length
        if (at >= length) {
            if (m.isPlaying) m.pause()
            return
        }
        m.seekTo(at.toInt())
        if (playing) m.start()
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d.%d".format(s / 60, s % 60, ms % 1000 / 100)
    }

    private fun updateTime() {
        val total = edit().ranges(info.durationMs).sumOf { (it[1] - it[0]) / 1000 }
        timeLabel.text = getString(R.string.ve_length, clock(position), clock(info.durationMs), clock((total / speed).toLong()))
    }

    private fun loadPictures() {
        if (picturesLoaded) return
        picturesLoaded = true
        val path = source.path
        val height = dp(52)
        val duration = info.durationMs
        val width = max(1, info.shownWidth * height / info.shownHeight)
        thread {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(path)
                for (i in 0 until 8) {
                    if (isDestroyed) break
                    val at = duration * 1000 * i / 8
                    // a full 4K frame is over 30 MB: ask for a small one where Android can do that
                    val frame: Bitmap? = if (Build.VERSION.SDK_INT >= 27) {
                        mmr.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, height)
                    } else {
                        mmr.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let {
                            Bitmap.createScaledBitmap(it, width, height, true)
                        }
                    }
                    val small = frame ?: continue
                    runOnUiThread {
                        trim.pictures.add(small)
                        trim.invalidate()
                    }
                }
            } catch (e: Throwable) {
                // the strip stays empty
            } finally {
                runCatching { mmr.release() }
            }
        }
    }

    // ---------------------------------------------------------------- export

    private fun askExport() {
        if (edit().ranges(info.durationMs).isEmpty()) {
            Toast.makeText(this, R.string.ve_nothing, Toast.LENGTH_SHORT).show()
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
        }
        val input = EditText(this)
        input.setSingleLine()
        input.setText(source.nameWithoutExtension + "_edit")
        box.addView(input)
        val sides = intArrayOf(1920, 1280, 854)
        val group = RadioGroup(this)
        group.orientation = LinearLayout.HORIZONTAL
        listOf("1080p", "720p", "480p").forEachIndexed { i, name ->
            val b = RadioButton(this)
            b.text = name
            b.id = i + 1
            group.addView(b)
        }
        group.check(1)
        box.addView(group)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ve_export)
            .setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = input.text.toString().trim().replace('/', '_').ifEmpty { "video_edit" }
                save(name, "mp4", sides[(group.checkedRadioButtonId - 1).coerceIn(0, 2)])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** "m4a" saves only the sound. The work goes to the job queue, so it goes on in the background. */
    private fun save(name: String, extension: String, maxSide: Int) {
        pause()
        // phones have few video decoders (often only one more for 4K): the preview gives its one to the export
        exporting = true
        releaseVideoPlayer()
        releaseMusic()
        val dir = source.parentFile?.takeIf { it.canWrite() }
            ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Filezy").apply { mkdirs() }
        var out = File(dir, "$name.$extension")
        var n = 2
        while (out.exists() || File(out.path + ".part").exists()) out = File(dir, "$name($n).$extension").also { n++ }
        val target = out
        val edit = edit(maxSide)
        val app = applicationContext
        val input = source
        val task = JobQueue.enqueue(this, target.name, "video") { job ->
            val exporter = Exporter(app, input, edit, job)
            exporter.export(target, extension == "m4a")
            exporter.reduced
        }
        showProgress(task, target)
    }

    private fun showProgress(task: JobQueue.Task, target: File) {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        bar.progressTintList = ColorStateList.valueOf(accent)
        val box = FrameLayout(this)
        box.setPadding(dp(24), dp(16), dp(24), 0)
        box.addView(bar)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ve_exporting)
            .setView(box)
            .setCancelable(false)
            .setPositiveButton(R.string.ve_background) { _, _ ->
                poll?.let { ticker.removeCallbacks(it) }
                finish()
            }
            .setNegativeButton(R.string.cancel) { _, _ -> task.job.cancelled = true }
            .show()
        val check = object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                bar.progress = max(0, task.percent)
                if (task.state < 2) {
                    ticker.postDelayed(this, 300)
                    return
                }
                dialog.dismiss()
                exporting = false
                if (player == null) videoSurface?.let { preparePlayer(it) }
                if (task.state == 2) {
                    changed = false
                    val message = if (task.result == true) R.string.ve_saved_small else R.string.ve_saved
                    Toast.makeText(
                        this@VideoEditorActivity, getString(message, target.absolutePath), Toast.LENGTH_LONG
                    ).show()
                } else if (task.state == 3) {
                    val error = task.error?.message ?: task.error?.javaClass?.simpleName ?: ""
                    MaterialAlertDialogBuilder(this@VideoEditorActivity)
                        .setTitle(R.string.failed)
                        .setMessage(error)
                        .setNeutralButton(R.string.ve_copy_error) { _, _ ->
                            getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Filezy export", error))
                        }
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
        poll = check
        ticker.post(check)
    }
}
