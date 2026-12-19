package com.filezy.app

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import kotlin.concurrent.thread

/** classes.dex of an APK: header numbers and a searchable list of every class. Tap a class for details. */
class DexViewerActivity : PlainActivity() {

    companion object {
        const val EXTRA_PATH = "path"
    }

    private lateinit var path: String
    private lateinit var summary: TextView
    private lateinit var search: EditText
    private lateinit var list: RecyclerView
    private var all: List<DexInfo.DexClass> = emptyList()
    private var shown: List<DexInfo.DexClass> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        path = intent.getStringExtra(EXTRA_PATH) ?: run {
            finish()
            return
        }
        title = File(path).name

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        summary = TextView(this)
        summary.textSize = 12f
        summary.setPadding(dp(14), dp(8), dp(14), dp(4))
        summary.setTextColor(attrColor(android.R.attr.textColorSecondary))
        summary.text = getString(R.string.reading_archive)
        search = EditText(this)
        search.hint = getString(R.string.dex_search_hint)
        search.setSingleLine(true)
        search.setPadding(dp(14), dp(8), dp(14), dp(8))
        list = RecyclerView(this)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = Adapter()
        root.addView(summary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(root)

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                applyFilter(s?.toString() ?: "")
            }
        })

        val f = File(path)
        thread {
            val r = runCatching { DexInfo.parse(f) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                r.onSuccess { info ->
                    all = info.classes
                    summary.text = getString(
                        R.string.dex_summary, info.version, android.text.format.Formatter.formatShortFileSize(this, info.fileSize),
                        info.classes.size, info.methods, info.fields, info.strings, info.types, info.protos
                    )
                    applyFilter(search.text.toString())
                }.onFailure { t ->
                    summary.text = t.message ?: t.javaClass.simpleName
                }
            }
        }
    }

    private fun applyFilter(q: String) {
        val t = q.trim().lowercase()
        shown = if (t.isEmpty()) all else all.filter { it.name.lowercase().contains(t) }
        list.adapter?.notifyDataSetChanged()
    }

    private inner class Holder(val tv: TextView) : RecyclerView.ViewHolder(tv)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val tv = TextView(parent.context)
            tv.textSize = 13f
            tv.setTextColor(attrColor(android.R.attr.textColorPrimary))
            tv.setPadding(dp(14), dp(8), dp(14), dp(8))
            tv.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            return Holder(tv)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val c = shown[position]
            holder.tv.text = c.name
            holder.tv.setOnClickListener {
                val sb = StringBuilder()
                sb.append(c.name).append("\n\n")
                if (c.flags.isNotEmpty()) sb.append(c.flags).append('\n')
                if (c.superName.isNotEmpty()) sb.append("extends ").append(c.superName).append('\n')
                if (c.interfaces > 0) sb.append("implements ").append(c.interfaces).append(" interface(s)\n")
                if (c.source.isNotEmpty()) sb.append("source: ").append(c.source).append('\n')
                showMessage(c.name.substringAfterLast('.'), sb.toString().trim())
            }
        }
    }
}
