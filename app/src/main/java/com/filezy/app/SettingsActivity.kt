package com.filezy.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Settings home: a list of categories (General, Interface, File list, Compression, ROOT). */
class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private var appliedKey = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Appearance.apply(this, prefs)
        appliedKey = Appearance.key(prefs)
        setContentView(R.layout.activity_settings)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.settings)

        val container = findViewById<LinearLayout>(R.id.prefContainer)
        for (p in SettingsSchema.pages) {
            val row = layoutInflater.inflate(R.layout.item_pref, container, false)
            row.findViewById<TextView>(R.id.prefTitle).text = p.title
            row.findViewById<View>(R.id.prefSummary).visibility = View.GONE
            row.setOnClickListener {
                startActivity(
                    Intent(this, SettingsPageActivity::class.java)
                        .putExtra(SettingsPageActivity.EXTRA_PAGE, p.id)
                )
            }
            container.addView(row)
        }

        val about = layoutInflater.inflate(R.layout.item_pref, container, false)
        about.findViewById<TextView>(R.id.prefTitle).text = getString(R.string.about)
        about.findViewById<TextView>(R.id.prefSummary).text = "Filezy " + Updater.installedName(this)
        about.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.app_name)
                .setMessage("Filezy " + Updater.installedName(this) + "\nBuild " + Updater.installedCode(this))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        container.addView(about)
    }

    override fun onResume() {
        super.onResume()
        if (Appearance.key(prefs) != appliedKey) recreate()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
