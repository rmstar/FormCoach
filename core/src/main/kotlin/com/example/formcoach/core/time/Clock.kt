package com.example.formcoach.core.time

/**
 * TEST-2: Injectable clock abstraction so all timing logic (pause detection, cooldowns,
 * auto-arm/auto-end, set timers, upload retry/backoff) runs deterministically in tests.
 */
interface Clock {
    fun nowMs(): Long
    fun nanoTime(): Long
}

object SystemClock : Clock {
    override fun nowMs(): Long = System.currentTimeMillis()
    override fun nanoTime(): Long = System.nanoTime()
}

class FakeClock(
    initialMs: Long = 0L
) : Clock {
    private var currentMs: Long = initialMs

    override fun nowMs(): Long = currentMs

    override fun nanoTime(): Long = currentMs * 1_000_000L

    fun advanceByMs(deltaMs: Long) {
        currentMs += deltaMs
    }

    fun setNowMs(newNowMs: Long) {
        currentMs = newNowMs
    }
}
