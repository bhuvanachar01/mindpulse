package com.mindful.app.core.time

/** Wall-clock time in epoch milliseconds, injectable so tests control time. */
fun interface WallClock {
    fun nowMillis(): Long
}
