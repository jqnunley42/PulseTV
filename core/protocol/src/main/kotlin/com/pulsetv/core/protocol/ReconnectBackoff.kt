package com.pulsetv.core.protocol

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.random.Random

private const val DEFAULT_BASE_DELAY_MS = 300L
private const val DEFAULT_MAX_DELAY_MS = 10_000L
private const val MAX_EXPONENT_SHIFT = 30

/**
 * Exponential backoff with full jitter for reconnecting Remote v2 sessions.
 *
 * For zero-based attempt `n`, the cap is `min(maxDelayMs, baseDelayMs * 2^n)` and the returned delay
 * is sampled from `[0, cap]` using [randomFraction].
 */
class ReconnectBackoff(
    val baseDelayMs: Long = DEFAULT_BASE_DELAY_MS,
    val maxDelayMs: Long = DEFAULT_MAX_DELAY_MS,
    private val randomFraction: () -> Double = { Random.nextDouble() }
) {
    private val attemptCounter = AtomicInteger(0)

    init {
        require(baseDelayMs > 0L) { "baseDelayMs must be positive" }
        require(maxDelayMs >= baseDelayMs) { "maxDelayMs must be >= baseDelayMs" }
    }

    /** Number of delays issued since construction or the last [reset]. */
    val currentAttempt: Int
        get() = attemptCounter.get()

    /** Computes the next jittered delay in milliseconds and advances the attempt counter. */
    fun nextDelayMs(): Long {
        val attempt = attemptCounter.getAndIncrement()
        return delayForAttempt(attempt)
    }

    /** Computes the overflow-safe exponential cap in milliseconds for zero-based [attempt]. */
    fun capForAttempt(attempt: Int): Long {
        require(attempt >= 0) { "attempt must be non-negative" }
        val shift = min(attempt, MAX_EXPONENT_SHIFT)
        val multiplier = 1L shl shift
        return if (multiplier > maxDelayMs / baseDelayMs) {
            maxDelayMs
        } else {
            min(maxDelayMs, baseDelayMs * multiplier)
        }
    }

    /** Computes a jittered delay in `[0, capForAttempt(attempt)]` without mutating state. */
    fun delayForAttempt(attempt: Int): Long {
        val cap = capForAttempt(attempt)
        val fraction = randomFraction().coerceIn(0.0, 1.0)
        return (fraction * cap.toDouble()).toLong().coerceIn(0L, cap)
    }

    /** Resets the attempt counter back to zero after a successful connection. */
    fun reset() {
        attemptCounter.set(0)
    }
}
