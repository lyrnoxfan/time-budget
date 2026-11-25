package dev.screentime.core
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test
class PolicyTest {
    private val mon = ZonedDateTime.parse("2026-11-23T23:50:00Z")
    @Test fun appAndDeviceLimitsAnyWins() {
        val rule = Rule("weekly", null, Period.WEEK, 120)
        val policy = Policy(listOf(Rule("a","example",Period.DAY, 4), rule), setOf("phone"),null)
        fun used(pkg: String?, period: Period) = if(pkg == null && period == Period.WEEK) 120*60_000L else 0
        assertNotNull(PolicyEngine.decide("example",mon,policy,emptyList(),::used))
        assertNull(PolicyEngine.decide("phone",mon,policy,emptyList(),::used))
    }
    @Test fun extensionExpiresAndScopeIsExact() {
        val p=Policy(listOf(Rule("a","example",Period.MONTH,5)),emptySet(),null)
        val extra=Grant("one","example",mon.plusMinutes(1).toInstant().toEpochMilli(),15)
        assertNull(PolicyEngine.decide("example",mon,p,listOf(extra)) {_,_->300_000})
        assertNotNull(PolicyEngine.decide("example",mon.plusMinutes(1),p,listOf(extra)) {_,_->300_000})
    }
    @Test fun overnightScheduleUsesStartingWeekday() {
        val p=Policy(listOf(Rule("night",null,Period.DAY,null,days=setOf(1),from=1380,until=60)),emptySet(),null)
        assertNotNull(PolicyEngine.decide("app",mon.plusMinutes(45),p,emptyList()) {_,_->0})
        assertNull(PolicyEngine.decide("app",mon.plusMinutes(75),p,emptyList()) {_,_->0})
    }
    @Test fun specialDateOvernightCrossesMidnightButNotPreviousNight() {
        val p=Policy(listOf(Rule("night",null,Period.DAY,null,days=setOf(1),from=1380,until=60,date="2026-11-23")),emptySet(),null)
        for ((time, restricted) in listOf(mon.minusHours(23) to false, mon to true, mon.plusMinutes(45) to true, mon.plusMinutes(70) to false)) {
            assertEquals(restricted, PolicyEngine.decide("app",time,p,emptyList()) {_,_->0} != null)
        }
    }
    @Test fun oneAppReleaseDoesNotLiftDeviceCapOrOtherApps() {
        val p=Policy(listOf(Rule("a","example",Period.DAY,1),Rule("b","other",Period.DAY,1),Rule("d",null,Period.WEEK,2)),emptySet(),null)
        val grant=Grant("one","example",mon.plusMinutes(30).toInstant().toEpochMilli(),release=true)
        fun decide(pkg:String, device:Long) = PolicyEngine.decide(pkg,mon,p,listOf(grant)) { target,_ -> if(target==null) device else 60_000 }
        assertNull(decide("example",0)); assertNotNull(decide("other",0)); assertNotNull(decide("example",120_000))
    }
    @Test fun allCalendarCapsAndDisabledRulesUseTheirOwnPeriod() {
        for (period in Period.values()) {
            val policy=Policy(listOf(Rule("cap",null,period,2)),emptySet(),null)
            val calls=mutableListOf<Period>()
            assertNull(PolicyEngine.decide("app",mon,policy,emptyList()) { target,p ->
                assertNull(target); calls.add(p);119_999
            })
            assertEquals(listOf(period),calls)
            assertNotNull(PolicyEngine.decide("app",mon,policy,emptyList()) { _,_ ->120_000 })
            assertNull(PolicyEngine.decide("app",mon,policy.copy(rules=policy.rules.map{it.copy(enabled=false)}),emptyList()) { _,_ ->Long.MAX_VALUE })
        }
    }
    @Test fun remoteStopExpiresExactlyAndWhitelistedSystemEntryStaysOpen() {
        val stop=mon.plusMinutes(1).toInstant().toEpochMilli()
        val policy=Policy(emptyList(),setOf("dialer"),stop)
        assertNotNull(PolicyEngine.decide("app",mon,policy,emptyList()) { _,_ ->0 })
        assertNull(PolicyEngine.decide("dialer",mon,policy,emptyList()) { _,_ ->0 })
        assertNull(PolicyEngine.decide("app",mon.plusMinutes(1),policy,emptyList()) { _,_ ->0 })
    }
    @Test fun appExtensionDoesNotLiftDeviceCapAndDeviceExtensionDoesNotLiftAppCap() {
        val grants=listOf(Grant("app-extra","app",mon.plusHours(1).toInstant().toEpochMilli(),15),
            Grant("device-extra",null,mon.plusHours(1).toInstant().toEpochMilli(),30))
        val both=Policy(listOf(Rule("app","app",Period.DAY,1),Rule("device",null,Period.DAY,1)),emptySet(),null)
        assertNotNull(PolicyEngine.decide("app",mon,both,listOf(grants[0])) { _,_ ->60_000 })
        assertNotNull(PolicyEngine.decide("app",mon,both,listOf(grants[1])) { _,_ ->60_000 })
        assertNull(PolicyEngine.decide("app",mon,both,grants) { _,_ ->60_000 })
    }
}
