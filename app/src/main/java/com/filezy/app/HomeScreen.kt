package com.filezy.app

import android.app.Activity
import android.os.Environment
import android.text.format.Formatter
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/** Fills the Home tab: storage card, category sizes and recent files. */
class HomeScreen(
    private val activity: Activity,
    private val root: View,
    private val prefs: Prefs,
    private val onFile: (FileEntry) -> Unit,
    private val onFileMenu: (FileEntry) -> Unit
) {
    private var generation = 0

    private val categories = listOf(
        FileTypes.IMAGE to R.id.catImagesSize,
        FileTypes.VIDEO to R.id.catVideosSize,
        FileTypes.AUDIO to R.id.catAudioSize,
        FileTypes.DOC to R.id.catDocsSize,
        FileTypes.APK to R.id.catApksSize,
        FileTypes.ARCHIVE to R.id.catArchivesSize
    )

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(activity, bytes)

    private fun text(id: Int): TextView = root.findViewById(id)

    private fun weight(id: Int, share: Float) {
        val v = root.findViewById<View>(id)
        val lp = v.layoutParams as LinearLayout.LayoutParams
        lp.weight = share.coerceIn(0f, 1f)
        v.layoutParams = lp
    }

    fun refresh() {
        val gen = ++generation
        val storage = Environment.getExternalStorageDirectory()
        val total = storage.totalSpace
        val used = total - storage.freeSpace
        text(R.id.homeUsed).text = size(used)
        text(R.id.homeTotal).text = activity.getString(R.string.home_total, size(total))
        val card = Volumes.removable(activity).firstOrNull()
        val sd = text(R.id.homeSd)
        sd.visibility = if (card == null) View.GONE else View.VISIBLE
        if (card != null) sd.text = activity.getString(R.string.home_sd, size(card.dir.freeSpace))
        thread(name = "home") {
            val summary = Library.summary(activity.applicationContext, 5)
            activity.runOnUiThread {
                if (gen != generation || activity.isDestroyed) return@runOnUiThread
                show(summary, used, total)
            }
        }
    }

    private fun show(summary: Library.Summary, used: Long, total: Long) {
        for ((category, id) in categories) text(id).text = size(summary.sizes[category])
        if (total > 0L) {
            val all = total.toFloat()
            val images = summary.sizes[FileTypes.IMAGE]
            val video = summary.sizes[FileTypes.VIDEO]
            val audio = summary.sizes[FileTypes.AUDIO]
            val other = (used - images - video - audio).coerceAtLeast(0L)
            weight(R.id.barPhotos, images / all)
            weight(R.id.barVideo, video / all)
            weight(R.id.barAudio, audio / all)
            weight(R.id.barOther, other / all)
            weight(R.id.barFree, (total - used) / all)
        }
        val list = root.findViewById<LinearLayout>(R.id.homeRecent)
        list.removeAllViews()
        val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        for (e in summary.recent) {
            val row = activity.layoutInflater.inflate(R.layout.item_file, list, false)
            val icon = row.findViewById<ImageView>(R.id.icon)
            FileIcons.bind(icon, e, prefs)
            row.findViewById<TextView>(R.id.name).text = e.name
            row.findViewById<TextView>(R.id.info).text = size(e.size) + "  ·  " + date.format(Date(e.modified))
            val more = row.findViewById<View>(R.id.more)
            more.visibility = View.VISIBLE
            more.setOnClickListener { onFileMenu(e) }
            row.findViewById<View>(R.id.card).setOnClickListener { onFile(e) }
            row.findViewById<View>(R.id.card).setOnLongClickListener {
                onFileMenu(e)
                true
            }
            icon.setOnClickListener { onFile(e) }
            list.addView(row)
        }
        text(R.id.homeNoRecent).visibility = if (summary.recent.isEmpty()) View.VISIBLE else View.GONE
    }
}
