package com.filezy.app

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread

class TrashActivity : PlainActivity() {
    private lateinit var list: ListView
    private lateinit var empty: android.widget.TextView
    private var boxes = listOf<Pair<File, File>>() // folder to original path

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Recycle bin"
        list = ListView(this)
        list.divider = null
        content.addView(list)
        empty = android.widget.TextView(this).apply { text = "Recycle bin is empty"; gravity = android.view.Gravity.CENTER }
        content.addView(empty)
        list.emptyView = empty
        list.setOnItemClickListener { _, _, i, _ ->
            val (box, old) = boxes[i]
            MaterialAlertDialogBuilder(this).setTitle(old.name).setMessage(old.path)
                .setPositiveButton("Restore") { _, _ -> restore(box, old) }
                .setNegativeButton("Delete forever") { _, _ -> wipe(listOf(box)) }
                .show()
        }
        load()
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menu.add("Empty bin").setOnMenuItemClickListener {
            MaterialAlertDialogBuilder(this).setMessage("Delete everything forever?")
                .setPositiveButton("Delete") { _, _ -> wipe(boxes.map { it.first }) }
                .setNegativeButton("Cancel", null).show()
            true
        }
        return true
    }

    private fun load() {
        boxes = Trash.dir.listFiles { f -> f.isDirectory }.orEmpty().sortedByDescending { it.name }.mapNotNull {
            val info = File(it.path + ".path")
            if (info.exists()) it to File(info.readText()) else null
        }
        supportActionBar?.subtitle = "${boxes.size} items"
        val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT)
        val entries = boxes.map { (box, old) ->
            val f = File(box, old.name)
            val count = if (f.isDirectory) f.list()?.size ?: 0 else -1
            FileEntry(f.path, old.name, f.isDirectory, f.length(), f.lastModified(), count = count)
        }
        list.adapter = object : ArrayAdapter<FileEntry>(this, R.layout.item_file, R.id.name, entries) {
            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val row = super.getView(position, convertView, parent)
                val e = entries[position]
                row.findViewById<android.widget.TextView>(R.id.name).text = e.name
                row.findViewById<android.widget.TextView>(R.id.info).text =
                    if (e.isDir) "${e.count} items" else android.text.format.Formatter.formatShortFileSize(context, e.size)
                row.findViewById<android.widget.TextView>(R.id.date).text = date.format(java.util.Date(e.modified))
                val icon = row.findViewById<android.widget.ImageView>(R.id.icon)
                icon.isClickable = false
                icon.isFocusable = false
                FileIcons.bind(icon, e, prefs)
                return row
            }
        }
    }

    private fun restore(box: File, old: File) = thread {
        old.parentFile?.mkdirs()
        val ok = !old.exists() && Trash.move(File(box, old.name), old, true)
        if (ok) { box.delete(); File(box.path + ".path").delete() }
        runOnUiThread {
            Toast.makeText(this, if (ok) "Restored" else "Failed (same name may exist there)", Toast.LENGTH_LONG).show()
            load()
        }
    }

    private fun wipe(items: List<File>) {
        JobQueue.enqueue(this, "Emptying bin", "delete") { job ->
            var failed = 0
            for (b in items) {
                if (FileOps.delete(b, job)) File(b.path + ".path").delete() else failed++
            }
            runOnUiThread { load() }
            failed
        }
    }
}
