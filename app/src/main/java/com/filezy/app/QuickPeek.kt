package com.filezy.app

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.VideoView
import java.io.File
import java.io.FileInputStream
import kotlin.concurrent.thread

/** A floating preview (image, video, audio, text, PDF, archive, folder) that opens without leaving the list. */
object QuickPeek {

    fun show(a: Activity, e: FileEntry) {
        val dm = a.resources.displayMetrics
        fun dp(v: Int) = (v * dm.density).toInt()
        val f = e.file

        val dialog = Dialog(a)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val ta = a.obtainStyledAttributes(intArrayOf(android.R.attr.colorBackground, android.R.attr.textColorPrimary, android.R.attr.textColorSecondary))
        val bgColor = ta.getColor(0, Color.WHITE)
        val fg = ta.getColor(1, Color.BLACK)
        val fg2 = ta.getColor(2, Color.GRAY)
        ta.recycle()

        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(16).toFloat()
            }
        }
        val title = TextView(a).apply {
            text = e.name
            setTextColor(fg)
            setTypeface(typeface, Typeface.BOLD)
            textSize = 16f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        val sub = TextView(a).apply {
            setTextColor(fg2)
            textSize = 12f
            text = if (e.isDir) "" else Formatter.formatShortFileSize(a, e.size)
        }
        card.addView(title)
        card.addView(sub)
        val body = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        card.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        var video: VideoView? = null
        var player: MediaPlayer? = null
        dialog.setOnDismissListener {
            video?.stopPlayback()
            try {
                player?.release()
            } catch (ex: Exception) {
                // ignore
            }
        }

        fun message(text: String) {
            body.addView(TextView(a).apply {
                this.text = text
                setTextColor(fg2)
            })
        }

        fun textBlock(text: String, mono: Boolean) {
            val tv = TextView(a).apply {
                this.text = text
                setTextColor(fg)
                textSize = 12f
                if (mono) typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            }
            val sv = ScrollView(a)
            sv.addView(tv)
            body.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)))
        }

        fun imageView(bmp: Bitmap?) {
            if (bmp == null) {
                message(a.getString(R.string.peek_no_preview))
                return
            }
            val iv = ImageView(a).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bmp)
                maxHeight = (dm.heightPixels * 0.6f).toInt()
            }
            body.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val cat = FileTypes.of(e)
        when {
            e.isDir -> {
                val names = f.list()?.sortedBy { it.lowercase() } ?: emptyList()
                sub.text = a.getString(R.string.peek_folder_items, names.size)
                textBlock(names.take(40).joinToString("\n") + if (names.size > 40) "\n..." else "", false)
            }
            cat == FileTypes.IMAGE -> {
                thread {
                    val bmp = try {
                        BitmapUtil.decodeScaled(e.path, 1200)
                    } catch (ex: Throwable) {
                        null
                    }
                    a.runOnUiThread { if (dialog.isShowing) imageView(bmp) }
                }
            }
            cat == FileTypes.VIDEO -> {
                val v = VideoView(a)
                video = v
                body.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240)))
                v.setVideoPath(e.path)
                v.setOnPreparedListener {
                    it.isLooping = true
                    it.setVolume(0f, 0f)
                    it.start()
                }
            }
            cat == FileTypes.AUDIO -> {
                var info = ""
                var art: Bitmap? = null
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(e.path)
                    val t = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    val artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    val ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    info = listOfNotNull(t, artist).joinToString(" - ") +
                        (if (ms > 0) "\n%d:%02d".format(ms / 60000, (ms / 1000) % 60) else "")
                    val pic = mmr.embeddedPicture
                    if (pic != null) art = android.graphics.BitmapFactory.decodeByteArray(pic, 0, pic.size)
                } catch (ex: Exception) {
                    // no metadata
                } finally {
                    mmr.release()
                }
                if (art != null) imageView(art)
                if (info.isNotBlank()) message(info)
                val mp = MediaPlayer()
                player = mp
                var ready = false
                val btn = Button(a).apply { text = a.getString(R.string.resume) }
                try {
                    mp.setDataSource(e.path)
                    mp.setOnPreparedListener {
                        ready = true
                        it.start()
                        btn.text = a.getString(R.string.pause)
                    }
                    mp.setOnCompletionListener { btn.text = a.getString(R.string.resume) }
                    mp.prepareAsync()
                } catch (ex: Exception) {
                    message(a.getString(R.string.failed))
                }
                btn.setOnClickListener {
                    if (!ready) return@setOnClickListener
                    if (mp.isPlaying) {
                        mp.pause()
                        btn.text = a.getString(R.string.resume)
                    } else {
                        mp.start()
                        btn.text = a.getString(R.string.pause)
                    }
                }
                body.addView(btn)
            }
            e.ext == "pdf" -> {
                thread {
                    val bmp = try {
                        pdfPage(e.path)
                    } catch (ex: Throwable) {
                        null
                    }
                    a.runOnUiThread { if (dialog.isShowing) imageView(bmp) }
                }
            }
            FileTypes.isText(e) || (cat == FileTypes.OTHER && FileTypes.looksLikeText(f)) -> {
                val text = try {
                    FileInputStream(f).use { ins ->
                        val buf = ByteArray(16 * 1024)
                        val n = ins.read(buf)
                        if (n > 0) String(buf, 0, n, Charsets.UTF_8) else ""
                    }
                } catch (ex: Exception) {
                    ""
                }
                if (text.isEmpty()) message(a.getString(R.string.peek_no_preview)) else textBlock(text, true)
            }
            Archives.detect(e) != null && e.ext != "apk" -> {
                val type = Archives.detect(e)!!
                if (type == ArchiveType.ZIP || type == ArchiveType.SEVENZ || type == ArchiveType.RAR) {
                    thread {
                        val items = try {
                            Archives.list(f, type, null)
                        } catch (ex: Throwable) {
                            null
                        }
                        a.runOnUiThread {
                            if (!dialog.isShowing) return@runOnUiThread
                            if (items == null) {
                                message(a.getString(R.string.peek_no_preview))
                            } else {
                                sub.text = a.getString(R.string.peek_folder_items, items.size)
                                textBlock(items.take(60).joinToString("\n") { it.name } + if (items.size > 60) "\n..." else "", false)
                            }
                        }
                    }
                } else {
                    message(a.getString(R.string.peek_no_preview))
                }
            }
            else -> message(a.getString(R.string.peek_no_preview))
        }

        dialog.setContentView(card)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        dialog.window?.setLayout((dm.widthPixels * 0.92f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setGravity(Gravity.CENTER)
    }

    private fun pdfPage(path: String): Bitmap? {
        return ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                if (r.pageCount == 0) {
                    null
                } else {
                    r.openPage(0).use { page ->
                        val w = 900
                        val h = (w * page.height / page.width.toFloat()).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }
    }
}
