package com.animestream.tv.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.util.Base64
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/**
 * Local storage for a user-chosen profile avatar image (gallery/file picker or image URL).
 * Stores a center-cropped 256x256 JPEG in internal app storage so it works completely offline
 * and on low-RAM Fire TV devices without holding large bitmaps.
 */
object AvatarStore {

    private const val FILE_NAME = "profile_avatar.jpg"
    private const val TARGET_SIZE_PX = 256
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_SYNC_BASE64_CHARS = 700_000
    private const val MAX_SYNC_BYTES = 512 * 1024
    private val BASE64_RE = Regex("^[A-Za-z0-9+/]+={0,2}$")

    @Volatile
    private var cachedCircle: Bitmap? = null

    @Volatile
    private var cacheLoaded = false

    private fun avatarFile(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    fun hasCustomAvatar(context: Context): Boolean = avatarFile(context).let { it.isFile && it.length() > 0L }

    /** Last modification time of the stored avatar, or 0 when none exists. */
    fun lastModifiedAtMs(context: Context): Long {
        val file = avatarFile(context)
        return if (file.isFile && file.length() > 0L) maxOf(1L, file.lastModified()) else 0L
    }

    fun loadBytes(context: Context): ByteArray? {
        return try {
            val file = avatarFile(context)
            if (!file.isFile || file.length() <= 0L) null else file.readBytes()
        } catch (e: Exception) {
            null
        }
    }

    fun loadBase64(context: Context): String =
        loadBytes(context)?.let { Base64.encodeToString(it, Base64.NO_WRAP) }.orEmpty()

    /**
     * Applies a synced avatar snapshot. An empty string removes the local image; a non-empty
     * one must be valid Base64, within the size budget and a decodable image. Returns false
     * on invalid data so sync can report it instead of silently corrupting the profile.
     */
    fun applySyncedSnapshot(context: Context, data: String, updatedAtMs: Long): Boolean {
        return try {
            if (updatedAtMs <= 0L) return false
            if (data.length > MAX_SYNC_BASE64_CHARS) return false
            if (data.isEmpty()) {
                val file = avatarFile(context)
                if (file.exists() && !file.delete()) return false
                cachedCircle = null
                cacheLoaded = true
                return true
            }
            if (data.length % 4 != 0 || !BASE64_RE.matches(data)) return false
            val bytes = try {
                Base64.decode(data, Base64.NO_WRAP)
            } catch (e: IllegalArgumentException) {
                return false
            }
            if (bytes.isEmpty() || bytes.size > MAX_SYNC_BYTES) return false
            val current = loadBytes(context)
            if (current != null && current.contentEquals(bytes)) return true
            saveBytes(context, bytes)
        } catch (e: Exception) {
            false
        }
    }

    fun loadCircularBitmap(context: Context): Bitmap? {
        if (cacheLoaded) {
            val bmp = cachedCircle
            if (bmp == null || !bmp.isRecycled) return bmp
        }
        val file = avatarFile(context)
        val circle = if (file.exists()) {
            runCatching {
                val raw = BitmapFactory.decodeFile(file.absolutePath)
                raw?.let { toCircular(it) }.also {
                    if (raw != null && raw !== it && !raw.isRecycled) raw.recycle()
                }
            }.getOrNull()
        } else {
            null
        }
        cachedCircle = circle
        cacheLoaded = true
        return circle
    }

    suspend fun saveFromUri(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            val bytes = context.applicationContext.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > MAX_BYTES) return@withContext false
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: return@withContext false
            saveBytes(context, bytes)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    suspend fun saveFromUrl(context: Context, rawUrl: String): Boolean = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) {
            return@withContext false
        }
        try {
            val request = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", AnimeUnityApi.USER_AGENT)
                .header("Accept", "image/*,*/*;q=0.8")
                .build()
            HttpClient.base.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext false
                val body = response.body ?: return@withContext false
                if (body.contentLength() > MAX_BYTES) return@withContext false
                val bytes = body.bytes()
                if (bytes.isEmpty() || bytes.size > MAX_BYTES) return@withContext false
                saveBytes(context, bytes)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    fun clear(context: Context): Boolean {
        val file = avatarFile(context)
        val ok = !file.exists() || runCatching { file.delete() }.getOrDefault(false)
        cachedCircle = null
        cacheLoaded = true
        return ok
    }

    private fun saveBytes(context: Context, bytes: ByteArray): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        val sample = BitmapSizePolicy.calculateInSampleSize(
            bounds.outWidth, bounds.outHeight, TARGET_SIZE_PX, TARGET_SIZE_PX,
        )
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return false
        val cropped = centerCropSquare(decoded, TARGET_SIZE_PX)
        if (cropped !== decoded && !decoded.isRecycled) decoded.recycle()
        return try {
            val file = avatarFile(context)
            FileOutputStream(file).use { out ->
                cropped.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            cachedCircle = toCircular(cropped)
            cacheLoaded = true
            if (!cropped.isRecycled) cropped.recycle()
            true
        } catch (e: Exception) {
            if (!cropped.isRecycled) cropped.recycle()
            false
        }
    }

    private fun centerCropSquare(src: Bitmap, size: Int): Bitmap {
        val minDim = minOf(src.width, src.height)
        val x = (src.width - minDim) / 2
        val y = (src.height - minDim) / 2
        val square = Bitmap.createBitmap(src, x, y, minDim, minDim)
        if (minDim == size) return square
        val scaled = Bitmap.createScaledBitmap(square, size, size, true)
        if (scaled !== square && !square.isRecycled) square.recycle()
        return scaled
    }

    private fun toCircular(src: Bitmap): Bitmap {
        val size = minOf(src.width, src.height)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        canvas.drawOval(rect, paint)
        return out
    }
}
