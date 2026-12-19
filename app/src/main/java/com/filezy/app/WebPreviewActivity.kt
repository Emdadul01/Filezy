package com.filezy.app

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.activity.OnBackPressedCallback

/**
 * Shows the website that the built-in server serves, inside Filezy (a WebView). Only the local address is opened here;
 * links to other sites go to the normal browser.
 */
class WebPreviewActivity : PlainActivity() {

    private lateinit var web: WebView
    private lateinit var bar: ProgressBar

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!WebHost.running) {
            toast(R.string.web_not_running)
            finish()
            return
        }
        title = WebHost.root?.name ?: getString(R.string.web_title)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        web = WebView(this)
        box.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))
        box.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(box)

        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                val host = u.host ?: ""
                if (host == "127.0.0.1" || host == "localhost") return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                } catch (e: Exception) {
                    toast(R.string.no_app)
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String?) {
                bar.visibility = android.view.View.GONE
                val t = view.title
                if (!t.isNullOrEmpty() && !t.startsWith("127.0.0.1")) supportActionBar?.subtitle = t
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                bar.progress = newProgress
                bar.visibility = if (newProgress < 100) android.view.View.VISIBLE else android.view.View.GONE
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
        web.loadUrl(WebHost.localUrl())
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.refresh)
        menu.add(0, 2, 1, R.string.web_open_browser)
        menu.add(0, 3, 2, R.string.web_server_screen)
        menu.add(0, 4, 3, R.string.web_stop)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> web.reload()
            2 -> try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WebHost.localUrl())))
            } catch (e: Exception) {
                toast(R.string.no_app)
            }
            3 -> startActivity(Intent(this, HttpServerActivity::class.java))
            4 -> {
                WebHost.shutdown(this)
                finish()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        super.onDestroy()
    }
}
