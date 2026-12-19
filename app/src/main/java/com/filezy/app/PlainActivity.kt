package com.filezy.app

import android.content.res.ColorStateList
import android.os.Bundle
import android.util.TypedValue
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Base for the small tool screens (hex viewer, SQLite viewer, web server, automation...): the app theme, a toolbar with a
 * back arrow and an empty [content] frame. The screen itself is built in code, like the Drive backup screen.
 */
abstract class PlainActivity : AppCompatActivity() {

    protected lateinit var prefs: Prefs
    protected lateinit var content: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Appearance.apply(this, prefs)
        setContentView(R.layout.activity_plain)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        content = findViewById(R.id.plainContent)
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    protected fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    protected fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    protected fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    protected fun attrColor(attr: Int): Int {
        val tv = TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
    }

    protected fun attrColors(attr: Int): ColorStateList {
        val tv = TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) {
            ContextCompat.getColorStateList(this, tv.resourceId) ?: ColorStateList.valueOf(tv.data)
        } else {
            ColorStateList.valueOf(tv.data)
        }
    }

    protected fun showError(t: Throwable) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.failed)
            .setMessage(t.message ?: t.javaClass.simpleName)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    protected fun showMessage(title: String, message: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
