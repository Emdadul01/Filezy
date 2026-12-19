package com.filezy.app

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.MaterialToolbar
import java.io.File
import java.util.concurrent.Executors

/** Swipe gallery for the images of a folder, with pinch zoom. */
class GalleryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATHS = "paths"
        const val EXTRA_INDEX = "index"
    }

    private var paths: Array<String> = emptyArray()
    private lateinit var pager: ViewPager2
    private val executor = Executors.newFixedThreadPool(2)

    private class PageVH(val view: ZoomImageView) : RecyclerView.ViewHolder(view)

    private inner class PageAdapter : RecyclerView.Adapter<PageVH>() {
        override fun getItemCount(): Int = paths.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH {
            val v = ZoomImageView(parent.context)
            v.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            return PageVH(v)
        }

        override fun onBindViewHolder(holder: PageVH, position: Int) {
            val path = paths[position]
            holder.view.tag = path
            holder.view.setImageBitmap(null)
            executor.execute {
                val bmp = try {
                    BitmapUtil.decodeScaled(path, 2400)
                } catch (e: Throwable) {
                    null
                }
                runOnUiThread { if (holder.view.tag == path) holder.view.setImageBitmap(bmp) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this, Prefs(this))
        setContentView(R.layout.activity_gallery)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        paths = intent.getStringArrayExtra(EXTRA_PATHS) ?: emptyArray()
        pager = findViewById(R.id.pager)
        pager.adapter = PageAdapter()
        pager.offscreenPageLimit = 1
        val start = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, maxOf(0, paths.size - 1))
        pager.setCurrentItem(start, false)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateTitle(position)
            }
        })
        updateTitle(start)
    }

    private fun updateTitle(pos: Int) {
        if (paths.isEmpty()) return
        title = File(paths[pos]).name + "  (" + (pos + 1) + "/" + paths.size + ")"
    }

    private fun currentFile(): File? = paths.getOrNull(pager.currentItem)?.let { File(it) }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_gallery, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val f = currentFile() ?: return super.onOptionsItemSelected(item)
        return when (item.itemId) {
            R.id.action_share -> {
                try {
                    val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
                    val i = Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(i, getString(R.string.share)))
                } catch (e: Exception) {
                    Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
                }
                true
            }
            R.id.action_open_with -> {
                try {
                    val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "image/*"
                    startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                } catch (e: Exception) {
                    Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show()
                }
                true
            }
            R.id.action_info -> {
                PropertiesDialog.show(this, f.toEntry())
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
