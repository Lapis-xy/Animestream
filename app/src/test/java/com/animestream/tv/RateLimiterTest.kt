package com.animestream.tv

import com.animestream.tv.data.RetryPolicy
import com.animestream.tv.data.TokenBucketRateLimiter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RateLimiterTest {

    @Test
    fun burstIsImmediateThenRefillsAtTheConfiguredInterval() = runTest {
        val limiter = TokenBucketRateLimiter(
            capacity = 2,
            refillIntervalMs = 1_000L,
            clockMs = { testScheduler.currentTime },
        )
        limiter.acquire()
        limiter.acquire()
        assertEquals(0L, testScheduler.currentTime)

        limiter.acquire()
        assertEquals(1_000L, testScheduler.currentTime)

        limiter.acquire()
        assertEquals(2_000L, testScheduler.currentTime)
    }

    @Test
    fun penaltyEmptiesTheBucketAndBlocksUntilItExpires() = runTest {
        val limiter = TokenBucketRateLimiter(
            capacity = 4,
            refillIntervalMs = 1_000L,
            clockMs = { testScheduler.currentTime },
        )
        limiter.acquire()
        limiter.penalize(5_000L)
        limiter.acquire()
        assertEquals(5_000L, testScheduler.currentTime)
    }

    @Test
    fun zeroOrNegativePenaltyIsIgnored() = runTest {
        val limiter = TokenBucketRateLimiter(
            capacity = 1,
            refillIntervalMs = 1_000L,
            clockMs = { testScheduler.currentTime },
        )
        limiter.acquire()
        limiter.penalize(0L)
        limiter.acquire()
        assertEquals(1_000L, testScheduler.currentTime)
    }
}

class RetryPolicyTest {

    @Test
    fun retryAfterIsHonouredAndClampedToTheCap() {
        assertEquals(7_000L, RetryPolicy.retryDelayMs(0, 7_000L))
        assertEquals(60_000L, RetryPolicy.retryDelayMs(0, 10_000_000L))
        assertEquals(1_000L, RetryPolicy.retryDelayMs(0, 10L))
    }

    @Test
    fun missingRetryAfterFallsBackToExponentialBackoff() {
        assertEquals(2_000L, RetryPolicy.retryDelayMs(0, 0L))
        assertEquals(4_000L, RetryPolicy.retryDelayMs(1, 0L))
        assertEquals(8_000L, RetryPolicy.retryDelayMs(2, 0L))
        assertEquals(32_000L, RetryPolicy.retryDelayMs(4, 0L))
        assertEquals(60_000L, RetryPolicy.retryDelayMs(5, 0L))
        assertEquals(60_000L, RetryPolicy.retryDelayMs(50, 0L))
    }
}
