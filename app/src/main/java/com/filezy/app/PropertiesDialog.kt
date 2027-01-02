package com.filezy.app

import android.app.Activity
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.pm.PackageInfoCompat
import androidx.exifinterface.media.ExifInterface
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** "Information" dialogs: basic info, checksums (with compare), photo EXIF and APK details. */
object PropertiesDialog {

    private fun hex(b: ByteArray, sep: String = "", upper: Boolean = false): String =
        b.joinToString(sep) { if (upper) "%02X".format(it) else "%02x".format(it) }

    fun show(a: Activity, e: FileEntry) {
        val df = SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault())
        val f = e.file
        val perms = if (e.perms.isNotEmpty()) {
            e.perms
        } else {
            (if (f.canRead()) "r" else "-") + (if (f.canWrite()) "w" else "-") + (if (f.canExecute()) "x" else "-")
        }
        val head = a.getString(R.string.prop_name) + ": " + e.name + "\n" +
            a.getString(R.string.prop_path) + ": " + e.path + "\n" +
            a.getString(R.string.prop_modified) + ": " + df.format(Date(e.modified)) + "\n" +
            a.getString(R.string.prop_perms) + ": " + perms + "\n"

        val density = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        val tv = TextView(a).apply { setTextIsSelectable(true) }
        box.addView(tv)
        val size = SizeInfo(a, a.getString(R.string.prop_size))
        box.addView(size.view)
        val rest = TextView(a).apply { setTextIsSelectable(true) }
        box.addView(rest)

        var total: Long? = null
        var contents = ""
        var extra = ""
        tv.text = head.trimEnd()
        fun render() {
            size.bytes = total
            rest.text = (contents + extra).trim('\n')
            rest.visibility = if (rest.text.isEmpty()) View.GONE else View.VISIBLE
        }
        render()

        val scroll = ScrollView(a)
        scroll.addView(box)
        val dialog = MaterialAlertDialogBuilder(a)
            .setTitle(R.string.properties)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        // A dialog that has no EditText when it opens gets FLAG_ALT_FOCUSABLE_IM (the keyboard cannot talk to it). The compare
        // box below is added later, so without this the keyboard never opened to paste a checksum.
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        // size / contents
        thread {
            if (e.isDir) {
                val acc = LongArray(3)
                FileOps.stats(f, acc)
                val folders = if (acc[2] > 0) acc[2] - 1 else 0
                contents = a.getString(R.string.prop_contents, acc[1].toInt(), folders.toInt()) + "\n"
                total = acc[0]
            } else {
                total = e.size
            }
            a.runOnUiThread { render() }
        }

        if (e.isDir || !f.canRead()) return

        // photo / APK details
        val cat = FileTypes.of(e)
        if (cat == FileTypes.IMAGE) {
            thread {
                val text = try {
                    exifDetails(f.path)
                } catch (ex: Exception) {
                    ""
                }
                if (text.isNotEmpty()) {
                    extra += "\n" + text
                    a.runOnUiThread { render() }
                }
            }
        } else if (cat == FileTypes.APK) {
            thread {
                val text = try {
                    apkDetails(a, f.path)
                } catch (ex: Exception) {
                    ""
                }
                if (text.isNotEmpty()) {
                    extra += "\n" + text
                    a.runOnUiThread { render() }
                }
            }
        }

        // checksums
        val hashBtn = Button(a, null, android.R.attr.borderlessButtonStyle).apply {
            text = a.getString(R.string.prop_checksums)
        }
        box.addView(hashBtn)
        box.addView(android.widget.Button(a).apply {
            text = "Permissions (chmod/chown)"
            setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_lock_lock, 0, 0, 0)
            setOnClickListener { PermEditor.show(a, e.path) }
        })
        hashBtn.setOnClickListener {
            hashBtn.isEnabled = false
            hashBtn.text = a.getString(R.string.prop_calculating)
            thread {
                val algos = listOf("MD5", "SHA-1", "SHA-256")
                val digests = algos.map { MessageDigest.getInstance(it) }
                try {
                    f.inputStream().use { ins ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            digests.forEach { it.update(buf, 0, n) }
                        }
                    }
                } catch (ex: Exception) {
                    a.runOnUiThread { hashBtn.text = a.getString(R.string.failed) }
                    return@thread
                }
                val values = digests.map { hex(it.digest()) }
                a.runOnUiThread {
                    box.removeView(hashBtn)
                    val sb = StringBuilder()
                    for (i in algos.indices) sb.append(algos[i]).append(":\n").append(values[i]).append("\n")
                    val hashTv = TextView(a).apply {
                        text = sb.toString()
                        setTextIsSelectable(true)
                        setPadding(0, dp(12), 0, dp(4))
                    }
                    box.addView(hashTv)
                    val input = EditText(a).apply {
                        hint = a.getString(R.string.prop_compare_hint)
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        setSingleLine()
                    }
                    val result = TextView(a).apply { setPadding(0, dp(4), 0, dp(4)) }
                    box.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    box.addView(result)
                    input.addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}

                        override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}

                        override fun afterTextChanged(s: Editable?) {
                            val want = (s?.toString() ?: "").lowercase().filter { it.isLetterOrDigit() }
                            if (want.isEmpty()) {
                                result.text = ""
                                return
                            }
                            val idx = values.indexOf(want)
                            if (idx >= 0) {
                                result.text = a.getString(R.string.prop_match, algos[idx])
                                result.setTextColor(Color.parseColor("#2E7D32"))
                            } else {
                                result.text = a.getString(R.string.prop_nomatch)
                                result.setTextColor(Color.parseColor("#C62828"))
                            }
                        }
                    })
                }
            }
        }
    }

    /** Information for several selected items: counts, total size and location. */
    fun showMulti(a: Activity, items: List<FileEntry>) {
        val parents = items.map { it.file.parent ?: "" }.distinct()
        val location = if (parents.size == 1) parents[0] else a.getString(R.string.prop_many_locations)
        val density = a.resources.displayMetrics.density
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * density).toInt(), (16 * density).toInt(), (24 * density).toInt(), (8 * density).toInt())
        }
        val folders0 = items.count { it.isDir }
        val head = a.getString(R.string.selected_count, items.size) + "\n" +
            a.getString(R.string.items_summary, items.size - folders0, folders0) + "\n" +
            a.getString(R.string.prop_location) + ": " + location
        box.addView(TextView(a).apply { setTextIsSelectable(true); text = head })
        val size = SizeInfo(a, a.getString(R.string.prop_total))
        box.addView(size.view)
        val rest = TextView(a).apply { setTextIsSelectable(true) }
        box.addView(rest)
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.properties)
            .setView(box)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        thread {
            val acc = LongArray(3)
            items.forEach { FileOps.stats(it.file, acc) }
            a.runOnUiThread {
                size.bytes = acc[0]
                rest.text = a.getString(R.string.prop_contents, acc[1].toInt(), acc[2].toInt())
            }
        }
    }

    private fun exifDetails(path: String): String {
        val sb = StringBuilder()
        val o = BitmapFactory.Options()
        o.inJustDecodeBounds = true
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth > 0) sb.append("Dimensions: ").append(o.outWidth).append(" x ").append(o.outHeight).append("\n")
        try {
            val ex = ExifInterface(path)
            fun add(label: String, tag: String) {
                val v = ex.getAttribute(tag)
                if (!v.isNullOrBlank()) sb.append(label).append(": ").append(v).append("\n")
            }
            add("Taken", ExifInterface.TAG_DATETIME_ORIGINAL)
            add("Camera make", ExifInterface.TAG_MAKE)
            add("Camera model", ExifInterface.TAG_MODEL)
            add("Exposure time", ExifInterface.TAG_EXPOSURE_TIME)
            add("F-number", ExifInterface.TAG_F_NUMBER)
            add("ISO", ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
            add("Focal length", ExifInterface.TAG_FOCAL_LENGTH)
            add("Flash", ExifInterface.TAG_FLASH)
            add("Software", ExifInterface.TAG_SOFTWARE)
            val ll = ex.latLong
            if (ll != null && ll.size >= 2) sb.append("GPS: ").append(ll[0]).append(", ").append(ll[1]).append("\n")
        } catch (e: Exception) {
            // not an EXIF image
        }
        return sb.toString()
    }

    @Suppress("DEPRECATION")
    private fun apkDetails(a: Activity, path: String): String {
        val pm = a.packageManager
        val sigFlag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = pm.getPackageArchiveInfo(path, PackageManager.GET_PERMISSIONS or sigFlag) ?: return ""
        val sb = StringBuilder()
        sb.append("Package: ").append(info.packageName).append("\n")
        sb.append("Version: ").append(info.versionName ?: "?")
            .append(" (").append(PackageInfoCompat.getLongVersionCode(info)).append(")\n")
        val ai = info.applicationInfo
        if (ai != null) {
            sb.append("Min SDK: ").append(ai.minSdkVersion).append("\n")
            sb.append("Target SDK: ").append(ai.targetSdkVersion).append("\n")
        }
        try {
            val inst = pm.getPackageInfo(info.packageName, 0)
            sb.append("Installed version: ").append(inst.versionName ?: "?")
                .append(" (").append(PackageInfoCompat.getLongVersionCode(inst)).append(")\n")
        } catch (e: Exception) {
            sb.append("Not installed\n")
        }
        val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        val sig = sigs?.firstOrNull()
        if (sig != null) {
            val sha = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            sb.append("Signature SHA-256:\n").append(hex(sha, ":", true)).append("\n")
        }
        val perms = info.requestedPermissions
        if (perms != null && perms.isNotEmpty()) {
            sb.append("Permissions (").append(perms.size).append("):\n")
            perms.take(60).forEach { sb.append("  ").append(it.substringAfterLast('.')).append("\n") }
            if (perms.size > 60) sb.append("  ...\n")
        }
        return sb.toString()
    }
}
