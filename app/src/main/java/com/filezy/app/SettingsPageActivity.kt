package com.filezy.app

import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread

/** One settings page, built from [SettingsSchema]. */
class SettingsPageActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PAGE = "page"
        const val EXTRA_CHECK = "check_updates"
    }

    private lateinit var prefs: Prefs
    private var suppress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_settings_page)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val page = SettingsSchema.page(intent.getStringExtra(EXTRA_PAGE) ?: "general")
        title = page.title

        val container = findViewById<LinearLayout>(R.id.prefContainer)
        for (pref in page.prefs) {
            val row = layoutInflater.inflate(R.layout.item_pref, container, false)
            when (pref) {
                is SwitchPref -> bindSwitch(row, pref)
                is ChoicePref -> bindChoice(row, pref)
                is FolderPref -> bindFolder(row, pref)
                is ActionPref -> bindAction(row, pref)
            }
            container.addView(row)
        }
        container.clipToOutline = true
        container.getChildAt(container.childCount - 1)?.findViewById<View>(R.id.prefDivider)?.visibility = View.GONE

        // opened from the "update available" notification
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_CHECK, false)) {
            Updater.checkNow(this, prefs, silent = false)
        }
    }

    private fun bindSwitch(row: View, pref: SwitchPref) {
        row.findViewById<TextView>(R.id.prefTitle).text = pref.title
        row.findViewById<TextView>(R.id.prefSummary).text = pref.summary
        val sw = row.findViewById<SwitchCompat>(R.id.prefSwitch)
        sw.visibility = View.VISIBLE
        sw.isChecked = pref.prop.get(prefs)
        row.setOnClickListener { sw.toggle() }
        sw.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            if (pref.rootCheck && checked) {
                sw.isEnabled = false
                thread {
                    val ok = RootShell.isAvailable()
                    runOnUiThread {
                        sw.isEnabled = true
                        if (ok) {
                            pref.prop.set(prefs, true)
                        } else {
                            Toast.makeText(this, R.string.root_unavailable, Toast.LENGTH_LONG).show()
                            suppress = true
                            sw.isChecked = false
                            suppress = false
                        }
                    }
                }
            } else {
                pref.prop.set(prefs, checked)
                if (pref.prop == Prefs::updateAuto) {
                    UpdateWatch.sync(this)
                    UpdateWatch.askPermission(this, prefs)
                }
            }
        }
    }

    private fun bindChoice(row: View, pref: ChoicePref) {
        val title = row.findViewById<TextView>(R.id.prefTitle)
        val summary = row.findViewById<TextView>(R.id.prefSummary)
        title.text = pref.title
        fun refreshSummary() {
            val idx = pref.prop.get(prefs).coerceIn(0, pref.options.size - 1)
            summary.text = pref.options[idx]
        }
        refreshSummary()
        row.setOnClickListener {
            val current = pref.prop.get(prefs).coerceIn(0, pref.options.size - 1)
            MaterialAlertDialogBuilder(this)
                .setTitle(pref.title)
                .setSingleChoiceItems(pref.options.toTypedArray(), current) { d, which ->
                    pref.prop.set(prefs, which)
                    d.dismiss()
                    refreshSummary()
                    if (pref.night) Appearance.applyNightMode(prefs)
                    if (pref.appearance && !pref.night) recreate()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun bindAction(row: View, pref: ActionPref) {
        row.findViewById<TextView>(R.id.prefTitle).text = pref.title
        row.findViewById<TextView>(R.id.prefSummary).text =
            "Installed: " + Updater.installedName(this) + " (build " + Updater.installedCode(this) + ")"
        row.setOnClickListener {
            if (pref.id == "check_updates") Updater.checkNow(this, prefs, silent = false)
        }
    }

    private fun bindFolder(row: View, pref: FolderPref) {
        val title = row.findViewById<TextView>(R.id.prefTitle)
        val summary = row.findViewById<TextView>(R.id.prefSummary)
        title.text = pref.title
        fun refreshSummary() {
            val v = pref.prop.get(prefs)
            summary.text = if (v.isEmpty()) pref.emptyText else v
        }
        refreshSummary()
        row.setOnClickListener {
            val cur = pref.prop.get(prefs)
            val start = if (cur.isNotEmpty() && File(cur).isDirectory) File(cur) else Environment.getExternalStorageDirectory()
            FolderPicker.show(this, start, prefs.showHidden, onReset = {
                pref.prop.set(prefs, "")
                refreshSummary()
            }) { dir ->
                pref.prop.set(prefs, dir.absolutePath)
                refreshSummary()
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
