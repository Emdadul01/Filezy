package com.filezy.app

import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.text.DateFormat
import java.util.Date

/** One group of duplicates in the result list, with the check state of its files. */
class DupGroupState(val similar: Boolean, files: List<DupFile>) {
    val files = ArrayList<DupFile>(files)
    val checked = ArrayList<Boolean>(files.map { false })
    var expanded = true

    fun checkedCount(): Int = checked.count { it }

    /** Bytes freed if the first (suggested) file is kept and everything else is deleted. */
    fun reclaimable(): Long {
        if (files.isEmpty()) return 0L
        return if (similar) files.sumOf { it.size } - files[0].size else files[0].size * (files.size - 1)
    }

    fun clear() {
        for (i in checked.indices) checked[i] = false
    }

    /** Checks every file except the one at [keep]. */
    fun selectAllExcept(keep: Int) {
        for (i in checked.indices) checked[i] = i != keep
    }

    fun indexOfOldest(): Int = files.indices.minByOrNull { files[it].modified } ?: 0

    fun indexOfNewest(): Int = files.indices.maxByOrNull { files[it].modified } ?: 0

    fun indexOfLargest(): Int = files.indices.maxByOrNull { files[it].size } ?: 0

    /** Removes the files that were deleted. */
    fun removeDeleted(gone: Set<String>) {
        var i = files.size - 1
        while (i >= 0) {
            if (files[i].file.path in gone) {
                files.removeAt(i)
                checked.removeAt(i)
            }
            i--
        }
    }
}

class DupAdapter(
    private val prefs: Prefs,
    private val onChanged: () -> Unit,
    private val onOpen: (DupGroupState, Int) -> Unit,
    private val onBlocked: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private class Row(val state: DupGroupState, val index: Int) // index -1 = header

    private var states: List<DupGroupState> = emptyList()
    private var rows: List<Row> = emptyList()
    private val dateFmt = DateFormat.getDateInstance(DateFormat.MEDIUM)

    fun submit(list: List<DupGroupState>) {
        states = list
        rebuild()
    }

    fun rebuild() {
        val out = ArrayList<Row>()
        for (s in states) {
            out.add(Row(s, -1))
            if (s.expanded) for (i in s.files.indices) out.add(Row(s, i))
        }
        rows = out
        notifyDataSetChanged()
    }

    class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
        val arrow: ImageView = v.findViewById(R.id.dupArrow)
        val title: TextView = v.findViewById(R.id.dupTitle)
        val summary: TextView = v.findViewById(R.id.dupSummary)
    }

    class FileVH(v: View) : RecyclerView.ViewHolder(v) {
        val check: CheckBox = v.findViewById(R.id.dupCheck)
        val icon: ImageView = v.findViewById(R.id.dupIcon)
        val name: TextView = v.findViewById(R.id.dupName)
        val path: TextView = v.findViewById(R.id.dupPath)
        val info: TextView = v.findViewById(R.id.dupInfo)
    }

    override fun getItemViewType(position: Int): Int = if (rows[position].index < 0) 0 else 1

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) {
            HeaderVH(inflater.inflate(R.layout.item_dup_header, parent, false))
        } else {
            FileVH(inflater.inflate(R.layout.item_dup_file, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = rows[position]
        val s = row.state
        val ctx = holder.itemView.context
        if (holder is HeaderVH) {
            holder.title.text = ctx.getString(if (s.similar) R.string.dup_group_similar else R.string.dup_group_exact, s.files.size)
            holder.summary.text = ctx.getString(R.string.dup_group_summary, Formatter.formatShortFileSize(ctx, s.reclaimable()))
            holder.arrow.rotation = if (s.expanded) 0f else -90f
            holder.itemView.setOnClickListener {
                s.expanded = !s.expanded
                rebuild()
            }
        } else if (holder is FileVH) {
            val i = row.index
            val f = s.files[i]
            holder.name.text = f.file.name
            holder.path.text = f.file.parent ?: ""
            val date = if (f.modified > 0L) dateFmt.format(Date(f.modified)) else ""
            val keep = if (i == 0) ctx.getString(R.string.dup_suggested_keep) + "  |  " else ""
            holder.info.text = keep + Formatter.formatShortFileSize(ctx, f.size) + (if (date.isEmpty()) "" else "  |  $date")
            FileIcons.bind(holder.icon, FileEntry(f.file.path, f.file.name, false, f.size, f.modified), prefs)
            holder.check.setOnCheckedChangeListener(null)
            holder.check.isChecked = s.checked[i]
            holder.check.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked && s.checkedCount() >= s.files.size - 1) {
                    // never allow deleting every copy
                    holder.check.setOnCheckedChangeListener(null)
                    holder.check.isChecked = false
                    onBlocked()
                    notifyItemChanged(holder.bindingAdapterPosition)
                } else {
                    s.checked[i] = isChecked
                    onChanged()
                }
            }
            holder.itemView.setOnClickListener { onOpen(s, i) }
            holder.icon.setOnClickListener { onOpen(s, i) }
        }
    }
}
