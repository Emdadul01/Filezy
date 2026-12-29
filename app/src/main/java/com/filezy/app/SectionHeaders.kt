package com.filezy.app

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Draws the "Folders" and "Files" titles of the tiled file list in the space above the first item of each part. */
class SectionHeaders(private val adapter: FileAdapter) : RecyclerView.ItemDecoration() {

    private var paint: Paint? = null

    private fun columns(parent: RecyclerView): Int = (parent.layoutManager as? GridLayoutManager)?.spanCount ?: 1

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) return
        val dp = view.resources.displayMetrics.density
        val columns = columns(parent)
        // keep the outer folder tiles in line with the rows below them
        val lp = view.layoutParams as? GridLayoutManager.LayoutParams
        if (lp != null && parent.getChildViewHolder(view).itemViewType == FileAdapter.TYPE_FOLDER) {
            if (lp.spanIndex == 0) outRect.left = (11 * dp).toInt()
            if (lp.spanIndex == columns - 1) outRect.right = (11 * dp).toInt()
        }
        if (adapter.headerAt(position, columns) != 0) outRect.top = (34 * dp).toInt()
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val context = parent.context
        val dp = context.resources.displayMetrics.density
        val p = paint ?: Paint(Paint.ANTI_ALIAS_FLAG).also {
            it.color = ContextCompat.getColor(context, R.color.fz_muted)
            it.textSize = 13 * context.resources.displayMetrics.scaledDensity
            it.typeface = ResourcesCompat.getFont(context, R.font.manrope)
            it.isFakeBoldText = true
            paint = it
        }
        val columns = columns(parent)
        var last = 0
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION) continue
            val title = adapter.headerAt(position, columns)
            if (title == 0 || title == last) continue
            last = title
            c.drawText(context.getString(title), 16 * dp, child.top - 9 * dp, p)
        }
    }
}
