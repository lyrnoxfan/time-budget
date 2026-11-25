package dev.screentime.core

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ResilienceTest {
    @Test fun commandMayExpireDuringDeliveryAcknowledgement() {
        val clock=CommandClock(serverTime=100_000, probeElapsed=5_000)
        assertFalse(clock.expired(103_000,7_999))
        assertTrue(clock.expired(103_000,8_000))
        assertTrue(clock.expired(103_000,4_000))
    }
    @Test fun detectClocksJumpingInBothDirections() {
        assertFalse(wallClockJump(100_000,10_000,115_000,25_000))
        assertTrue(wallClockJump(100_000,10_000,175_000,25_000))
        assertTrue(wallClockJump(100_000,10_000,85_000,25_000))
    }
    @Test fun savedQuotaAndSchedulesDoNotNeedFreshEventsOrNetwork() {
        val now=ZonedDateTime.parse("2026-11-25T16:30:00+08:00")
        val quota=Rule("quota","example.app",Period.DAY,10)
        val schedule=Rule("window",null,Period.DAY,null,from=960,until=1020)
        assertNotNull(PolicyEngine.decide("example.app",now,Policy(listOf(quota),emptySet(),null),emptyList()) { _,_->600_000L })
        assertNotNull(PolicyEngine.decide("example.app",now,Policy(listOf(schedule),emptySet(),null),emptyList()) { _,_->0 })
        assertNull(PolicyEngine.decide("example.app",now.plusHours(1),Policy(listOf(schedule),emptySet(),null),emptyList()) { _,_->0 })
    }
}
