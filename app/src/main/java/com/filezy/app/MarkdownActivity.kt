package com.filezy.app

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import java.io.File
import kotlin.concurrent.thread

/** Markdown viewer (rendered with a small built-in converter, JavaScript is off). */
class MarkdownActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this, Prefs(this))
        setContentView(R.layout.activity_markdown)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val file = File(intent.getStringExtra(EXTRA_PATH) ?: "")
        title = file.name
        val web = findViewById<WebView>(R.id.web)
        web.settings.javaScriptEnabled = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri: Uri = request.url
                val scheme = uri.scheme ?: ""
                if (scheme == "http" || scheme == "https" || scheme == "mailto") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (e: Exception) {
                        Toast.makeText(this@MarkdownActivity, R.string.no_app, Toast.LENGTH_SHORT).show()
                    }
                }
                return true
            }
        }
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        thread {
            val md = try {
                if (file.length() > 3L * 1024 * 1024) file.readText().take(3 * 1024 * 1024) else file.readText()
            } catch (e: Exception) {
                ""
            }
            val html = MarkdownConverter.toHtml(md, dark)
            runOnUiThread { web.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null) }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
