package com.animestream.tv.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.animestream.tv.R
import com.animestream.tv.data.AnimeUnityApi
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Small dependency-free image loader: memory-only LRU cache, 3 worker threads, RGB_565
 * bitmaps subsampled to the requested width. Nothing touches the disk, which keeps old
 * TV boxes with little RAM and storage happy.
 */
object ImageLoader {

    private val cache: LruCache<String, Bitmap> =
        object : LruCache<String, Bitmap>(
            (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(16L * 1024 * 1024).toInt()
        ) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }

    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun load(view: ImageView, url: String?, reqWidthPx: Int) {
        val key = if (url.isNullOrBlank()) null else "$url|$reqWidthPx"
        view.setTag(R.id.tag_image, key)
        if (key == null) {
            view.setImageDrawable(null)
            return
        }
        val cached = cache.get(key)
        if (cached != null && !cached.isRecycled) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        pool.execute {
            val bmp = try {
                fetch(url!!, reqWidthPx)
            } catch (t: Throwable) {
                null
            }
            if (bmp != null) cache.put(key, bmp)
            main.post {
                if (view.getTag(R.id.tag_image) == key) {
                    if (bmp != null) view.setImageBitmap(bmp) else view.setImageDrawable(null)
                }
            }
        }
    }

    private fun fetch(url: String, reqWidth: Int): Bitmap? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", AnimeUnityApi.USER_AGENT)
            setRequestProperty("Accept", "image/*,*/*;q=0.8")
        }
        try {
            if (conn.responseCode !in 200..299) return null
            if (conn.contentLength > 8 * 1024 * 1024) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            if (reqWidth > 0 && bounds.outWidth > 0) {
                while (bounds.outWidth / (sample * 2) >= reqWidth) sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (t: Throwable) {
            return null
        } finally {
            conn.disconnect()
        }
    }
}
