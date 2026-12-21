package com.animestream.tv.util

/** Pure memory rules for the image cache and bitmap decoding. */
object ImageCachePolicy {
    const val MIN_BYTES = 16 * 1024 * 1024
    const val MAX_BYTES = 64 * 1024 * 1024

    /**
     * 1/8 of the heap available to the app, with a 16 MB floor (small legacy heaps still
     * need a working cache) and a 64 MB cap (no point keeping more on a TV).
     * [memoryClassMb] comes from `ActivityManager.getMemoryClass()`; when it is unknown
     * (0) [fallbackHeapBytes] is used.
     */
    fun cacheSizeBytes(memoryClassMb: Int, fallbackHeapBytes: Long = 0L): Int {
        val heapBytes = if (memoryClassMb > 0) memoryClassMb.toLong() * 1024L * 1024L else fallbackHeapBytes
        if (heapBytes <= 0L) return MIN_BYTES
        return (heapBytes / 8L).coerceIn(MIN_BYTES.toLong(), MAX_BYTES.toLong()).toInt()
    }
}

/** Pure bitmap subsampling: never decode more pixels than the target ImageView can show. */
object BitmapSizePolicy {

    /**
     * Largest power of two such that both sampled dimensions still cover the requested
     * width/height. A zero request dimension means "no constraint on that axis".
     */
    fun calculateInSampleSize(srcWidth: Int, srcHeight: Int, reqWidth: Int, reqHeight: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0) return 1
        if (reqWidth <= 0 && reqHeight <= 0) return 1
        var sample = 1
        while (true) {
            val next = sample * 2
            val widthOk = reqWidth <= 0 || srcWidth / next >= reqWidth
            val heightOk = reqHeight <= 0 || srcHeight / next >= reqHeight
            if (widthOk && heightOk) sample = next else break
        }
        return sample
    }
}

data class BufferProfile(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForRebufferMs: Int,
    val targetBufferBytes: Int,
)

/**
 * Adaptive ExoPlayer buffer:
 *  - conservative 15–30 s / 24 MB on devices with less than 2 GB of RAM (Fire TV Stick 1st/2nd gen);
 *  - 45–60 s / 64 MB on devices with >= 2 GB of RAM so 1080p streams do not stall.
 */
object PlayerBufferPolicy {
    const val HIGH_MEMORY_THRESHOLD_BYTES = 2L * 1024L * 1024L * 1024L

    val CONSERVATIVE = BufferProfile(
        minBufferMs = 15_000,
        maxBufferMs = 30_000,
        bufferForPlaybackMs = 2_500,
        bufferForRebufferMs = 5_000,
        targetBufferBytes = 24 * 1024 * 1024,
    )

    val HIGH_MEMORY = BufferProfile(
        minBufferMs = 45_000,
        maxBufferMs = 60_000,
        bufferForPlaybackMs = 2_500,
        bufferForRebufferMs = 5_000,
        targetBufferBytes = 64 * 1024 * 1024,
    )

    fun profileForRam(totalRamBytes: Long): BufferProfile =
        if (totalRamBytes >= HIGH_MEMORY_THRESHOLD_BYTES) HIGH_MEMORY else CONSERVATIVE
}
