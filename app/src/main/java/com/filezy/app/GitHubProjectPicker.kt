package com.filezy.app

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.PopupMenu
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.filezy.app.github.PushStore
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The list of saved projects ("apk build", "filezy" ...). A project is a name + a folder on the phone + a GitHub repository
 * (+ branch, folder inside the repository, mode). Tap one and the push screen is filled in; the menu renames or deletes.
 */
object GitHubProjectPicker {

    private class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.ghjName)
        val folder: TextView = v.findViewById(R.id.ghjFolder)
        val repo: TextView = v.findViewById(R.id.ghjRepo)
        val menu: TextView = v.findViewById(R.id.ghjMenu)
    }

    fun show(
        activity: Activity,
        currentId: String?,
        onPick: (PushStore.Project) -> Unit,
        onNew: () -> Unit,
        onRename: (PushStore.Project) -> Unit,
        onDeleted: (PushStore.Project) -> Unit
    ) {
        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.sheet_gh_projects, null)
        val list: RecyclerView = view.findViewById(R.id.ghjList)
        val empty: TextView = view.findViewById(R.id.ghjEmpty)
        val newBtn: Button = view.findViewById(R.id.ghjNew)
        var items: List<PushStore.Project> = emptyList()
        var reload: () -> Unit = {}

        val adapter = object : RecyclerView.Adapter<Holder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
                Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_gh_project, parent, false))

            override fun getItemCount(): Int = items.size

            override fun onBindViewHolder(h: Holder, position: Int) {
                val p = items[position]
                h.name.text = if (p.id == currentId) p.name + "  \u2713" else p.name
                h.folder.text = p.folder
                val sb = StringBuilder("\u2192  ").append(p.repo)
                sb.append("  \u00B7  ").append(p.branch.ifEmpty { activity.getString(R.string.gh_project_default_branch) })
                if (p.subdir.isNotEmpty()) sb.append("  \u00B7  ").append(p.subdir).append('/')
                val ago = GitHubRepoPicker.agoMs(p.lastPush)
                if (ago.isNotEmpty()) sb.append("  \u00B7  ").append(ago)
                h.repo.text = sb.toString()
                h.itemView.setOnClickListener {
                    dialog.dismiss()
                    onPick(p)
                }
                h.menu.setOnClickListener { anchor ->
                    val pm = PopupMenu(activity, anchor)
                    pm.menu.add(0, 1, 0, R.string.gh_project_rename)
                    pm.menu.add(0, 2, 1, R.string.gh_project_delete)
                    pm.setOnMenuItemClickListener { m ->
                        if (m.itemId == 1) {
                            dialog.dismiss()
                            onRename(p)
                        } else {
                            MaterialAlertDialogBuilder(activity)
                                .setTitle(p.name)
                                .setMessage(R.string.gh_project_delete_ask)
                                .setPositiveButton(R.string.gh_project_delete) { _, _ ->
                                    PushStore.deleteProject(activity, p.id)
                                    onDeleted(p)
                                    reload()
                                }
                                .setNegativeButton(R.string.cancel, null)
                                .show()
                        }
                        true
                    }
                    pm.show()
                }
            }
        }

        fun load() {
            items = PushStore.projects(activity).sortedWith(compareByDescending<PushStore.Project> { it.lastPush }.thenBy { it.name.lowercase() })
            empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            adapter.notifyDataSetChanged()
        }
        reload = { load() }

        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = adapter
        newBtn.setOnClickListener {
            dialog.dismiss()
            onNew()
        }
        view.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (activity.resources.displayMetrics.heightPixels * 0.75f).toInt()
        )
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        load()
        dialog.show()
    }
}
