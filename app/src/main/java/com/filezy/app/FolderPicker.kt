package com.filezy.app

import android.app.Activity
import android.widget.ArrayAdapter
import android.widget.ListView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/** Simple folder picker: tap a folder to enter it, ".." to go up, then "Select this folder". */
object FolderPicker {

    fun show(
        activity: Activity,
        start: File,
        showHidden: Boolean,
        onReset: (() -> Unit)? = null,
        onPick: (File) -> Unit
    ) {
        val prefs = Prefs(activity)
        var dir = if (start.isDirectory && Browse.allowed(activity, prefs, start)) start else android.os.Environment.getExternalStorageDirectory()
        var dirs: List<File> = emptyList()
        val labels = ArrayList<String>()
        val listAdapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, labels)
        val lv = ListView(activity)
        lv.adapter = listAdapter
        val builder = MaterialAlertDialogBuilder(activity)
            .setView(lv)
            .setPositiveButton(R.string.select_here) { _, _ -> onPick(dir) }
            .setNegativeButton(R.string.cancel, null)
        if (onReset != null) {
            builder.setNeutralButton(R.string.reset) { _, _ -> onReset() }
        }
        val dialog = builder.create()

        fun load() {
            dirs = dir.listFiles()
                ?.filter { it.isDirectory && (showHidden || !it.name.startsWith(".")) }
                ?.sortedBy { it.name.lowercase() }
                ?: emptyList()
            labels.clear()
            if (Browse.canGoUp(activity, prefs, dir)) labels.add("..")
            dirs.forEach { labels.add(it.name + "/") }
            listAdapter.notifyDataSetChanged()
            dialog.setTitle(dir.absolutePath)
        }

        lv.setOnItemClickListener { _, _, pos, _ ->
            val hasUp = Browse.canGoUp(activity, prefs, dir)
            dir = if (hasUp && pos == 0) {
                dir.parentFile ?: dir
            } else {
                dirs[if (hasUp) pos - 1 else pos]
            }
            load()
        }
        dialog.show()
        load()
    }
}
