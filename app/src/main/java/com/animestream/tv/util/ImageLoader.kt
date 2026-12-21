package com.animestream.tv.util

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.animestream.tv.R
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.HttpClient
import okhttp3.Request
import java.util.concurrent.Executors

/**
 * Small dependency-free image loader: memory-only LRU cache sized from the device heap
 * (1/8 of `getMemoryClass()`, 16–64 MB), 3 worker threads, RGB_565 bitmaps subsampled on
 * the real target size (poster vs hero banner). Recycled views cancel their in-flight
 * OkHttp call so fast D-pad scrolling does not waste bandwidth or CPU.
 */
object ImageLoader {

    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

    @Volatile
    private var cacheRef: LruCache<String, Bitmap>? = null

    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    private class ImageRequest {
        @Volatile
        var cancelled = false

        @Volatile
        var call: okhttp3.Call? = null
    }

    /** Called from Application.onCreate with the RAM-derived cache size. */
    fun init(context: Context) {
        if (cacheRef != null) return
        val memoryClass = try {
            val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.memoryClass ?: 0
        } catch (t: Throwable) {
            0
        }
        val bytes = ImageCachePolicy.cacheSizeBytes(memoryClass, Runtime.getRuntime().maxMemory())
        synchronized(this) {
            if (cacheRef == null) cacheRef = createCache(bytes)
        }
    }

    private fun cache(): LruCache<String, Bitmap> {
        cacheRef?.let { return it }
        synchronized(this) {
            cacheRef?.let { return it }
            val bytes = ImageCachePolicy.cacheSizeBytes(0, Runtime.getRuntime().maxMemory())
            return createCache(bytes).also { cacheRef = it }
        }
    }

    private fun createCache(maxBytes: Int): LruCache<String, Bitmap> =
        object : LruCache<String, Bitmap>(maxBytes) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }

    /**
     * Loads [url] into [view]. [reqWidthPx] x [reqHeightPx] describe the real on-screen
     * target; missing dimensions fall back to the view's measured size.
     */
    fun load(view: ImageView, url: String?, reqWidthPx: Int = 0, reqHeightPx: Int = 0) {
        val target = resolveTarget(view, reqWidthPx, reqHeightPx)
        // A new URL on the same view makes the previous in-flight download useless.
        (view.getTag(R.id.tag_image) as? ImageRequest)?.let {
            it.cancelled = true
            it.call?.cancel()
        }
        val key = if (url.isNullOrBlank()) null else "$url|${target.first}x${target.second}"
        val request = ImageRequest()
        // Replacing the tag also makes any older request for this view stale.
        view.setTag(R.id.tag_image, request)
        if (key == null) {
            view.setImageDrawable(null)
            return
        }
        val cached = cache().get(key)
        if (cached != null && !cached.isRecycled) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        pool.execute {
            if (request.cancelled) return@execute
            val bmp = try {
                fetch(url!!, target.first, target.second, request)
            } catch (t: Throwable) {
                null
            }
            if (bmp != null && !request.cancelled) cache().put(key, bmp)
            main.post {
                if (!request.cancelled && view.getTag(R.id.tag_image) === request) {
                    if (bmp != null && !bmp.isRecycled) view.setImageBitmap(bmp) else view.setImageDrawable(null)
                }
            }
        }
    }

    /** Cancels the request for a view that is being recycled or detached. */
    fun cancel(view: ImageView) {
        (view.getTag(R.id.tag_image) as? ImageRequest)?.let {
            it.cancelled = true
            it.call?.cancel()
        }
        view.setTag(R.id.tag_image, null)
    }

    private fun resolveTarget(view: ImageView, reqWidthPx: Int, reqHeightPx: Int): Pair<Int, Int> {
        var w = reqWidthPx
        var h = reqHeightPx
        if (w <= 0) w = if (view.width > 0) view.width else view.layoutParams?.width?.takeIf { it > 0 } ?: 0
        if (h <= 0) h = if (view.height > 0) view.height else view.layoutParams?.height?.takeIf { it > 0 } ?: 0
        return w.coerceAtLeast(0) to h.coerceAtLeast(0)
    }

    private fun fetch(url: String, reqWidth: Int, reqHeight: Int, request: ImageRequest): Bitmap? {
        val call = HttpClient.base.newCall(
            Request.Builder()
                .url(url)
                .header("User-Agent", AnimeUnityApi.USER_AGENT)
                .header("Accept", "image/*,*/*;q=0.8")
                .build()
        )
        request.call = call
        if (request.cancelled) {
            call.cancel()
            return null
        }
        call.execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentLength() > MAX_IMAGE_BYTES) return null
            val bytes = body.bytes()
            if (bytes.size > MAX_IMAGE_BYTES) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val sample = BitmapSizePolicy.calculateInSampleSize(
                bounds.outWidth, bounds.outHeight, reqWidth, reqHeight,
            )
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
    }
}
