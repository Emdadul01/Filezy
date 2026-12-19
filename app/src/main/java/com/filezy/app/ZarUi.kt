package com.filezy.app

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.res.ResourcesCompat
import java.util.Locale

/** The "ZArchiver" interface style (Settings > Interface > Interface style). */
object ZarStyle {
    const val ID = 3

    fun dp(c: Context, v: Float): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()

    /** A color attribute of the current theme (the style's palette), or [def]. */
    fun color(ctx: Context, attr: Int, def: Int): Int {
        val tv = TypedValue()
        if (!ctx.theme.resolveAttribute(attr, tv, true)) return def
        return if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) tv.data else def
    }

    fun ripple(): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, ColorDrawable(Color.WHITE))
}

/** Sizes the way ZArchiver prints them: "570.00B", "125.06KB", "3.20MB". */
object ZarFormat {
    fun size(bytes: Long): String {
        val b = if (bytes < 0L) 0L else bytes
        return when {
            b < 1024L -> String.format(Locale.US, "%.2fB", b.toDouble())
            b < 1024L * 1024L -> String.format(Locale.US, "%.2fKB", b / 1024.0)
            b < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2fMB", b / 1048576.0)
            else -> String.format(Locale.US, "%.2fGB", b / 1073741824.0)
        }
    }
}

/**
 * ZArchiver's own icons (copied vector art). Folders get the same small white badge (Android, camera, download ...)
 * at the same place and size ZArchiver draws it: 40% of the icon, starting at 50% across and 40% down.
 */
object ZarIcons {

    fun fileRes(ext: String): Int = when (ext) {
        "apk" -> R.drawable.za_fsn_apk
        "apks", "xapk", "apkm" -> R.drawable.za_fsn_apks
        "zip", "jar", "zipx" -> R.drawable.za_fsn_archive_zip
        "7z" -> R.drawable.za_fsn_archive_7z
        "rar" -> R.drawable.za_fsn_archive_rar
        "tar", "gz", "tgz", "bz2", "tbz", "tbz2", "xz", "txz", "lz", "lzma", "zst", "cab", "arj", "cpio", "z", "lzh",
        "wim", "deb", "rpm" -> R.drawable.za_fsn_archive
        "iso", "nrg", "mdf", "cue", "img" -> R.drawable.za_fsn_cd_image
        "dex", "odex", "vdex" -> R.drawable.za_fsn_dex
        "so" -> R.drawable.za_fsn_lib
        "obb" -> R.drawable.za_fsn_obb
        "mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma", "amr", "mid", "midi", "m4b", "oga", "ape", "mka" ->
            R.drawable.za_fsn_audio
        "jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif", "tif", "tiff", "ico", "svg", "raw", "dng" ->
            R.drawable.za_fsn_picture
        "mp4", "mkv", "avi", "mov", "3gp", "webm", "flv", "wmv", "m4v", "mpg", "mpeg", "ts", "vob", "3g2" ->
            R.drawable.za_fsn_video
        "doc", "docx", "dot", "dotx", "rtf", "odt" -> R.drawable.za_fsn_word
        "xls", "xlsx", "xlsm", "ods", "csv" -> R.drawable.za_fsn_excel
        "ppt", "pptx", "pps", "ppsx", "odp" -> R.drawable.za_fsn_powerpoint
        "pdf" -> R.drawable.za_fsn_acrobat
        "txt", "log", "md", "ini", "conf", "cfg", "properties", "srt", "vtt", "lrc", "env", "list", "tsv", "rc", "prop",
        "gitignore", "text", "tex" -> R.drawable.za_fsn_text
        "html", "htm", "xhtml", "mht", "mhtml" -> R.drawable.za_fsn_web
        "xml", "json", "yml", "yaml", "js", "css", "java", "kt", "kts", "py", "c", "cpp", "h", "hpp", "php", "sql",
        "smali", "gradle", "toml", "sh", "bat", "lua", "rb", "go", "rs", "swift", "ps1", "cs", "dart", "vue", "jsx",
        "tsx", "pl", "r", "cmake", "mk" -> R.drawable.za_fsn_xml
        "epub", "mobi", "fb2", "azw", "azw3", "djvu", "cbz", "cbr" -> R.drawable.za_fsn_ebook
        "ttf", "otf", "woff", "woff2", "ttc" -> R.drawable.za_fsn_font
        "bak", "backup", "ab", "tib", "bkp" -> R.drawable.za_fsn_backup
        "nbt", "mcstructure" -> R.drawable.za_fsn_game_rom
        "rom", "nes", "smc", "sfc", "gba", "gbc", "gb", "n64", "z64", "nds", "3ds", "sms", "gen" -> R.drawable.za_fsn_game_rom
        "mtz", "theme", "hwt", "ftz" -> R.drawable.za_fsn_theme
        else -> R.drawable.za_fsn_unknown
    }

    private fun badgeRes(name: String): Int = when (name.lowercase(Locale.ROOT)) {
        "android" -> R.drawable.za_ic_android
        "dcim", "camera" -> R.drawable.za_ic_camera
        "download", "downloads" -> R.drawable.za_ic_download
        "documents", "document" -> R.drawable.za_ic_document
        "movies", "video", "videos" -> R.drawable.za_ic_video
        "music" -> R.drawable.za_ic_music
        "pictures", "images" -> R.drawable.za_ic_picture
        "alarms" -> R.drawable.za_ic_alarm
        "notifications" -> R.drawable.za_ic_notifications
        "podcasts" -> R.drawable.za_ic_podcast
        "ringtones" -> R.drawable.za_ic_ringtone
        "bluetooth" -> R.drawable.za_ic_bluetooth
        "fonts" -> R.drawable.za_ic_font
        "books", "ebooks" -> R.drawable.za_ic_book
        else -> 0
    }

    private fun load(ctx: Context, id: Int): Drawable =
        ResourcesCompat.getDrawable(ctx.resources, id, ctx.theme) ?: ColorDrawable(Color.TRANSPARENT)

    fun folder(ctx: Context, name: String): Drawable {
        val badge = badgeRes(name)
        return ZarIconDrawable(load(ctx, R.drawable.za_fsn_folder), if (badge == 0) null else load(ctx, badge))
    }

    fun file(ctx: Context, ext: String): Drawable = ZarIconDrawable(load(ctx, fileRes(ext)), null)

    fun up(ctx: Context): Drawable = ZarIconDrawable(load(ctx, R.drawable.za_fsn_up), null)
}

/** Has no size of its own, so an ImageView gives it its full area and the vector art is drawn sharp at any icon size. */
class ZarIconDrawable(private val base: Drawable, private val badge: Drawable?) : Drawable() {

    override fun draw(canvas: Canvas) {
        val b = bounds
        base.setBounds(b.left, b.top, b.right, b.bottom)
        base.draw(canvas)
        val s = badge ?: return
        val w = b.width()
        val h = b.height()
        val l = b.left + w / 2
        val t = b.top + (h / 2.5f).toInt()
        s.setBounds(l, t, l + (w * 0.4f).toInt(), t + (h * 0.4f).toInt())
        s.draw(canvas)
    }

    override fun setAlpha(alpha: Int) {
        base.alpha = alpha
        badge?.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        base.colorFilter = colorFilter
        badge?.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** The toggle buttons of ZArchiver's View / Sort menu: icon with a bar under it while switched on. */
class ZarToggle(ctx: Context, icon: Int, tint: Int, bar: Int) : AppCompatImageView(ctx) {

    private val paint = Paint().apply { color = bar }
    private val inset = ZarStyle.dp(ctx, 5f)

    var checked: Boolean = false
        set(v) {
            field = v
            invalidate()
        }

    init {
        setImageResource(icon)
        setColorFilter(tint)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val p = ZarStyle.dp(ctx, 8f)
        setPadding(p, p, p, p)
        isClickable = true
        isFocusable = true
        background = ZarStyle.ripple()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (checked) {
            canvas.drawRect(inset.toFloat(), (height - inset).toFloat(), (width - inset).toFloat(), height.toFloat(), paint)
        }
    }
}

/** The two pop-up menus of ZArchiver's top bar: the overflow list and the View / Sort grid. */
object ZarPopups {

    class Item(val id: Int, val icon: Int, val title: String, val arrow: Boolean = false)

    private fun topOffset(a: Activity): Int {
        val r = Rect()
        a.window.decorView.getWindowVisibleDisplayFrame(r)
        return r.top
    }

    private fun frame(a: Activity, content: View, width: Int): PopupWindow {
        val pw = PopupWindow(content, width, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        val bg = GradientDrawable()
        bg.setColor(ZarStyle.color(a, R.attr.zPopupBg, 0xFF2B3042.toInt()))
        bg.cornerRadius = ZarStyle.dp(a, 4f).toFloat()
        pw.setBackgroundDrawable(bg)
        pw.elevation = ZarStyle.dp(a, 8f).toFloat()
        pw.isOutsideTouchable = true
        return pw
    }

    /** Overflow menu: icon + text rows, 52dp high, 214dp wide, top right (over the top bar), like ZArchiver. */
    fun showMenu(a: Activity, items: List<Item>, onPick: (Item) -> Unit): PopupWindow {
        val fg = ZarStyle.color(a, R.attr.fzToolbarContent, Color.WHITE)
        val box = LinearLayout(a)
        box.orientation = LinearLayout.VERTICAL
        val pw = frame(a, box, ZarStyle.dp(a, 214f))
        for (item in items) {
            val row = LinearLayout(a)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = ZarStyle.ripple()
            row.isClickable = true
            row.isFocusable = true
            val icon = ImageView(a)
            icon.setImageResource(item.icon)
            icon.setColorFilter(fg)
            icon.layoutParams = LinearLayout.LayoutParams(ZarStyle.dp(a, 24f), ZarStyle.dp(a, 24f)).apply {
                marginStart = ZarStyle.dp(a, 10f)
            }
            val text = TextView(a)
            text.text = item.title
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            text.setTextColor(fg)
            text.maxLines = 1
            text.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = ZarStyle.dp(a, 10f)
            }
            row.addView(icon)
            row.addView(text)
            if (item.arrow) {
                val arrow = ImageView(a)
                arrow.setImageResource(R.drawable.za_arrow_right)
                arrow.setColorFilter(fg)
                arrow.layoutParams = LinearLayout.LayoutParams(ZarStyle.dp(a, 24f), ZarStyle.dp(a, 24f)).apply {
                    marginEnd = ZarStyle.dp(a, 8f)
                }
                row.addView(arrow)
            }
            row.setOnClickListener {
                pw.dismiss()
                onPick(item)
            }
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ZarStyle.dp(a, 52f)))
        }
        pw.showAtLocation(a.window.decorView, Gravity.TOP or Gravity.END, ZarStyle.dp(a, 4f), topOffset(a))
        return pw
    }

    /**
     * "View" (Detailed / Compact / Grid + Hidden) and "Sort" (Name / Size / Date / Type + Desc), a 5-column grid of
     * 52dp x 48dp toggles with 10sp labels under them. Changes apply at once; the pop-up stays open like ZArchiver's.
     */
    fun showViewSort(a: Activity, prefs: Prefs, onChange: () -> Unit): PopupWindow {
        val fg = ZarStyle.color(a, R.attr.fzToolbarContent, Color.WHITE)
        val bar = ZarStyle.color(a, R.attr.zPrimary, 0xFF858FB6.toInt())
        val grid = GridLayout(a)
        grid.columnCount = 5
        val pad = ZarStyle.dp(a, 8f)
        grid.setPadding(pad, pad, pad, pad)
        val cell = ZarStyle.dp(a, 52f)

        fun header(text: String, top: Int) {
            val t = TextView(a)
            t.text = text
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            t.setTextColor(fg)
            t.setPadding(ZarStyle.dp(a, 4f), top, 0, ZarStyle.dp(a, 2f))
            grid.addView(t, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 5)))
        }

        fun label(text: String) {
            val t = TextView(a)
            t.text = text
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            t.setTextColor(fg)
            t.gravity = Gravity.CENTER
            t.maxLines = 1
            t.setPadding(0, ZarStyle.dp(a, 2f), 0, ZarStyle.dp(a, 8f))
            grid.addView(t, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED)).apply {
                width = cell
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            })
        }

        fun gap() {
            grid.addView(View(a), GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED)).apply {
                width = cell
                height = 0
            })
        }

        fun toggle(icon: Int, on: Boolean, click: (ZarToggle) -> Unit): ZarToggle {
            val t = ZarToggle(a, icon, fg, bar)
            t.checked = on
            t.setOnClickListener { click(t) }
            grid.addView(t, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED)).apply {
                width = cell
                height = ZarStyle.dp(a, 48f)
            })
            return t
        }

        header(a.getString(R.string.zar_view), 0)
        val modes = ArrayList<ZarToggle>()
        val modeIcons = intArrayOf(R.drawable.za_l_view_list_detail, R.drawable.za_l_view_list, R.drawable.za_l_view_grid)
        for (i in 0..2) {
            modes.add(toggle(modeIcons[i], prefs.listMode == i) {
                prefs.listMode = i
                modes.forEachIndexed { k, m -> m.checked = k == i }
                onChange()
            })
        }
        gap()
        toggle(R.drawable.za_l_show_hidden, prefs.showHidden) {
            prefs.showHidden = !prefs.showHidden
            it.checked = prefs.showHidden
            onChange()
        }
        label(a.getString(R.string.zar_detailed))
        label(a.getString(R.string.zar_compact))
        label(a.getString(R.string.zar_grid))
        gap()
        label(a.getString(R.string.zar_hidden))

        header(a.getString(R.string.zar_sort), ZarStyle.dp(a, 8f))
        val sorts = ArrayList<ZarToggle>()
        val sortIcons = intArrayOf(
            R.drawable.za_l_sort_by_name, R.drawable.za_l_sort_by_size, R.drawable.za_l_sort_by_date, R.drawable.za_l_sort_by_type
        )
        for (i in 0..3) {
            sorts.add(toggle(sortIcons[i], prefs.sortMode == i) {
                prefs.sortMode = i
                sorts.forEachIndexed { k, m -> m.checked = k == i }
                onChange()
            })
        }
        toggle(R.drawable.za_l_sort_desc, prefs.sortDesc) {
            prefs.sortDesc = !prefs.sortDesc
            it.checked = prefs.sortDesc
            onChange()
        }
        label(a.getString(R.string.zar_name))
        label(a.getString(R.string.zar_size))
        label(a.getString(R.string.zar_date))
        label(a.getString(R.string.zar_type))
        label(a.getString(R.string.zar_desc))

        val pw = frame(a, grid, ViewGroup.LayoutParams.WRAP_CONTENT)
        pw.showAtLocation(a.window.decorView, Gravity.TOP or Gravity.END, 0, topOffset(a))
        return pw
    }
}
