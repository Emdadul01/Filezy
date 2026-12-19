package com.filezy.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import java.io.File
import java.util.concurrent.Executors

/** PDF viewer: all pages in a scrolling list, with zoom buttons. */
class PdfViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        private val ZOOMS = floatArrayOf(1f, 1.5f, 2f, 3f)
    }

    private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null
    private val executor = Executors.newSingleThreadExecutor()
    private var zoomIndex = 0
    private lateinit var list: RecyclerView
    private lateinit var file: File
    private var screenW = 0

    private class VH(val image: ImageView) : RecyclerView.ViewHolder(image)

    private inner class PageAdapter(private val count: Int) : RecyclerView.Adapter<VH>() {
        override fun getItemCount(): Int = count

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val iv = ImageView(parent.context)
            iv.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            iv.adjustViewBounds = true
            iv.setBackgroundColor(Color.WHITE)
            iv.setPadding(0, 0, 0, 4)
            return VH(iv)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.image.tag = position
            holder.image.setImageBitmap(null)
            holder.image.minimumHeight = (screenW * ZOOMS[zoomIndex] * 1.3f).toInt()
            val targetW = minOf((screenW * ZOOMS[zoomIndex]).toInt(), 1800)
            executor.execute {
                val bmp = renderPage(position, targetW)
                runOnUiThread {
                    if (holder.image.tag == position && bmp != null) {
                        holder.image.minimumHeight = 0
                        holder.image.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this, Prefs(this))
        setContentView(R.layout.activity_pdf)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        file = File(intent.getStringExtra(EXTRA_PATH) ?: "")
        title = file.name
        screenW = resources.displayMetrics.widthPixels
        list = findViewById(R.id.pdfList)

        try {
            val p = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd = p
            val r = PdfRenderer(p)
            renderer = r
            list.adapter = PageAdapter(r.pageCount)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.pdf_error, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @Synchronized
    private fun renderPage(index: Int, width: Int): Bitmap? {
        val r = renderer ?: return null
        return try {
            r.openPage(index).use { page ->
                val h = (width * page.height / page.width.toFloat()).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        } catch (e: Throwable) {
            null
        }
    }

    private fun applyZoom() {
        val lp = list.layoutParams as FrameLayout.LayoutParams
        lp.width = (screenW * ZOOMS[zoomIndex]).toInt()
        list.layoutParams = lp
        list.adapter?.notifyDataSetChanged()
        findViewById<HorizontalScrollView>(R.id.pdfScroll).scrollTo(0, 0)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_pdf, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_zoom_in -> {
            if (zoomIndex < ZOOMS.size - 1) {
                zoomIndex++
                applyZoom()
            }
            true
        }
        R.id.action_zoom_out -> {
            if (zoomIndex > 0) {
                zoomIndex--
                applyZoom()
            }
            true
        }
        R.id.action_open_with -> {
            try {
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension("pdf") ?: "application/pdf"
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: Exception) {
                Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show()
            }
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onDestroy() {
        executor.shutdownNow()
        try {
            renderer?.close()
            pfd?.close()
        } catch (e: Exception) {
            // ignore
        }
        super.onDestroy()
    }
}
