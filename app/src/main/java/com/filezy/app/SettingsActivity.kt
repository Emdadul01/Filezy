package com.filezy.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Settings home: the theme switch and a card with the categories. */
class SettingsActivity : AppCompatActivity() {
    private companion object {
        var themeFade = false
    }


    private lateinit var prefs: Prefs
    private var appliedKey = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        appliedKey = Appearance.key(prefs)
        setContentView(R.layout.activity_settings)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.settings)
        if (themeFade) {
            themeFade = false
            val content = findViewById<android.view.View>(android.R.id.content)
            content.alpha = 0f
            content.animate().alpha(1f).setDuration(320).start()
        }

        Segments(
            findViewById(R.id.themeSeg),
            listOf(getString(R.string.theme_system), getString(R.string.theme_light), getString(R.string.theme_dark)),
            3,
            prefs.themeMode
        ) { mode ->
            // let the slide finish, then change the theme with a fade
            findViewById<android.view.View>(R.id.themeSeg).postDelayed({
                prefs.themeMode = mode
                appliedKey = Appearance.key(prefs)
                themeFade = true
                Appearance.applyNightMode(prefs)
            }, 290)
        }

        val container = findViewById<LinearLayout>(R.id.prefContainer)
        container.clipToOutline = true
        for (p in SettingsSchema.pages) {
            val (icon, color) = when (p.id) {
                "general" -> R.drawable.ic_sliders to R.color.fz_accent
                "interface" -> R.drawable.ic_view_mode to R.color.fz_vid
                "filelist" -> R.drawable.ic_files to R.color.fz_aud
                "compression" -> R.drawable.ic_archive to R.color.fz_arc
                "tools" -> R.drawable.ic_view to R.color.fz_doc
                "updates" -> R.drawable.ic_update to R.color.fz_img
                else -> R.drawable.ic_shield to R.color.fz_apk
            }
            val row = categoryRow(container, p.title, icon, color)
            row.findViewById<View>(R.id.prefSummary).visibility = View.GONE
            row.setOnClickListener {
                startActivity(
                    Intent(this, SettingsPageActivity::class.java)
                        .putExtra(SettingsPageActivity.EXTRA_PAGE, p.id)
                )
            }
            container.addView(row)
        }

        val about = categoryRow(container, getString(R.string.about), R.drawable.ic_info, R.color.fz_muted)
        about.findViewById<TextView>(R.id.prefSummary).text = "Filezy " + Updater.installedName(this)
        about.findViewById<View>(R.id.prefDivider).visibility = View.GONE
        about.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.app_name)
                .setMessage("Filezy " + Updater.installedName(this) + "\nBuild " + Updater.installedCode(this))
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton("Licenses") { _, _ -> showLicenses() }
                .setNegativeButton("Privacy policy") { _, _ ->
                    val url = "https://github.com/" + Updater.REPO + "/blob/main/PRIVACY.md"
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                }
                .show()
        }
        container.addView(about)
    }

    private fun showLicenses() {
        val names = assets.list("licenses")?.sorted()?.toTypedArray() ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle("Open-source licenses")
            .setItems(names) { _, i ->
                val text = assets.open("licenses/" + names[i]).bufferedReader().use { it.readText() }
                MaterialAlertDialogBuilder(this)
                    .setTitle(names[i])
                    .setMessage(text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            .show()
    }

    private fun categoryRow(parent: LinearLayout, title: String, icon: Int, color: Int): View {
        val row = layoutInflater.inflate(R.layout.item_pref, parent, false)
        row.findViewById<TextView>(R.id.prefTitle).text = title
        val image = row.findViewById<ImageView>(R.id.prefIcon)
        image.setImageResource(icon)
        image.setColorFilter(ContextCompat.getColor(this, color))
        image.visibility = View.VISIBLE
        row.findViewById<View>(R.id.prefChevron).visibility = View.VISIBLE
        return row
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
