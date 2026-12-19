package com.filezy.app

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.filezy.app.github.RepoInfo
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup

/**
 * The repository list of the GitHub push screen: cards with name, private / public badge, description, language, stars,
 * last push and the folder that was pushed to it last time. Search, filter chips and sorting. Tapping a card picks it.
 */
object GitHubRepoPicker {

    private const val F_ALL = 0
    private const val F_PRIVATE = 1
    private const val F_PUBLIC = 2
    private const val F_MINE = 3
    private const val F_FORKS = 4

    /** "3 d ago" for an ISO time like 2026-10-30T10:11:12Z; empty when the text is not a time. */
    fun ago(iso: String): String {
        if (iso.isEmpty()) return ""
        val t = try {
            java.time.Instant.parse(iso).toEpochMilli()
        } catch (e: Exception) {
            return ""
        }
        return agoMs(t)
    }

    /** "3 d ago" for a time in ms since 1970; empty for 0. */
    fun agoMs(t: Long): String {
        if (t <= 0L) return ""
        val d = (System.currentTimeMillis() - t) / 1000
        return when {
            d < 60 -> "just now"
            d < 3600 -> "${d / 60} min ago"
            d < 86400 -> "${d / 3600} h ago"
            d < 86400L * 30 -> "${d / 86400} d ago"
            d < 86400L * 365 -> "${d / (86400L * 30)} mo ago"
            else -> "${d / (86400L * 365)} y ago"
        }
    }

    private class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.ghrName)
        val badge: TextView = v.findViewById(R.id.ghrBadge)
        val desc: TextView = v.findViewById(R.id.ghrDesc)
        val meta: TextView = v.findViewById(R.id.ghrMeta)
        val link: TextView = v.findViewById(R.id.ghrLink)
    }

    /**
     * [linkedFolder] says which folder was pushed to a repository last time (or null). [onPick] gets the chosen repository,
     * [onNew] is called for "New repository", [onRefresh] when the list should be loaded again.
     */
    fun show(
        activity: Activity,
        all: List<RepoInfo>,
        login: String,
        current: String?,
        linkedFolder: (String) -> String?,
        onPick: (RepoInfo) -> Unit,
        onNew: () -> Unit,
        onRefresh: () -> Unit,
        onCancel: () -> Unit = {}
    ) {
        val writable = all.filter { it.canPush }
        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.sheet_gh_repos, null)
        val sortBtn: Button = view.findViewById(R.id.ghpSort)
        val refreshBtn: Button = view.findViewById(R.id.ghpRefresh)
        val search: EditText = view.findViewById(R.id.ghpSearch)
        val chips: ChipGroup = view.findViewById(R.id.ghpChips)
        val count: TextView = view.findViewById(R.id.ghpCount)
        val list: RecyclerView = view.findViewById(R.id.ghpList)
        val newBtn: Button = view.findViewById(R.id.ghpNew)

        var handled = false
        var filter = F_ALL
        var byName = false
        var query = ""
        var shown: List<RepoInfo> = writable

        val adapter = object : RecyclerView.Adapter<Holder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
                Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_gh_repo, parent, false))

            override fun getItemCount(): Int = shown.size

            override fun onBindViewHolder(h: Holder, position: Int) {
                val r = shown[position]
                h.name.text = if (r.fullName == current) r.fullName + "  \u2713" else r.fullName
                h.badge.text = when {
                    r.isArchived -> activity.getString(R.string.gh_repo_archived)
                    r.isPrivate -> activity.getString(R.string.gh_repo_private)
                    else -> activity.getString(R.string.gh_repo_public)
                }
                h.desc.text = r.description
                h.desc.visibility = if (r.description.isBlank()) View.GONE else View.VISIBLE
                val meta = ArrayList<String>()
                if (r.language.isNotEmpty()) meta.add(r.language)
                if (r.stars > 0) meta.add("\u2605 " + r.stars)
                if (r.isFork) meta.add(activity.getString(R.string.gh_repo_fork))
                val when_ = ago(r.pushedAt)
                if (when_.isNotEmpty()) meta.add(when_)
                meta.add(r.defaultBranch)
                h.meta.text = meta.joinToString("  \u00B7  ")
                val folder = linkedFolder(r.fullName)
                if (folder != null) {
                    h.link.text = activity.getString(R.string.gh_repo_last_folder, folder)
                    h.link.visibility = View.VISIBLE
                } else {
                    h.link.visibility = View.GONE
                }
                h.itemView.alpha = if (r.isArchived) 0.55f else 1f
                h.itemView.setOnClickListener {
                    if (r.isArchived) {
                        Toast.makeText(activity, R.string.gh_repo_archived_toast, Toast.LENGTH_SHORT).show()
                    } else {
                        handled = true
                        dialog.dismiss()
                        onPick(r)
                    }
                }
            }
        }

        fun refill() {
            var l = writable.filter {
                when (filter) {
                    F_PRIVATE -> it.isPrivate
                    F_PUBLIC -> !it.isPrivate
                    F_MINE -> it.owner.equals(login, ignoreCase = true)
                    F_FORKS -> it.isFork
                    else -> true
                }
            }
            if (query.isNotEmpty()) {
                l = l.filter { it.fullName.contains(query, ignoreCase = true) || it.description.contains(query, ignoreCase = true) }
            }
            if (byName) l = l.sortedBy { it.fullName.lowercase() }
            shown = l
            adapter.notifyDataSetChanged()
            count.text = if (l.isEmpty()) activity.getString(R.string.gh_repo_none) else activity.getString(R.string.gh_repo_count, l.size)
        }

        fun sortLabel() {
            sortBtn.text = activity.getString(if (byName) R.string.gh_repo_sort_name else R.string.gh_repo_sort_recent)
        }

        val labels = listOf(
            F_ALL to R.string.gh_filter_all,
            F_PRIVATE to R.string.gh_repo_private,
            F_PUBLIC to R.string.gh_repo_public,
            F_MINE to R.string.gh_filter_mine,
            F_FORKS to R.string.gh_repo_fork
        )
        val ids = HashMap<Int, Int>()
        for ((f, res) in labels) {
            val chip = Chip(activity)
            chip.text = activity.getString(res)
            chip.isCheckable = true
            chip.id = View.generateViewId()
            ids[chip.id] = f
            chips.addView(chip)
            if (f == F_ALL) chip.isChecked = true
        }
        chips.setOnCheckedStateChangeListener { _, checked ->
            val id = checked.firstOrNull()
            if (id != null) {
                filter = ids[id] ?: F_ALL
                refill()
            }
        }

        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = adapter
        sortLabel()
        sortBtn.setOnClickListener {
            byName = !byName
            sortLabel()
            refill()
        }
        refreshBtn.setOnClickListener {
            handled = true
            dialog.dismiss()
            onRefresh()
        }
        newBtn.setOnClickListener {
            handled = true
            dialog.dismiss()
            onNew()
        }
        search.doAfterTextChanged {
            query = it?.toString()?.trim() ?: ""
            refill()
        }

        // about 85 % of the screen high; the list scrolls inside
        val h = (activity.resources.displayMetrics.heightPixels * 0.85f).toInt()
        view.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h)
        dialog.setContentView(view)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.setOnDismissListener { if (!handled) onCancel() }
        refill()
        dialog.show()
    }
}
