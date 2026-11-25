package dev.screentime.core

/** Uses the start, not the end, of the time probe: count network latency conservatively. */
class CommandClock(private val serverTime: Long, private val probeElapsed: Long) {
    fun estimate(nowElapsed: Long): Long = serverTime + (nowElapsed - probeElapsed).coerceAtLeast(0)
    fun expired(deadline: Long, nowElapsed: Long): Boolean = nowElapsed < probeElapsed || estimate(nowElapsed) >= deadline
}
