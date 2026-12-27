package com.pulsetv.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ReconnectBackoffTest {
    @Test
    fun capsExponentialGrowthWithoutOverflow() {
        val backoff = ReconnectBackoff(baseDelayMs = 300L, maxDelayMs = 10_000L, randomFraction = { 1.0 })
        assertEquals(300L, backoff.capForAttempt(0))
        assertEquals(600L, backoff.capForAttempt(1))
        assertEquals(1_200L, backoff.capForAttempt(2))
        assertEquals(2_400L, backoff.capForAttempt(3))
        assertEquals(4_800L, backoff.capForAttempt(4))
        assertEquals(9_600L, backoff.capForAttempt(5))
        assertEquals(10_000L, backoff.capForAttempt(6))
        assertEquals(10_000L, backoff.capForAttempt(100))
    }

    @Test
    fun appliesFullJitterBoundsAndResetsAttemptCounter() {
        var fraction = 0.0
        val backoff = ReconnectBackoff(baseDelayMs = 300L, maxDelayMs = 10_000L, randomFraction = { fraction })

        assertEquals(0L, backoff.nextDelayMs())
        assertEquals(1, backoff.currentAttempt)

        fraction = 0.5
        assertEquals(300L, backoff.nextDelayMs())
        assertEquals(2, backoff.currentAttempt)

        fraction = 1.0
        assertEquals(1_200L, backoff.nextDelayMs())
        assertEquals(3, backoff.currentAttempt)

        backoff.reset()
        assertEquals(0, backoff.currentAttempt)
        assertEquals(300L, backoff.nextDelayMs())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveBaseDelay() {
        ReconnectBackoff(baseDelayMs = 0L, maxDelayMs = 1_000L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMaxDelayBelowBaseDelay() {
        ReconnectBackoff(baseDelayMs = 500L, maxDelayMs = 100L)
    }
}
