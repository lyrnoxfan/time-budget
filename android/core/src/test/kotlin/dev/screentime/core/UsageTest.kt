package dev.screentime.core
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class UsageTest {
    private val utc = ZoneId.of("UTC")
    private fun ms(text: String) = Instant.parse(text).toEpochMilli()
    @Test fun overlappingWindowsCountDeviceOnce() {
        val p = Usage.project(State(0, screen=true, unlocked=true), 5000, utc, listOf(Event(1000, Signal.RESUME,"a","One"), Event(1500, Signal.RESUME,"a","Two"), Event(2000, Signal.RESUME,"b","One"), Event(3000, Signal.PAUSE,"a","One")))
        fun get(pkg: String) = p.buckets.getValue(Bucket("1970-01-01",0,pkg))
        assertEquals(4000L,get(Usage.DEVICE).ms); assertEquals(4000L,get("a").ms); assertEquals(3000L,get("b").ms); assertEquals(1,get("a").entries)
    }
    @Test fun slicesAcrossWeekMonthAndMidnight() {
        val t=ms("2025-08-31T23:59:30Z")
        val p=Usage.project(State(t,setOf("a" to "One"),true,true),t+60_000,utc,emptyList())
        assertEquals(30_000L,p.buckets.getValue(Bucket("2025-08-31",23,"a")).ms)
        assertEquals(30_000L,p.buckets.getValue(Bucket("2025-09-01",0,"a")).ms)
        val day=LocalDate.parse("2025-09-01")
        assertEquals(day,periodStart(day,Period.WEEK)); assertEquals(day,periodStart(day.plusDays(8),Period.MONTH)); assertEquals(day.minusDays(7),periodStart(day.minusDays(1),Period.WEEK))
    }
    @Test fun repeatedFallHourAddsBothPhysicalHours() {
        val t=ms("2025-11-02T05:00:00Z")
        val p=Usage.project(State(t,setOf("a" to "One"),true,true),t+7_200_000,ZoneId.of("America/New_York"),emptyList())
        assertEquals(7_200_000L,p.buckets.getValue(Bucket("2025-11-02",1,"a")).ms)
    }
    @Test fun cursorDoesNotRecountAndMissingStateDoesNotFabricateUsage() {
        val events=listOf(Event(0,Signal.RESUME,"a","One"), Event(10,Signal.SCREEN_ON), Event(20,Signal.UNLOCK),Event(30,Signal.SCREEN_OFF))
        val first=Usage.project(State(0),25,utc,events)
        val next=Usage.project(first.state,35,utc,events)
        val key=Bucket("1970-01-01",0,Usage.DEVICE)
        assertEquals(10L,first.buckets.getValue(key).ms+next.buckets.getValue(key).ms)
        assertEquals(20L,first.buckets.getValue(key.copy(pkg=Usage.SCREEN)).ms+next.buckets.getValue(key.copy(pkg=Usage.SCREEN)).ms)
    }
    @Test fun liveKeyguardSampleNeverBackfillsAndLaterLockStillStopsUsage() {
        val initial = State(0, setOf("app" to "Activity"), screen = true)
        val events = listOf(Event(70, Signal.KEYGUARD_SAMPLE_UNLOCKED), Event(80, Signal.LOCK))
        val p = Usage.project(initial, 100, utc, events)
        val key = Bucket("1970-01-01", 0, "app")
        assertEquals(Measure(10, 0), p.buckets[key])
        assertEquals(100L, p.buckets.getValue(key.copy(pkg = Usage.SCREEN)).ms)
        assertEquals(30L, p.buckets.getValue(key.copy(pkg = Usage.COVERAGE)).ms)
    }
    @Test fun realLockIsNeverOverriddenByAKeyguardFallbackSample() {
        val initial = State(0, setOf("app" to "Activity"), screen = true)
        val events = listOf(Event(10,Signal.LOCK), Event(10,Signal.KEYGUARD_SAMPLE_UNLOCKED), Event(50,Signal.UNLOCK))
        val p = Usage.project(initial, 100, utc, events)
        assertEquals(50L, p.buckets.getValue(Bucket("1970-01-01", 0, "app")).ms)
    }
    @Test fun duplicateResumeAndStopDoNotDoubleCount() {
        val p=Usage.project(State(0,screen=true,unlocked=true),50,utc,listOf(Event(10,Signal.RESUME,"a","One"),Event(10,Signal.RESUME,"a","One"),Event(30,Signal.PAUSE,"a","One"),Event(40,Signal.STOP,"a","One")))
        assertEquals(Measure(20,1),p.buckets.getValue(Bucket("1970-01-01",0,"a")))
    }
    @Test fun liveScreenSampleStartsAtObservationAndCannotOverrideOff() {
        val key = Bucket("1970-01-01",0,"app")
        val initial = State(0,setOf("app" to "Activity"),unlocked=true)
        val p = Usage.project(initial,100,utc,listOf(Event(40,Signal.SCREEN_SAMPLE_ON),Event(70,Signal.SCREEN_OFF)))
        assertEquals(30L,p.buckets.getValue(key).ms)
        val off = Usage.project(initial.copy(screen=false),100,utc,listOf(Event(40,Signal.SCREEN_SAMPLE_ON)))
        assertNull(off.buckets[key])
    }
    @Test fun liveSamplesTogetherNeverBackfillUnknownScreenOrLockState() {
        val p=Usage.project(State(0,setOf("app" to "Activity")),100,utc,
            listOf(Event(40,Signal.SCREEN_SAMPLE_ON),Event(60,Signal.KEYGUARD_SAMPLE_UNLOCKED)))
        assertEquals(40L,p.buckets.getValue(Bucket("1970-01-01",0,"app")).ms)
        val retry=Usage.project(p.state,120,utc,emptyList())
        assertEquals(20L,retry.buckets.getValue(Bucket("1970-01-01",0,"app")).ms)
    }
    @Test fun springForwardHasNoInventedMissingHour() {
        val t=ms("2026-03-08T06:30:00Z")
        val p=Usage.project(State(t,setOf("app" to "One"),true,true),t+3_600_000,ZoneId.of("America/New_York"),emptyList())
        assertEquals(1_800_000L,p.buckets.getValue(Bucket("2026-03-08",1,"app")).ms)
        assertEquals(1_800_000L,p.buckets.getValue(Bucket("2026-03-08",3,"app")).ms)
        assertNull(p.buckets[Bucket("2026-03-08",2,"app")])
        assertEquals(3_600_000L,p.buckets.filterKeys{it.pkg==Usage.DEVICE}.values.sumOf{it.ms})
    }
    @Test fun zoneChangeAtCollectionBoundaryDoesNotRecountPriorInterval() {
        val t=ms("2026-11-25T23:30:00Z")
        val a=Usage.project(State(t,setOf("app" to "One"),true,true),t+1_800_000,utc,emptyList())
        val b=Usage.project(a.state,t+3_600_000,ZoneId.of("Asia/Shanghai"),emptyList())
        assertEquals(1_800_000L,a.buckets.getValue(Bucket("2026-11-25",23,"app")).ms)
        assertEquals(1_800_000L,b.buckets.getValue(Bucket("2026-11-26",8,"app")).ms)
        assertEquals(3_600_000L,(a.buckets.filterKeys{it.pkg==Usage.DEVICE}.values+b.buckets.filterKeys{it.pkg==Usage.DEVICE}.values).sumOf{it.ms})
    }
}
