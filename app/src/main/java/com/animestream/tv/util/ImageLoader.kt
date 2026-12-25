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
 * (1/8 of `getMemoryClass()`, 16–64 MB), 2 worker threads (legacy TV boxes have 2 cores),
 * RGB_565 bitmaps subsampled on the real target size (poster vs hero banner).
 *
 * Requests for the same URL + target size are de-duplicated: several rows showing the same
 * poster share one download. Recycled views detach from the shared fetch and the OkHttp
 * call is cancelled as soon as no view is waiting for it, so fast D-pad scrolling does not
 * waste bandwidth or CPU.
 */
object ImageLoader {

    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

    @Volatile
    private var cacheRef: LruCache<String, Bitmap>? = null

    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    /** key -> in-flight download; guarded by synchronized(inFlight). */
    private val inFlight = HashMap<String, SharedFetch>()

    private class ImageRequest(val view: ImageView) {
        @Volatile
        var cancelled = false

        @Volatile
        var shared: SharedFetch? = null
    }

    private class SharedFetch(val key: String) {
        @Volatile
        var call: okhttp3.Call? = null

        @Volatile
        var cancelled = false

        // The following fields are guarded by synchronized(this).
        var done = false
        var result: Bitmap? = null
        val waiters = ArrayList<ImageRequest>()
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
        // Detach any previous request bound to this view before binding the new one.
        (view.getTag(R.id.tag_image) as? ImageRequest)?.let { detach(it) }
        val key = if (url.isNullOrBlank()) null else keyFor(url, target.first, target.second)
        if (key == null) {
            view.setTag(R.id.tag_image, null)
            view.setImageDrawable(null)
            return
        }
        val cached = cache().get(key)
        if (cached != null && !cached.isRecycled) {
            view.setTag(R.id.tag_image, null)
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        val request = ImageRequest(view)
        view.setTag(R.id.tag_image, request)
        attach(request, sharedFetch(key, url!!, target.first, target.second))
    }

    /**
     * Warms the memory cache for an image that is about to be shown (e.g. the next hero
     * banner). Uses the same in-flight de-duplication as [load]; never touches a view.
     */
    fun preload(url: String?, reqWidthPx: Int, reqHeightPx: Int) {
        if (url.isNullOrBlank() || reqWidthPx <= 0 || reqHeightPx <= 0) return
        val key = keyFor(url, reqWidthPx, reqHeightPx)
        val cached = cache().get(key)
        if (cached != null && !cached.isRecycled) return
        sharedFetch(key, url, reqWidthPx, reqHeightPx)
    }

    /** Cancels the request for a view that is being recycled or detached. */
    fun cancel(view: ImageView) {
        (view.getTag(R.id.tag_image) as? ImageRequest)?.let { detach(it) }
        view.setTag(R.id.tag_image, null)
    }

    // ------------------------------------------------------------------ // IN-FLIGHT DEDUPE

    private fun keyFor(url: String, width: Int, height: Int): String = "$url|${width}x$height"

    private fun sharedFetch(key: String, url: String, width: Int, height: Int): SharedFetch {
        synchronized(inFlight) {
            val existing = inFlight[key]
            if (existing != null && !existing.cancelled) return existing
            val shared = SharedFetch(key)
            inFlight[key] = shared
            pool.execute { runFetch(shared, url, width, height) }
            return shared
        }
    }

    private fun attach(request: ImageRequest, shared: SharedFetch) {
        var deliverNow = false
        var result: Bitmap? = null
        synchronized(shared) {
            request.shared = shared
            if (shared.done) {
                deliverNow = true
                result = shared.result
            } else {
                shared.waiters.add(request)
            }
        }
        if (deliverNow) deliver(request, result)
    }

    private fun detach(request: ImageRequest) {
        request.cancelled = true
        val shared = request.shared ?: return
        var cancelCall = false
        synchronized(shared) {
            shared.waiters.remove(request)
            if (!shared.done && shared.waiters.isEmpty()) {
                shared.cancelled = true
                cancelCall = true
            }
        }
        if (cancelCall) {
            shared.call?.cancel()
            synchronized(inFlight) {
                if (inFlight[shared.key] === shared) inFlight.remove(shared.key)
            }
        }
    }

    private fun runFetch(shared: SharedFetch, url: String, width: Int, height: Int) {
        if (shared.cancelled) {
            finish(shared, null)
            return
        }
        val bmp = try {
            fetch(url, width, height, shared)
        } catch (t: Throwable) {
            null
        }
        if (bmp != null && !shared.cancelled) cache().put(shared.key, bmp)
        finish(shared, if (shared.cancelled) null else bmp)
    }

    private fun finish(shared: SharedFetch, bitmap: Bitmap?) {
        synchronized(inFlight) {
            if (inFlight[shared.key] === shared) inFlight.remove(shared.key)
        }
        val waiters: List<ImageRequest>
        synchronized(shared) {
            shared.done = true
            shared.result = bitmap
            waiters = ArrayList(shared.waiters)
            shared.waiters.clear()
        }
        for (waiter in waiters) deliver(waiter, bitmap)
    }

    private fun deliver(request: ImageRequest, bitmap: Bitmap?) {
        main.post {
            if (!request.cancelled && request.view.getTag(R.id.tag_image) === request) {
                if (bitmap != null && !bitmap.isRecycled) request.view.setImageBitmap(bitmap)
                else request.view.setImageDrawable(null)
            }
        }
    }

    // ------------------------------------------------------------------ // FETCH

    private fun resolveTarget(view: ImageView, reqWidthPx: Int, reqHeightPx: Int): Pair<Int, Int> {
        var w = reqWidthPx
        var h = reqHeightPx
        if (w <= 0) w = if (view.width > 0) view.width else view.layoutParams?.width?.takeIf { it > 0 } ?: 0
        if (h <= 0) h = if (view.height > 0) view.height else view.layoutParams?.height?.takeIf { it > 0 } ?: 0
        return w.coerceAtLeast(0) to h.coerceAtLeast(0)
    }

    private fun fetch(url: String, reqWidth: Int, reqHeight: Int, shared: SharedFetch): Bitmap? {
        val call = HttpClient.base.newCall(
            Request.Builder()
                .url(url)
                .header("User-Agent", AnimeUnityApi.USER_AGENT)
                .header("Accept", "image/*,*/*;q=0.8")
                .build()
        )
        shared.call = call
        if (shared.cancelled) {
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
