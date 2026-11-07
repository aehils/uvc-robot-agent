package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

class SignageTest {
    private val r = Samples.ready

    @Test fun eachSampleShowsItsPage() {
        for ((page, st) in Samples.all) assertEquals(page.name, page, Signage.of(st).page)
        assertEquals(Page.STARTING, Signage.of(null).page)
    }

    @Test fun uvOnBeatsEverything() {
        val s = r.copy(lamp = LampState.On(0, 0), lampLeftMs = 1_000, estop = true, moving = true,
            faults = listOf(Fault.ESTOP.name, Fault.MOVING.name))
        val sign = Signage.of(s)
        assertEquals(Page.UV_ON, sign.page)
        assertEquals("DANGER", sign.signalWord)
        assertEquals("0:01", sign.big)
    }

    @Test fun estopBeatsCountdownAndMoving() {
        assertEquals(Page.ESTOP, Signage.of(r.copy(estop = true, moving = true, lamp = LampState.Countdown(0, 1))).page)
    }

    @Test fun countdownBeatsMoving() {
        assertEquals(Page.COUNTDOWN, Signage.of(r.copy(lamp = LampState.Countdown(0, 1), countdownLeftMs = 9_100, moving = true)).page)
        assertEquals("0:10", Signage.of(r.copy(lamp = LampState.Countdown(0, 1), countdownLeftMs = 9_100)).big)
    }

    @Test fun afterRunPageLastsAMinuteThenReady() {
        val ended = r.copy(lastOffKind = OffKind.STOPPED, runEndedAgoMs = 59_000)
        assertEquals(Page.UV_OFF, Signage.of(ended).page)
        assertEquals(Page.READY, Signage.of(ended.copy(runEndedAgoMs = 61_000)).page)
    }

    @Test fun lockedAloneIsStillReady() {
        assertEquals(Page.READY, Signage.of(r).page)
    }

    @Test fun pausedShowsDomesThatFiredRecently() {
        val s = r.copy(lamp = LampState.PersonWait(1, 0), bitAgoMs = mapOf(0x02 to 20_000L, 0x04 to 1_000L), sensorMask = 0x08)
        assertEquals(0x0C, Signage.of(s).domes)
    }

    @Test fun neverSaysSafe() {
        for ((_, st) in Samples.all) {
            val sign = Signage.of(st)
            val all = (listOf(sign.title) + sign.lines).joinToString(" ").lowercase()
            assertFalse(all, Regex("\\bsafe to\\b|\\ball clear\\b").containsMatchIn(all))
        }
    }

    @Test fun runEndRecordedByController() {
        val s = Sim().started()
        s.lamp(ms = 5_000, countdown = 5_000); s.boardAnswersSensor(); s.run(11_000)
        val st = s.agent.snapshot(s.now, 0)
        assertEquals(OffKind.TIME_UP, st.lastOffKind)
        assertEquals(Page.RUN_DONE, Signage.of(st).page)
    }
}
