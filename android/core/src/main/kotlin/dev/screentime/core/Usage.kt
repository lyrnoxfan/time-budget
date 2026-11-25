package dev.screentime.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek

enum class Signal { RESUME, PAUSE, STOP, SCREEN_ON, SCREEN_OFF, LOCK, UNLOCK, KEYGUARD_SAMPLE_UNLOCKED, SCREEN_SAMPLE_ON, RESET }
data class Event(val at: Long, val signal: Signal, val pkg: String = "", val activity: String = "")
data class State(val at: Long, val resumed: Set<Pair<String, String>> = emptySet(), val screen: Boolean? = null, val unlocked: Boolean? = null)
data class Bucket(val day: String, val hour: Int, val pkg: String)
data class Measure(val ms: Long = 0, val entries: Int = 0)
data class Projection(val state: State, val buckets: Map<Bucket, Measure>)

object Usage {
    const val DEVICE = "@device"
    const val SCREEN = "@screen"
    const val COVERAGE = "@coverage"

    fun project(state: State, end: Long, zone: ZoneId, input: List<Event>): Projection {
        require(end >= state.at)
        var s = state
        val totals = mutableMapOf<Bucket, Measure>()
        fun add(at: Long, pkg: String, ms: Long, entries: Int = 0) {
            val t = Instant.ofEpochMilli(at).atZone(zone)
            val k = Bucket(t.toLocalDate().toString(), t.hour, pkg)
            val old = totals[k] ?: Measure()
            totals[k] = Measure(old.ms + ms, old.entries + entries)
        }
        fun advance(to: Long) {
            var p = s.at
            val active = s.resumed.map { it.first }.toSet()
            while (p < to) {
                val instant = Instant.ofEpochMilli(p)
                val t = instant.atZone(zone)
                val hour = t.withMinute(0).withSecond(0).withNano(0).plusHours(1).toInstant().toEpochMilli()
                val day = t.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val transition = zone.rules.nextTransition(instant)?.instant?.toEpochMilli() ?: Long.MAX_VALUE
                val q = minOf(to, hour, day, transition)
                check(q > p)
                if (s.screen != null && s.unlocked != null) add(p, COVERAGE, q - p)
                if (s.screen == true) add(p, SCREEN, q - p)
                if (s.screen == true && s.unlocked == true) {
                    if (active.isNotEmpty()) add(p, DEVICE, q - p)
                    for (pkg in active) add(p, pkg, q - p)
                }
                p = q
            }
            s = s.copy(at = to)
        }
        for (e in input.filter { it.at in state.at until end }.sortedBy { it.at }) {
            advance(e.at)
            val key = e.pkg to e.activity
            s = when (e.signal) {
                Signal.RESUME -> {
                    if (e.pkg.isEmpty() || e.pkg.startsWith('@')) s else {
                        if (s.screen == true && s.unlocked == true && s.resumed.none { it.first == e.pkg }) add(e.at, e.pkg, 0, 1)
                        s.copy(resumed = s.resumed + key)
                    }
                }
                Signal.PAUSE, Signal.STOP -> s.copy(resumed = s.resumed - key)
                Signal.SCREEN_ON -> s.copy(screen = true)
                Signal.SCREEN_OFF -> s.copy(screen = false)
                Signal.LOCK -> s.copy(unlocked = false)
                Signal.UNLOCK -> s.copy(unlocked = true)
                // A live sample starts coverage at the observed instant, not before it.
                // Historical Android events take precedence whenever they already established state.
                Signal.KEYGUARD_SAMPLE_UNLOCKED -> if (s.unlocked == null) s.copy(unlocked = true) else s
                Signal.SCREEN_SAMPLE_ON -> if (s.screen == null) s.copy(screen = true) else s
                Signal.RESET -> State(e.at)
            }
        }
        advance(end)
        return Projection(s, totals)
    }
}

enum class Period { DAY, WEEK, MONTH }
fun periodStart(day: LocalDate, period: Period): LocalDate = when (period) {
    Period.DAY -> day
    Period.WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    Period.MONTH -> day.withDayOfMonth(1)
}

/** The wall watermark and observation timestamp advance together during normal sampling. */
fun wallClockJump(oldWall: Long, oldElapsed: Long, wall: Long, elapsed: Long): Boolean =
    kotlin.math.abs((wall - oldWall) - (elapsed - oldElapsed)) >= 30_000
