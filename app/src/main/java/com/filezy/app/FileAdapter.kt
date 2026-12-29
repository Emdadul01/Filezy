package com.filezy.app

import android.graphics.Color
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.format.Formatter
import android.util.LruCache
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/**
 * Number of items inside folders, loaded in the background. Listing a folder just to print "12 items" under its
 * name used to happen on the UI thread for every row that was bound, which made scrolling stutter.
 */
object DirCounts {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }.apply { isDaemon = true; name = "dir-counts" }
    }
    private val main = Handler(Looper.getMainLooper())
    private val cache = LruCache<String, Int>(4000)

    private fun key(e: FileEntry) = e.path + "\u0000" + e.modified

    /** Cached count, or null when it is not known yet. */
    fun peek(e: FileEntry): Int? = cache.get(key(e))

    /** Loads the count (unless [wanted] turns false before the work starts) and calls [done] on the UI thread. */
    fun request(e: FileEntry, wanted: () -> Boolean, done: (Int) -> Unit) {
        val k = key(e)
        executor.execute {
            if (!wanted()) return@execute
            val n = cache.get(k) ?: (File(e.path).list()?.size ?: -1).also { cache.put(k, it) }
            main.post { done(n) }
        }
    }
}

class FileAdapter(
    private val prefs: Prefs,
    private val onClick: (FileEntry) -> Unit,
    private val onLongClick: (FileEntry) -> Unit,
    private val onIconClick: (FileEntry) -> Unit,
    private val onIconLongClick: (FileEntry) -> Unit,
    /** Narrow rows for the dual-pane screen: icon tile, name, then "size  yy-MM-dd HH:mm" below. */
    private val paneStyle: Boolean = false,
    /** When set, list rows get a "more" button that calls this. */
    private val onMore: ((FileEntry) -> Unit)? = null
) : RecyclerView.Adapter<FileAdapter.VH>() {

    /** The preferences that affect rows, read once instead of once per bound row. */
    private data class Snap(
        val listMode: Int,
        val itemSize: Int,
        val fontSize: Int,
        val showSize: Boolean,
        val showDate: Boolean,
        val showTime: Boolean
    )

    private fun snapshot() = Snap(prefs.listMode, prefs.itemSize, prefs.fontSize, prefs.showSize, prefs.showDate, prefs.showTime)

    private var snap = snapshot()
    private var items: List<FileEntry> = emptyList()
    private var showPath = false
    private val selected = LinkedHashSet<String>()
    private val dateOnly = DateFormat.getDateInstance(DateFormat.SHORT)
    private val timeOnly = DateFormat.getTimeInstance(DateFormat.SHORT)
    private val paneDate = java.text.SimpleDateFormat("yy-MM-dd HH:mm", java.util.Locale.US)
    private val dateCache = HashMap<Long, String>()
    private val sizeCache = HashMap<Long, String>()

    val selectedCount: Int get() = selected.size

    /** Folders are shown as two-column tiles above the files (the homepage list, detailed mode). */
    var tileFolders = false
    private var firstFolder = -1
    private var firstFile = -1

    private val tiles: Boolean get() = tileFolders && !showPath && snap.listMode == 0

    /** The section title that goes above this position ("Folders" / "Files"), or 0. */
    fun headerAt(position: Int, columns: Int): Int = when {
        !tiles || firstFolder < 0 -> 0
        position >= firstFolder && position < firstFolder + columns && items.getOrNull(position)?.isDir == true -> R.string.section_folders
        position == firstFile -> R.string.section_files
        else -> 0
    }

    init {
        setHasStableIds(false)
    }

    /** Folder-picking mode: files are shown dimmed, only folders can be opened. */
    var pickMode = false
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    /** Folder that is highlighted while something is dragged over it. */
    var highlightPath: String? = null
        set(value) {
            if (field == value) return
            val old = field
            field = value
            for (p in listOf(old, value)) {
                if (p == null) continue
                val i = items.indexOfFirst { it.path == p }
                if (i >= 0) notifyItemChanged(i, PAYLOAD_BACKGROUND)
            }
        }

    fun entryAt(position: Int): FileEntry? = items.getOrNull(position)

    fun isSelected(e: FileEntry): Boolean = e.path in selected

    fun selectedEntries(): List<FileEntry> = items.filter { it.path in selected }

    /** Re-reads the display preferences; rebinds everything only when one of them changed. */
    fun refreshPrefs() {
        val n = snapshot()
        if (n != snap) {
            snap = n
            dateCache.clear()
            sizeCache.clear()
            notifyDataSetChanged()
        }
    }

    fun submit(list: List<FileEntry>, showPath: Boolean) {
        snap = snapshot()
        if (dateCache.size > 6000) dateCache.clear()
        if (sizeCache.size > 6000) sizeCache.clear()
        items = list
        this.showPath = showPath
        firstFolder = list.indexOfFirst { it.isDir && !it.isUp }
        firstFile = list.indexOfFirst { !it.isDir }
        selected.clear()
        notifyDataSetChanged()
    }

    fun toggle(e: FileEntry) {
        if (!selected.remove(e.path)) selected.add(e.path)
        val index = items.indexOfFirst { it.path == e.path }
        if (index >= 0) notifyItemChanged(index, PAYLOAD_SELECTION)
    }

    fun selectAll() {
        items.forEach { if (!it.isUp) selected.add(it.path) }
        notifyItemRangeChanged(0, items.size, PAYLOAD_SELECTION)
    }

    fun clearSelection() {
        if (selected.isEmpty()) return
        selected.clear()
        notifyItemRangeChanged(0, items.size, PAYLOAD_SELECTION)
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.icon)
        val name: TextView = view.findViewById(R.id.name)
        val info: TextView? = view.findViewById(R.id.info)
        val date: TextView? = view.findViewById(R.id.date)
        val infoRow: View? = view.findViewById(R.id.infoRow)
        val more: View? = view.findViewById(R.id.more)

        /** Inner card of a row or tile; it carries the selected / drag-over look. */
        val card: View? = view.findViewById(R.id.card)

        // what is currently applied, so unchanged things are not set (and re-measured) again
        var boundPath: String? = null
        var appliedIconPx = -1
        var appliedTextSp = -1f
        var leftText = ""
        var nameText: CharSequence? = null
    }

    override fun getItemViewType(position: Int): Int {
        if (snap.listMode == 2) return TYPE_GRID
        if (paneStyle) return TYPE_PANE
        val e = items[position]
        return if (tiles && e.isDir && !e.isUp) TYPE_FOLDER else TYPE_ROW
    }

    private fun entryOf(h: VH): FileEntry? {
        val p = h.bindingAdapterPosition
        return if (p == RecyclerView.NO_POSITION) null else items.getOrNull(p)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = when (viewType) {
            TYPE_GRID -> R.layout.item_file_grid
            TYPE_PANE -> R.layout.item_file_pane
            TYPE_FOLDER -> R.layout.item_folder_tile
            else -> R.layout.item_file
        }
        val vh = VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))
        // thumbnails get the same rounded corners as the file tiles
        vh.icon.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.width * 0.27f)
            }
        }
        vh.icon.clipToOutline = true
        if (onMore != null) {
            vh.more?.setOnClickListener { entryOf(vh)?.let { e -> onMore.invoke(e) } }
        }
        // listeners are created once per row view, not on every bind
        vh.itemView.setOnClickListener { entryOf(vh)?.let(onClick) }
        vh.itemView.setOnLongClickListener {
            entryOf(vh)?.let(onLongClick)
            true
        }
        vh.icon.setOnClickListener { entryOf(vh)?.let(onIconClick) }
        vh.icon.setOnLongClickListener {
            entryOf(vh)?.let(onIconLongClick)
            true
        }
        return vh
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty()) {
            val e = items.getOrNull(position) ?: return
            var icon = false
            var background = false
            for (p in payloads) {
                when (p) {
                    PAYLOAD_SELECTION -> {
                        icon = true
                        background = true
                    }
                    PAYLOAD_BACKGROUND -> background = true
                    else -> {
                        super.onBindViewHolder(holder, position, payloads)
                        return
                    }
                }
            }
            if (icon) bindIcon(holder, e)
            if (background) bindBackground(holder, e)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        val ctx = holder.itemView.context
        val density = ctx.resources.displayMetrics.density
        val s = snap
        val grid = s.listMode == 2
        val compact = s.listMode == 1

        val folderTile = holder.itemViewType == TYPE_FOLDER
        val iconDp = if (folderTile) {
            32
        } else if (paneStyle && !grid) {
            when (s.itemSize) {
                0 -> 34
                2 -> 48
                else -> 40
            }
        } else if (grid) {
            when (s.itemSize) {
                0 -> 48
                2 -> 80
                else -> 64
            }
        } else {
            when (s.itemSize) {
                0 -> 36
                2 -> 52
                else -> 44
            }
        }
        val iconPx = (iconDp * density).toInt()
        if (holder.appliedIconPx != iconPx) {
            val lp = holder.icon.layoutParams
            lp.width = iconPx
            lp.height = iconPx
            holder.icon.layoutParams = lp
            holder.appliedIconPx = iconPx
        }

        val textSp = when (s.fontSize) {
            0 -> 13f
            2 -> 17f
            3 -> 19f
            else -> 15f
        }
        val nameSp = if (grid) textSp - 3f else if (folderTile) textSp - 1f else textSp
        if (holder.appliedTextSp != nameSp) {
            holder.name.setTextSize(TypedValue.COMPLEX_UNIT_SP, nameSp)
            holder.appliedTextSp = nameSp
        }
        if (holder.nameText !== e.name) {
            holder.name.text = e.name
            holder.nameText = e.name
        }
        holder.boundPath = e.path

        // second line: "N items" / size on the left, date (and time) on the right
        var leftText = ""
        if (!grid && paneStyle) {
            if (e.isUp) {
                setVisible(holder.infoRow, View.GONE)
            } else {
                setVisible(holder.infoRow, View.VISIBLE)
                val left = StringBuilder()
                if (showPath) left.append(File(e.path).parent ?: "").append("  ")
                if (!e.isDir && s.showSize) left.append(sizeText(ctx, e.size)).append("  ")
                if (e.modified > 0L) left.append(paneDateText(e.modified))
                leftText = left.toString().trim()
                holder.info?.text = leftText
                holder.date?.text = ""
            }
        } else if (!grid) {
            // second line: "N items" for a folder, the size for a file (also in the compact list)
            if (e.isUp) {
                setVisible(holder.infoRow, View.GONE)
            } else {
                setVisible(holder.infoRow, View.VISIBLE)
                leftText = leftInfo(holder, e, if (compact) s.copy(showSize = true) else s)
                holder.info?.text = leftText
                holder.date?.text = if (compact || e.modified <= 0L) "" else dateText(e.modified, s)
            }
        }
        holder.leftText = leftText

        if (onMore != null) setVisible(holder.more, if (e.isUp || pickMode) View.GONE else View.VISIBLE)

        bindIcon(holder, e)
        bindBackground(holder, e)
    }

    private fun setVisible(v: View?, vis: Int) {
        if (v != null && v.visibility != vis) v.visibility = vis
    }

    private fun leftInfo(holder: VH, e: FileEntry, s: Snap): String {
        val ctx = holder.itemView.context
        val left = StringBuilder()
        if (showPath) left.append(File(e.path).parent ?: "")
        if (s.showSize) {
            val text = if (e.isDir) {
                val appName = PkgFolders.labelOf(e.path)
                var n = e.count
                if (appName == null && n < 0) {
                    val cached = DirCounts.peek(e)
                    if (cached != null) {
                        n = cached
                    } else {
                        val path = e.path
                        DirCounts.request(e, { holder.boundPath == path }) { count ->
                            if (holder.boundPath == path && PkgFolders.labelOf(path) == null && (count >= 0)) {
                                val sb = StringBuilder()
                                if (showPath) sb.append(File(path).parent ?: "")
                                if (sb.isNotEmpty()) sb.append("  |  ")
                                sb.append(if (count == 1) "1 item" else "$count items")
                                holder.leftText = sb.toString()
                                holder.info?.text = holder.leftText
                            }
                        }
                    }
                }
                when {
                    appName != null -> appName
                    n < 0 -> ""
                    n == 1 -> "1 item"
                    else -> "$n items"
                }
            } else {
                sizeText(ctx, e.size)
            }
            if (text.isNotEmpty()) {
                if (left.isNotEmpty()) left.append("  |  ")
                left.append(text)
            }
        }
        return left.toString()
    }

    private fun sizeText(ctx: android.content.Context, size: Long): String =
        sizeCache.getOrPut(size) { Formatter.formatShortFileSize(ctx, size) }

    private fun paneDateText(t: Long): String = dateCache.getOrPut(-t) { paneDate.format(Date(t)) }

    private fun dateText(t: Long, s: Snap): String = dateCache.getOrPut(t) {
        val d = Date(t)
        when {
            s.showDate && s.showTime -> dateOnly.format(d) + " " + timeOnly.format(d)
            s.showDate -> dateOnly.format(d)
            s.showTime -> timeOnly.format(d)
            else -> ""
        }
    }

    private fun bindIcon(holder: VH, e: FileEntry) {
        val icon = holder.icon
        val isSel = e.path in selected
        if (e.isUp) {
            FileIcons.clearGlide(icon)
            icon.tag = e.path
            icon.scaleType = ImageView.ScaleType.FIT_CENTER
            icon.clearColorFilter()
            icon.setImageResource(R.drawable.ic_folder_up)
        } else if (isSel) {
            FileIcons.clearGlide(icon)
            icon.tag = e.path
            icon.scaleType = ImageView.ScaleType.FIT_CENTER
            icon.clearColorFilter()
            icon.setImageResource(R.drawable.ic_check_tile)
        } else {
            FileIcons.bind(icon, e, prefs) { extra ->
                if (icon.tag == e.path) {
                    if (e.isDir) {
                        // app folder: the app name replaces the item count (the dual-pane rows keep their date after it)
                        holder.info?.text = if (paneStyle && holder.leftText.isNotEmpty()) extra + "  " + holder.leftText else extra
                        if (!paneStyle) holder.leftText = extra
                    } else {
                        holder.info?.text = holder.leftText + "  ·  " + extra
                    }
                }
            }
        }
    }

    private fun bindBackground(holder: VH, e: FileEntry) {
        val isSel = e.path in selected
        val card = holder.card
        if (card != null) {
            // the card's own drawable shows "selected" and "drag over"
            if (card.isActivated != isSel) card.isActivated = isSel
            val drop = e.path == highlightPath
            if (card.isSelected != drop) card.isSelected = drop
        } else {
            holder.itemView.setBackgroundColor(
                when {
                    e.path == highlightPath -> DROP_COLOR
                    isSel -> SELECTED_COLOR
                    else -> Color.TRANSPARENT
                }
            )
        }
        val a = if (pickMode && !e.isDir && !e.isUp) 0.4f else 1f
        if (holder.itemView.alpha != a) holder.itemView.alpha = a
    }

    companion object {
        const val TYPE_ROW = 0
        const val TYPE_GRID = 1
        const val TYPE_PANE = 2
        const val TYPE_FOLDER = 4
        private const val SELECTED_COLOR = 0x26E5480C
        private const val DROP_COLOR = 0x55F0AE2B
        private const val PAYLOAD_SELECTION = "sel"
        private const val PAYLOAD_BACKGROUND = "bg"
    }
}
