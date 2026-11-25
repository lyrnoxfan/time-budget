package dev.screentime.core

import java.time.ZonedDateTime

data class Rule(val id: String, val pkg: String?, val period: Period, val limitMinutes: Int?, val enabled: Boolean = true,
                val days: Set<Int> = emptySet(), val from: Int? = null, val until: Int? = null, val date: String? = null)
data class Grant(val id: String, val pkg: String?, val expires: Long, val minutes: Int = 0, val release: Boolean = false)
data class Policy(val rules: List<Rule>, val whitelist: Set<String>, val stopUntil: Long?)
data class Decision(val reason: String, val usedMs: Long, val remainingMs: Long)

object PolicyEngine {
    fun decide(pkg: String, now: ZonedDateTime, policy: Policy, overrides: List<Grant>, elapsed: (String?, Period) -> Long): Decision? {
        if (pkg in policy.whitelist) return null
        val epoch = now.toInstant().toEpochMilli()
        val active = overrides.filter { it.expires > epoch && (it.pkg == null || it.pkg == pkg) }
        if (policy.stopUntil?.let { it > epoch } == true && active.none { it.release && it.pkg == null }) return Decision("设备已暂停", 0, 0)
        for (rule in policy.rules) {
            if (!rule.enabled || (rule.pkg != null && rule.pkg != pkg)) continue
            val minutes = now.hour * 60 + now.minute
            val from = rule.from
            val until = rule.until
            val overnight = from != null && until != null && from > until
            val localDate = now.toLocalDate()
            // A date-specific overnight schedule belongs to the date on which it starts.
            val scheduleDate = if (overnight && minutes < until!!) localDate.minusDays(1) else localDate
            val inSchedule = from != null && until != null &&
                (if (overnight) minutes >= from || minutes < until else minutes in from until until)
            fun applies(date: java.time.LocalDate) =
                (rule.date == null || rule.date == date.toString()) &&
                    (rule.days.isEmpty() || date.dayOfWeek.value in rule.days)
            if (active.any { it.release && (it.pkg == null || rule.pkg == it.pkg) }) continue
            val used = elapsed(rule.pkg, rule.period)
            val extension = active.filter { it.pkg == rule.pkg }.sumOf { it.minutes.toLong() }
            if (rule.limitMinutes != null && applies(localDate)) {
                val cap = 60_000L * (rule.limitMinutes + extension)
                if (used >= cap) return Decision(if (rule.pkg == null) "设备用量已达上限" else "应用用量已达上限", used, 0)
            }
            if (inSchedule && applies(scheduleDate)) {
                return Decision("当前为限制时段", used, 0)
            }
        }
        return null
    }
}
