package com.animestream.tv.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import com.animestream.tv.databinding.ActivityTrailerBinding

/**
 * Best-effort YouTube trailer: loads the no-cookie embed in a WebView. If the device's
 * WebView is too old to play it, Back simply returns to the anime page.
 */
class TrailerActivity : ComponentActivity() {

    private lateinit var b: ActivityTrailerBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityTrailerBinding.inflate(layoutInflater)
        setContentView(b.root)

        val videoId = intent.getStringExtra(EXTRA_VIDEO_ID)
        if (videoId.isNullOrBlank()) {
            finish()
            return
        }
        b.webView.setBackgroundColor(Color.BLACK)
        b.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        b.webView.webViewClient = WebViewClient()
        b.webView.webChromeClient = WebChromeClient()
        b.webView.loadUrl(
            "https://www.youtube-nocookie.com/embed/$videoId?autoplay=1&playsinline=1&rel=0&modestbranding=1"
        )
    }

    override fun onDestroy() {
        if (::b.isInitialized) {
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
