package com.expiation.robotagent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the guardian calls the main process's heartbeat stale (R7). */
class HeartbeatTest {
    private val stale = GuardianService.STALE_MS

    @Test fun aRecentLiveBeatIsFresh() {
        assertFalse(Heartbeat.Beat(at = 10_000, alive = true, maybeLit = false, rosIp = null).stale(now = 11_500, staleMs = stale))
    }

    @Test fun anOldOrGoodbyeBeatIsStale() {
        assertTrue(Heartbeat.Beat(10_000, alive = true, maybeLit = true, rosIp = null).stale(now = 12_001, staleMs = stale))
        assertTrue(Heartbeat.Beat(10_000, alive = false, maybeLit = true, rosIp = null).stale(now = 10_100, staleMs = stale))
    }

    /** The clock restarts at zero on boot and the file survives: a beat from before a power cut is dated ahead of now. */
    @Test fun aBeatFromBeforeARebootIsStale() {
        val lastBootBeat = Heartbeat.Beat(at = 864_000_000, alive = true, maybeLit = false, rosIp = "10.0.0.2")
        assertTrue(lastBootBeat.stale(now = 60_000, staleMs = stale))
    }
}
