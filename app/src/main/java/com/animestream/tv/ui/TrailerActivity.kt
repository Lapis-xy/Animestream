package com.animestream.tv.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import com.animestream.tv.databinding.ActivityTrailerBinding
import com.animestream.tv.util.tvFocus

/**
 * Best-effort YouTube trailer: loads the no-cookie embed in a WebView. If the embed fails
 * (common on Fire OS 5's old WebView) an error panel offers to open the video with an
 * external app (SmartTube, YouTube, browser) through Intent.ACTION_VIEW.
 */
class TrailerActivity : ComponentActivity() {

    private lateinit var b: ActivityTrailerBinding
    private var videoId: String = ""
    private var failed = false
    private var destroyed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityTrailerBinding.inflate(layoutInflater)
        setContentView(b.root)

        videoId = intent.getStringExtra(EXTRA_VIDEO_ID).orEmpty()
        if (videoId.isBlank()) {
            finish()
            return
        }
        b.btnOpenExternal.tvFocus(1.05f, false)
        b.btnOpenExternal.setOnClickListener { openExternally() }

        b.webView.setBackgroundColor(Color.BLACK)
        b.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        // Keep the API 23 callback in its own class: on API 22 the verifier must not see
        // android.webkit.WebResourceError in this activity's method signatures.
        b.webView.webViewClient = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Api23Client()
        } else {
            LegacyClient()
        }
        b.webView.webChromeClient = WebChromeClient()
        b.webView.loadUrl(
            "https://www.youtube-nocookie.com/embed/$videoId?autoplay=1&playsinline=1&rel=0&modestbranding=1"
        )
    }

    private open inner class LegacyClient : WebViewClient() {
        @Deprecated("Deprecated in Java")
        override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
            if (!destroyed) showFallback()
        }
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private inner class Api23Client : WebViewClient() {
        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            if (!destroyed && (request == null || request.isForMainFrame)) showFallback()
        }

        override fun onReceivedHttpError(
            view: WebView?,
            request: WebResourceRequest?,
            errorResponse: WebResourceResponse?,
        ) {
            if (!destroyed && request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                showFallback()
            }
        }
    }

    private fun showFallback() {
        if (failed || destroyed) return
        failed = true
        runCatching { b.webView.stopLoading() }
        b.webView.visibility = View.INVISIBLE
        b.errorPanel.visibility = View.VISIBLE
        b.tvTrailerError.text =
            "Questo dispositivo non riesce a riprodurre il trailer qui (WebView troppo vecchia o video non incorporabile)."
        b.btnOpenExternal.requestFocus()
    }

    private fun openExternally() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$videoId"))
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(
                this,
                "Nessuna app installata per aprire il trailer (installa SmartTube o YouTube).",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun onDestroy() {
        destroyed = true
        if (::b.isInitialized) {
            runCatching { b.webView.stopLoading() }
            b.webView.loadUrl("about:blank")
            b.webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_VIDEO_ID = "videoId"

        fun start(context: Context, youtubeVideoId: String) {
            context.startActivity(
                Intent(context, TrailerActivity::class.java).putExtra(EXTRA_VIDEO_ID, youtubeVideoId)
            )
        }
    }
}
