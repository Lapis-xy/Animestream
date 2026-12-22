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
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.FileOutputStream

/**
 * Local storage for a user-chosen profile avatar image (gallery/file picker or image URL).
 * Stores a center-cropped 256x256 JPEG in internal app storage for offline use, and includes it
 * in the account snapshot when cloud sync is enabled.
 */
object AvatarStore {

    private const val FILE_NAME = "profile_avatar.jpg"
    private const val TARGET_SIZE_PX = 256
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_SYNC_BYTES = 512 * 1024
    private const val PREFS = "anime_stream_avatar"
    private const val KEY_UPDATED_AT = "updated_at_v1"

    @Volatile
    private var cachedCircle: Bitmap? = null

    @Volatile
    private var cacheLoaded = false

    private fun avatarFile(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasCustomAvatar(context: Context): Boolean = avatarFile(context).exists()

    fun snapshotBase64(context: Context): String =
        runCatching { avatarFile(context).takeIf { it.isFile }?.readBytes()?.toByteString()?.base64().orEmpty() }
            .getOrDefault("")

    fun updatedAtMs(context: Context): Long {
        val stored = prefs(context).getLong(KEY_UPDATED_AT, 0L)
        if (stored > 0L) return stored
        val file = avatarFile(context)
        if (!file.isFile) return 0L
        val modifiedAt = file.lastModified().coerceAtLeast(1L)
        prefs(context).edit().putLong(KEY_UPDATED_AT, modifiedAt).apply()
        return modifiedAt
    }

    fun applySyncedAvatar(context: Context, data: String, updatedAtMs: Long): Boolean {
        if (updatedAtMs <= 0L) return false
        val file = avatarFile(context)
        val currentData = snapshotBase64(context)
        val currentUpdatedAt = updatedAtMs(context)
        if (updatedAtMs < currentUpdatedAt || (updatedAtMs == currentUpdatedAt && data == currentData)) {
            return true
        }
        if (data.isBlank()) {
            if (file.exists() && !file.delete()) return false
            cachedCircle = null
            cacheLoaded = true
            prefs(context).edit().putLong(KEY_UPDATED_AT, updatedAtMs).apply()
            return true
        }
        if (data.length > MAX_SYNC_BYTES * 4 / 3 + 8) return false
        val bytes = data.decodeBase64()?.toByteArray() ?: return false
        if (bytes.isEmpty() || bytes.size > MAX_SYNC_BYTES) return false
        return saveBytes(context, bytes, updatedAtMs)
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

    fun clear(context: Context) {
        runCatching { avatarFile(context).delete() }
        cachedCircle = null
        cacheLoaded = true
        val revision = maxOf(System.currentTimeMillis(), updatedAtMs(context) + 1L)
        prefs(context).edit().putLong(KEY_UPDATED_AT, revision).apply()
    }

    private fun saveBytes(context: Context, bytes: ByteArray, syncedAtMs: Long? = null): Boolean {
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
            val revision = syncedAtMs ?: maxOf(System.currentTimeMillis(), updatedAtMs(context) + 1L)
            prefs(context).edit().putLong(KEY_UPDATED_AT, revision).apply()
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
