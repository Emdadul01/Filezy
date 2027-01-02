package com.filezy.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.floatingactionbutton.FloatingActionButton
import java.io.File
import java.util.Date
import java.util.concurrent.Executors

/**
 * File / photo / video picker.
 *
 * Other apps ("Upload", "Attach", "Choose file") open Android's "Open from" list; Filezy shows up there next to Drive,
 * Gallery and ZArchiver because this activity answers ACTION_GET_CONTENT. The person browses, taps the file(s) and the
 * chosen files go back to the calling app as content:// URIs (through the existing FileProvider).
 *
 *  - single choice (default): tap a file and it is returned at once
 *  - EXTRA_ALLOW_MULTIPLE: tap files to tick them, then press the round check button
 *  - the caller's mime type (image, video, application/pdf, EXTRA_MIME_TYPES) hides the files that do not fit
 */
class PickerActivity : AppCompatActivity() {

    companion object {
        /** Result extra with the file paths, filled in only when Filezy itself asked. */
        const val EXTRA_PATHS = "com.filezy.app.extra.PATHS"
    }

    private lateinit var prefs: Prefs
    private var dir: File = Environment.getExternalStorageDirectory()
    private var multiple = false
    private var accept: List<String> = emptyList()
    private val selected = LinkedHashSet<String>()
    private var items: List<FileEntry> = emptyList()
    private val scrollMemory = HashMap<String, Int>()
    private val io = Executors.newSingleThreadExecutor()
    private var generation = 0
    private var loadedOnce = false

    private lateinit var titleView: TextView
    private lateinit var pathView: TextView
    private lateinit var list: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var permBox: LinearLayout
    private lateinit var fab: FloatingActionButton
    private lateinit var adapter: RowAdapter
    private var selectColor = Color.argb(60, 85, 69, 200)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        selectColor = ColorUtils.setAlphaComponent(
            MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, Color.rgb(85, 69, 200)), 60
        )

        multiple = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        accept = readAccepted(intent)

        buildUi()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (Browse.canGoUp(this@PickerActivity, prefs, dir)) {
                    dir.parentFile?.let { go(it) }
                } else {
                    cancel()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (hasAccess()) {
            permBox.visibility = View.GONE
            if (!loadedOnce) go(dir)
        } else {
            permBox.visibility = View.VISIBLE
            list.visibility = View.GONE
            emptyView.visibility = View.GONE
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    // ------------------------------------------------------------------ what the caller wants

    private fun readAccepted(i: Intent): List<String> {
        val extras = i.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.filter { it.isNotBlank() }.orEmpty()
        val types = if (extras.isNotEmpty()) extras else listOfNotNull(i.type?.takeIf { it.isNotBlank() })
        return if (types.isEmpty() || types.any { it == "*/*" || it == "*" }) emptyList() else types
    }

    private fun accepts(name: String): Boolean {
        if (accept.isEmpty()) return true
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = (if (ext.isEmpty()) null else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext))
            ?: "application/octet-stream"
        return accept.any { p ->
            if (p.endsWith("/*")) mime.startsWith(p.dropLast(1), ignoreCase = true) else mime.equals(p, ignoreCase = true)
        }
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val bg = TypedValue().also { theme.resolveAttribute(android.R.attr.colorBackground, it, true) }.data
        val rippleRes = TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true) }.resourceId

        val root = FrameLayout(this).apply { setBackgroundColor(bg) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))

        // top bar: [X]  title / path (tap = switch storage)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(8), dp(4))
        }
        val close = ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            setBackgroundResource(rippleRes)
            contentDescription = getString(R.string.cancel)
            setOnClickListener { cancel() }
        }
        bar.addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, 0, 0)
            setOnClickListener { showStorageMenu(it) }
        }
        titleView = TextView(this).apply {
            textSize = 20f
            setTextColor(resolveColor(android.R.attr.textColorPrimary))
            maxLines = 1
        }
        pathView = TextView(this).apply {
            textSize = 13f
            setTextColor(resolveColor(android.R.attr.textColorSecondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
        }
        texts.addView(titleView)
        texts.addView(pathView)
        bar.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        column.addView(bar, LinearLayout.LayoutParams(-1, -2))

        // list
        adapter = RowAdapter()
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@PickerActivity)
            adapter = this@PickerActivity.adapter
            setHasFixedSize(true)
            clipToPadding = false
            setPadding(0, 0, 0, dp(88)) // room so the check button never covers the last row
        }
        column.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))

        emptyView = TextView(this).apply {
            text = getString(R.string.empty_folder)
            gravity = Gravity.CENTER
            setTextColor(resolveColor(android.R.attr.textColorSecondary))
            visibility = View.GONE
        }
        root.addView(emptyView, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(56) })

        // permission box
        permBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            visibility = View.GONE
        }
        permBox.addView(TextView(this).apply {
            text = getString(R.string.perm_message)
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(resolveColor(android.R.attr.textColorPrimary))
        })
        permBox.addView(Button(this).apply {
            text = getString(R.string.grant_access)
            setOnClickListener { requestAccess() }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
        root.addView(permBox, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(56) })

        // round check button (multiple choice only)
        fab = FloatingActionButton(this).apply {
            setImageResource(R.drawable.ic_pick_check)
            contentDescription = getString(android.R.string.ok)
            visibility = View.GONE
            setOnClickListener { finishWith(selected.map { File(it) }) }
        }
        root.addView(fab, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setMargins(0, 0, dp(20), dp(24))
        })

        setContentView(root)
        updateHeader()
    }

    private fun resolveColor(attr: Int): Int {
        val tv = TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
    }

    private fun updateHeader() {
        titleView.text = if (selected.isEmpty()) getString(R.string.picker_title)
        else getString(R.string.picker_selected, selected.size)
        pathView.text = dir.absolutePath
        fab.visibility = if (multiple && selected.isNotEmpty()) View.VISIBLE else View.GONE
    }

    /** Tapping the title lets the person jump to the phone storage or an SD card / USB drive. */
    private fun showStorageMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val dirs = ArrayList<File>()
        popup.menu.add(0, 0, 0, R.string.picker_internal)
        dirs.add(Environment.getExternalStorageDirectory())
        for (v in Volumes.removable(this)) {
            popup.menu.add(0, dirs.size, dirs.size, v.label)
            dirs.add(v.dir)
        }
        if (prefs.rootMode) {
            popup.menu.add(0, dirs.size, dirs.size, "/")
            dirs.add(File("/"))
        }
        popup.setOnMenuItemClickListener {
            go(dirs[it.itemId])
            true
        }
        popup.show()
    }

    // ------------------------------------------------------------------ browsing

    private fun go(target: File) {
        scrollMemory[dir.absolutePath] =
            (list.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: 0
        dir = target
        loadedOnce = true
        updateHeader()
        val gen = ++generation
        val showHidden = prefs.showHidden
        io.execute {
            val found: List<FileEntry> = try {
                target.listFiles()
                    ?.asSequence()
                    ?.filter { showHidden || !it.name.startsWith(".") }
                    ?.filter { it.isDirectory || accepts(it.name) }
                    ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
                    ?.map { it.toEntry() }
                    ?.toList()
                    ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isFinishing || gen != generation) return@runOnUiThread
                items = found
                adapter.notifyDataSetChanged()
                list.visibility = View.VISIBLE
                emptyView.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
                val back = scrollMemory[dir.absolutePath] ?: 0
                (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(back.coerceIn(0, maxOf(0, found.size - 1)), 0)
            }
        }
    }

    private fun onRowClick(e: FileEntry) {
        when {
            e.isDir -> go(e.file)
            !multiple -> finishWith(listOf(e.file))
            else -> {
                if (!selected.remove(e.path)) selected.add(e.path)
                updateHeader()
                val i = items.indexOfFirst { it.path == e.path }
                if (i >= 0) adapter.notifyItemChanged(i)
            }
        }
    }

    // ------------------------------------------------------------------ result

    private fun cancel() {
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    private fun finishWith(files: List<File>) {
        val uris = ArrayList<Uri>()
        for (f in files) {
            try {
                uris.add(FileProvider.getUriForFile(this, "$packageName.fileprovider", f))
            } catch (e: Exception) {
                // a file the provider cannot name is simply left out
            }
        }
        if (uris.isEmpty()) {
            Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show()
            return
        }
        val result = Intent()
        val clip = ClipData.newRawUri(null, uris[0])
        for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
        result.clipData = clip
        if (uris.size == 1) result.data = uris[0]
        if (callingPackage == packageName) {
            result.putStringArrayListExtra(EXTRA_PATHS, ArrayList(files.map { it.absolutePath }))
        }
        result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        setResult(Activity.RESULT_OK, result)
        finish()
    }

    // ------------------------------------------------------------------ permission (same rules as MainActivity)

    private fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    private fun requestAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            androidx.core.app.ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                1
            )
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasAccess()) {
            permBox.visibility = View.GONE
            go(dir)
        }
    }

    // ------------------------------------------------------------------ list rows

    private inner class RowAdapter : RecyclerView.Adapter<RowAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val name: TextView = v.findViewById(R.id.name)
            val info: TextView = v.findViewById(R.id.info)
            val date: TextView = v.findViewById(R.id.date)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val e = items[position]
            FileIcons.bind(h.icon, e, prefs)
            h.name.text = e.name
            h.info.text = if (e.isDir) "" else Formatter.formatShortFileSize(this@PickerActivity, e.size)
            h.date.text = DateFormat.getMediumDateFormat(this@PickerActivity).format(Date(e.modified))
            h.itemView.setBackgroundColor(if (e.path in selected) selectColor else Color.TRANSPARENT)
            h.itemView.setOnClickListener { onRowClick(e) }
            // the icon of the normal list is clickable on its own (it ticks a row); here it must act like the row
            h.icon.setOnClickListener { onRowClick(e) }
        }
    }
}
