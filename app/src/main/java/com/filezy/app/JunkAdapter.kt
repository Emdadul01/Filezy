package com.filezy.app

import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class JunkAdapter(
    private val cats: List<JunkCategory>,
    private val onChange: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var rows: List<Any> = emptyList()

    fun rebuild() {
        refreshRows()
        notifyDataSetChanged()
    }

    private fun refreshRows() {
        val list = ArrayList<Any>()
        for (c in cats) {
            if (c.items.isEmpty()) continue
            list.add(c)
            if (c.expanded) list.addAll(c.items)
        }
        rows = list
    }

    class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
        val check: CheckBox = v.findViewById(R.id.junkCheck)
        val title: TextView = v.findViewById(R.id.junkTitle)
        val summary: TextView = v.findViewById(R.id.junkSummary)
    }

    class ItemVH(v: View) : RecyclerView.ViewHolder(v) {
        val check: CheckBox = v.findViewById(R.id.junkCheck)
        val path: TextView = v.findViewById(R.id.junkPath)
        val size: TextView = v.findViewById(R.id.junkSize)
    }

    override fun getItemViewType(position: Int): Int = if (rows[position] is JunkCategory) 0 else 1

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) {
            HeaderVH(inflater.inflate(R.layout.item_junk_header, parent, false))
        } else {
            ItemVH(inflater.inflate(R.layout.item_junk_item, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = rows[position]
        if (holder is HeaderVH && row is JunkCategory) {
            val ctx = holder.itemView.context
            holder.title.text = row.title
            holder.summary.text = ctx.getString(
                R.string.junk_summary,
                row.items.size,
                Formatter.formatShortFileSize(ctx, row.items.sumOf { it.size })
            )
            holder.check.setOnCheckedChangeListener(null)
            // ticked while at least one file in the category is selected
            holder.check.isChecked = row.items.any { it.checked }
            holder.check.setOnCheckedChangeListener { _, checked ->
                row.items.forEach { it.checked = checked }
                holder.itemView.post { rebuild() }
                onChange()
            }
            holder.itemView.setOnClickListener {
                // insert / remove just the files so they slide open and closed
                val at = holder.bindingAdapterPosition
                if (at == RecyclerView.NO_POSITION) return@setOnClickListener
                row.expanded = !row.expanded
                refreshRows()
                if (row.expanded) notifyItemRangeInserted(at + 1, row.items.size)
                else notifyItemRangeRemoved(at + 1, row.items.size)
            }
        } else if (holder is ItemVH && row is JunkItem) {
            val ctx = holder.itemView.context
            holder.path.text = row.label ?: row.file.absolutePath
            holder.size.text = Formatter.formatShortFileSize(ctx, row.size)
            holder.check.setOnCheckedChangeListener(null)
            holder.check.isChecked = row.checked
            holder.check.setOnCheckedChangeListener { _, checked ->
                row.checked = checked
                // keep the category checkbox in step with its files
                val header = rows.indexOfFirst { it is JunkCategory && it.id == row.category }
                if (header >= 0) notifyItemChanged(header)
                onChange()
            }
            holder.itemView.setOnClickListener { holder.check.toggle() }
        }
    }
}
