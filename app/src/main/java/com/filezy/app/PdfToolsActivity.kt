package com.filezy.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.exifinterface.media.ExifInterface
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import kotlin.concurrent.thread

class PdfToolsActivity : PlainActivity() {
    private val names = listOf("Merge PDFs (order = file name)", "Extract pages", "Images to PDF",
        "PDF to images", "Add password", "Remove password")
    private var tool = 0

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked ->
        if (picked.isEmpty()) return@registerForActivityResult
        val uris = picked.sortedBy { uriName(it).lowercase() }
        when (tool) {
            1 -> ask("Pages, e.g. 1-3,5") { run(uris, it) }
            4, 5 -> ask("Password") { run(uris, it) }
            else -> run(uris, "")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "PDF tools"
        tool = savedInstanceState?.getInt("tool") ?: 0
        PDFBoxResourceLoader.init(applicationContext)
        val list = ListView(this)
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
        list.setOnItemClickListener { _, _, i, _ ->
            tool = i
            picker.launch(arrayOf(if (i == 2) "image/*" else "application/pdf"))
        }
        content.addView(list)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tool", tool)
    }

    private fun ask(title: String, ok: (String) -> Unit) {
        val input = EditText(this)
        MaterialAlertDialogBuilder(this).setTitle(title).setView(input)
            .setPositiveButton("OK") { _, _ -> if (input.text.isNotEmpty()) ok(input.text.toString()) }.show()
    }

    private fun open(uri: Uri) = contentResolver.openInputStream(uri)!!

    private fun run(uris: List<Uri>, text: String) {
        supportActionBar?.subtitle = "Working..."
        val job = tool
        thread {
            val message = try {
                "Saved in Download: " + work(job, uris, text)
            } catch (e: Throwable) {
                "Failed: " + (e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread {
                supportActionBar?.subtitle = null
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun work(job: Int, uris: List<Uri>, text: String): String {
        val base = uriName(uris[0]).substringBeforeLast('.')
        val mem = MemoryUsageSetting.setupTempFileOnly()
        if (job == 3) return toImages(uris[0], base)
        val suffix = listOf("merged", "pages", "images", "", "locked", "unlocked")[job]
        val out = downloadFile("$base-$suffix.pdf")
        try {
            when (job) {
                0 -> {
                    val merger = PDFMergerUtility()
                    val streams = uris.map { open(it) }
                    streams.forEach { merger.addSource(it) }
                    merger.destinationFileName = out.path
                    try { merger.mergeDocuments(mem) } finally { streams.forEach { it.close() } }
                }
                2 -> PDDocument(mem).use { doc ->
                    uris.forEach { addImage(doc, it) }
                    doc.save(out)
                }
                else -> open(uris[0]).use { stream ->
                    PDDocument.load(stream, if (job == 5) text else "", mem).use { doc ->
                        if (job == 1) keepPages(doc, text)
                        if (job == 4) doc.protect(
                            StandardProtectionPolicy(text, text, AccessPermission()).apply { encryptionKeyLength = 256 }
                        )
                        if (job == 5) doc.isAllSecurityToBeRemoved = true
                        doc.save(out)
                    }
                }
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
        return out.name
    }

    private fun keepPages(doc: PDDocument, ranges: String) {
        val total = doc.numberOfPages
        val keep = ranges.split(',').flatMap {
            val p = it.split('-').map { n -> n.trim().toInt() }
            (p.first()..p.last()).toList()
        }.toSet()
        require(keep.isNotEmpty() && keep.all { it in 1..total }) { "Pages must be 1 to $total" }
        for (i in total downTo 1) if (i !in keep) doc.removePage(i - 1)
    }

    private fun addImage(doc: PDDocument, uri: Uri) {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(uri).use { BitmapFactory.decodeStream(it, null, size) }
        val opts = BitmapFactory.Options()
        opts.inSampleSize = 1
        while (maxOf(size.outWidth, size.outHeight) / opts.inSampleSize > 2400) opts.inSampleSize *= 2
        var bmp = open(uri).use { BitmapFactory.decodeStream(it, null, opts) } ?: error("Bad image")
        val turn = open(uri).use { ExifInterface(it).rotationDegrees }
        if (turn != 0) {
            val m = Matrix().apply { postRotate(turn.toFloat()) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        val page = PDPage(PDRectangle(bmp.width.toFloat(), bmp.height.toFloat()))
        doc.addPage(page)
        val image = JPEGFactory.createFromImage(doc, bmp, 0.9f)
        PDPageContentStream(doc, page).use { it.drawImage(image, 0f, 0f) }
    }

    private fun toImages(uri: Uri, base: String): String {
        val dir = downloadFile("$base-images").apply { mkdirs() }
        PdfRenderer(contentResolver.openFileDescriptor(uri, "r")!!).use { r ->
            for (i in 0 until r.pageCount) r.openPage(i).use { page ->
                val scale = minOf(2.5f, 2400f / maxOf(page.width, page.height))
                val bmp = Bitmap.createBitmap((page.width * scale).toInt(), (page.height * scale).toInt(), Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                java.io.File(dir, "page-${i + 1}.jpg").outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                bmp.recycle()
            }
        }
        return dir.name
    }
}
