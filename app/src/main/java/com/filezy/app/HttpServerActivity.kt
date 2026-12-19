package com.filezy.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/**
 * Local HTTP server: pick a folder, press Start, and open the shown address in the browser of a PC (same Wi-Fi) or in
 * Filezy itself. A folder that holds a website (index.html, .js, .css...) works as a website.
 */
class HttpServerActivity : PlainActivity() {

    companion object {
        const val EXTRA_ROOT = "root"
        /** Start the server at once for EXTRA_ROOT and show the website inside Filezy. */
        const val EXTRA_PREVIEW = "preview"
    }

    private lateinit var box: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.web_title)
        val sv = ScrollView(this)
        box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(12), dp(16), dp(24))
        sv.addView(box)
        content.addView(sv)
        handleIntent(intent)
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val path = i.getStringExtra(EXTRA_ROOT) ?: return
        val dir = File(path)
        if (!dir.isDirectory) return
        i.removeExtra(EXTRA_ROOT)
        prefs.webRoot = dir.absolutePath
        if (i.getBooleanExtra(EXTRA_PREVIEW, false)) {
            i.removeExtra(EXTRA_PREVIEW)
            val err = WebHost.launch(this, dir, prefs.webPort, prefs.webLan, prefs.webPass)
            if (err != null) {
                showMessage(getString(R.string.failed), err)
            } else {
                startActivity(Intent(this, WebPreviewActivity::class.java))
            }
        }
    }

    // ------------------------------------------------------------------ screen

    private fun render() {
        box.removeAllViews()
        val running = WebHost.running
        val status = TextView(this)
        status.textSize = 18f
        status.setTextColor(attrColor(android.R.attr.textColorPrimary))
        status.text = if (running) getString(R.string.web_running) else getString(R.string.web_stopped)
        box.addView(status)

        val root = if (running) WebHost.root else prefs.webRoot.takeIf { it.isNotEmpty() }?.let { File(it) }
        box.addView(
            row(
                getString(R.string.web_folder),
                root?.absolutePath ?: getString(R.string.web_pick_folder),
                !running
            ) { pickFolder() }
        )
        val portNow = if (running) WebHost.port else prefs.webPort
        box.addView(row(getString(R.string.web_port), portNow.toString(), !running) { askPort() })
        box.addView(switchRow(getString(R.string.web_lan), getString(R.string.web_lan_sub), if (running) WebHost.lan else prefs.webLan, !running) {
            prefs.webLan = it
        })
        box.addView(
            row(
                getString(R.string.web_password),
                if (prefs.webPass.isEmpty()) getString(R.string.web_password_none) else getString(R.string.web_password_set),
                !running
            ) { askPassword() }
        )

        val btn = Button(this)
        btn.text = getString(if (running) R.string.web_stop else R.string.web_start)
        btn.setOnClickListener {
            if (running) {
                WebHost.shutdown(this)
                render()
            } else {
                start()
            }
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12)
        box.addView(btn, lp)

        if (running) {
            val h = TextView(this)
            h.text = getString(R.string.web_addresses)
            h.textSize = 14f
            h.setPadding(0, dp(18), 0, dp(4))
            h.setTextColor(attrColor(android.R.attr.textColorSecondary))
            box.addView(h)
            val urls = WebHost.networkUrls()
            if (urls.isEmpty() && WebHost.lan) {
                box.addView(note(getString(R.string.web_no_network)))
            }
            for (u in urls) box.addView(urlRow(u))
            box.addView(urlRow(WebHost.localUrl()))
            val openBtn = Button(this)
            openBtn.text = getString(R.string.web_open_in_filezy)
            openBtn.setOnClickListener { startActivity(Intent(this, WebPreviewActivity::class.java)) }
            val lp2 = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp2.topMargin = dp(10)
            box.addView(openBtn, lp2)
            box.addView(note(getString(R.string.web_hint_pc)))
            if (WebHost.lan && prefs.webPass.isEmpty()) box.addView(note(getString(R.string.web_warn_open)))
        } else {
            box.addView(note(getString(R.string.web_intro)))
        }
    }

    private fun note(text: String): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = 12.5f
        t.setPadding(0, dp(10), 0, 0)
        t.setTextColor(attrColor(android.R.attr.textColorSecondary))
        return t
    }

    private fun selectable(): Int {
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return tv.resourceId
    }

    private fun row(title: String, sub: String, enabled: Boolean, onClick: () -> Unit): View {
        val v = LinearLayout(this)
        v.orientation = LinearLayout.VERTICAL
        v.setPadding(dp(2), dp(12), dp(2), dp(12))
        v.setBackgroundResource(selectable())
        val t = TextView(this)
        t.text = title
        t.textSize = 15f
        t.setTextColor(attrColor(android.R.attr.textColorPrimary))
        val s = TextView(this)
        s.text = sub
        s.textSize = 12.5f
        s.setTextColor(attrColor(android.R.attr.textColorSecondary))
        v.addView(t)
        v.addView(s)
        v.alpha = if (enabled) 1f else 0.5f
        v.setOnClickListener { if (enabled) onClick() }
        return v
    }

    private fun switchRow(title: String, sub: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit): View {
        val v = layoutInflater.inflate(R.layout.item_pref, box, false)
        v.findViewById<TextView>(R.id.prefTitle).text = title
        v.findViewById<TextView>(R.id.prefSummary).text = sub
        val sw = v.findViewById<SwitchCompat>(R.id.prefSwitch)
        sw.visibility = View.VISIBLE
        sw.isChecked = checked
        sw.isEnabled = enabled
        v.alpha = if (enabled) 1f else 0.5f
        v.setOnClickListener { if (enabled) sw.toggle() }
        sw.setOnCheckedChangeListener { _, c -> onChange(c) }
        return v
    }

    private fun urlRow(url: String): View {
        val v = row(url, getString(R.string.web_tap_copy), true) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("url", url))
            toast(R.string.web_copied)
        }
        v.setOnLongClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(url)
                .setItems(arrayOf(getString(R.string.web_open_browser), getString(R.string.share))) { _, i ->
                    if (i == 0) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        } catch (e: Exception) {
                            toast(R.string.no_app)
                        }
                    } else {
                        startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url),
                                getString(R.string.share)
                            )
                        )
                    }
                }
                .show()
            true
        }
        return v
    }

    // ------------------------------------------------------------------ actions

    private fun pickFolder() {
        val start = prefs.webRoot.takeIf { it.isNotEmpty() }?.let { File(it) }?.takeIf { it.isDirectory }
            ?: Environment.getExternalStorageDirectory()
        FolderPicker.show(this, start, prefs.showHidden) { dir ->
            prefs.webRoot = dir.absolutePath
            render()
        }
    }

    private fun askPort() {
        val et = EditText(this)
        et.inputType = InputType.TYPE_CLASS_NUMBER
        et.setText(prefs.webPort.toString())
        val b = LinearLayout(this)
        b.setPadding(dp(24), dp(8), dp(24), 0)
        b.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.web_port)
            .setMessage(R.string.web_port_hint)
            .setView(b)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val p = et.text.toString().trim().toIntOrNull()
                if (p == null || p < 1024 || p > 65535) toast(R.string.web_port_bad) else {
                    prefs.webPort = p
                    render()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askPassword() {
        val et = EditText(this)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        et.setText(prefs.webPass)
        val b = LinearLayout(this)
        b.setPadding(dp(24), dp(8), dp(24), 0)
        b.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.web_password)
            .setMessage(R.string.web_password_hint)
            .setView(b)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                prefs.webPass = et.text.toString()
                render()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun start() {
        val path = prefs.webRoot
        val dir = if (path.isEmpty()) null else File(path)
        if (dir == null || !dir.isDirectory) {
            toast(R.string.web_pick_folder)
            return
        }
        val err = WebHost.launch(this, dir, prefs.webPort, prefs.webLan, prefs.webPass)
        if (err != null) showMessage(getString(R.string.failed), err)
        render()
    }
}
