package com.animestream.tv.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Adaptive token bucket: a short burst is allowed immediately (opening a detail page needs
 * header + first page + trailer), then requests are paced to one every [refillIntervalMs].
 * Unlike a fixed delay, callers do not pay the interval when the bucket still has tokens.
 */
class TokenBucketRateLimiter(
    private val capacity: Int = 8,
    private val refillIntervalMs: Long = 1050L,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
        require(refillIntervalMs > 0) { "refillIntervalMs must be > 0" }
    }

    private val lock = Mutex()
    private var tokens = capacity.toDouble()
    private var lastRefillMs = clockMs()
    private var blockedUntilMs = 0L

    suspend fun acquire() {
        while (true) {
            val waitMs = lock.withLock {
                val now = clockMs()
                refill(now)
                when {
                    now < blockedUntilMs -> blockedUntilMs - now
                    tokens >= 1.0 -> {
                        tokens -= 1.0
                        0L
                    }
                    else -> {
                        val missing = 1.0 - tokens
                        (missing * refillIntervalMs).toLong().coerceAtLeast(1L)
                    }
                }
            }
            if (waitMs <= 0L) return
            delay(waitMs)
        }
    }

    /** Called after a 429: empties the bucket and makes every caller wait for [durationMs]. */
    suspend fun penalize(durationMs: Long) {
        if (durationMs <= 0L) return
        lock.withLock {
            val now = clockMs()
            tokens = 0.0
            lastRefillMs = now
            val until = now + durationMs
            if (until > blockedUntilMs) blockedUntilMs = until
        }
    }

    private fun refill(now: Long) {
        if (now <= lastRefillMs) return
        val added = (now - lastRefillMs).toDouble() / refillIntervalMs
        if (added > 0) {
            tokens = (tokens + added).coerceAtMost(capacity.toDouble())
            lastRefillMs = now
        }
    }
}

object RetryPolicy {
    /**
     * Honours `Retry-After` when the server sends a usable value, otherwise doubles the wait
     * on each consecutive 429 (2s, 4s, 8s, … capped at [maxMs]).
     */
    fun retryDelayMs(
        attempt: Int,
        retryAfterMs: Long,
        baseMs: Long = 2_000L,
        maxMs: Long = 60_000L,
    ): Long {
        if (retryAfterMs > 0L) return retryAfterMs.coerceIn(1_000L, maxMs)
        val shift = attempt.coerceIn(0, 10)
        val exp = baseMs shl shift
        return if (exp > maxMs || exp <= 0L) maxMs else exp
    }
}
