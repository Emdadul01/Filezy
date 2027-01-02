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
    private var boxes = listOf<Pair<File, File>>() // folder to original path

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Recycle bin (tap an item)"
        list = ListView(this)
        content.addView(list)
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
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, boxes.map { it.second.name })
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
