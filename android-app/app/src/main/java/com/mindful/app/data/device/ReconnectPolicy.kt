package com.mindful.app.data.device

import javax.inject.Inject

/**
 * When to retry a lost or failed link: exponential backoff from
 * [initialDelayMillis], capped at [maxDelayMillis], for at most [maxAttempts]
 * attempts. After that the link stays disconnected until the user acts.
 */
class ReconnectPolicy(
    val maxAttempts: Int,
    private val initialDelayMillis: Long,
    private val maxDelayMillis: Long
) {
    @Inject
    constructor() : this(DEFAULT_MAX_ATTEMPTS, DEFAULT_INITIAL_DELAY_MILLIS, DEFAULT_MAX_DELAY_MILLIS)

    init {
        require(maxAttempts >= 1 && initialDelayMillis >= 0 && maxDelayMillis >= initialDelayMillis)
    }

    /** Delay before retry number [attempt] (1-based), or null once attempts are exhausted. */
    fun delayBefore(attempt: Int): Long? {
        if (attempt < 1 || attempt > maxAttempts) return null
        var delay = initialDelayMillis
        repeat(attempt - 1) { delay = (delay * 2).coerceAtMost(maxDelayMillis) }
        return delay
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 6
        const val DEFAULT_INITIAL_DELAY_MILLIS = 1_000L
        const val DEFAULT_MAX_DELAY_MILLIS = 16_000L
    }
}
