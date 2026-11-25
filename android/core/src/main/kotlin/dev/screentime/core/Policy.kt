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
            if (!rule.enabled || (rule.pkg != null && rule.pkg != pkg) || (rule.date != null && rule.date != now.toLocalDate().toString())) continue
            val minutes = now.hour * 60 + now.minute
            val from = rule.from
            val until = rule.until
            val overnight = from != null && until != null && from > until
            val weekday = if (overnight && minutes < until!!) now.minusDays(1).dayOfWeek.value else now.dayOfWeek.value
            if (rule.days.isNotEmpty() && weekday !in rule.days) continue
            if (active.any { it.release && (it.pkg == null || rule.pkg == it.pkg) }) continue
            val used = elapsed(rule.pkg, rule.period)
            val extension = active.filter { it.pkg == rule.pkg }.sumOf { it.minutes.toLong() }
            if (rule.limitMinutes != null) {
                val cap = 60_000L * (rule.limitMinutes + extension)
                if (used >= cap) return Decision(if (rule.pkg == null) "设备用量已达上限" else "应用用量已达上限", used, 0)
            }
            if (from != null && until != null && (if (overnight) minutes >= from || minutes < until else minutes in from until until)) {
                return Decision("当前为限制时段", used, 0)
            }
        }
        return null
    }
}
