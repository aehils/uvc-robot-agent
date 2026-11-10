package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

class SignageTest {
    private val r = Samples.ready

    @Test fun eachSampleShowsItsPage() {
        for ((page, st) in Samples.all) assertEquals(page.name, if (page == Page.ESTOP) Page.READY else page, Signage.of(st).page)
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

    @Test fun estopDoesNotReplaceARealCountdownWarning() {
        assertEquals(Page.COUNTDOWN, Signage.of(r.copy(estop = true, moving = true, lamp = LampState.Countdown(0, 1))).page)
    }

    @Test fun estopIsHeaderStateAndDoesNotInterruptNavigation() {
        val stopped = r.copy(estop = true, faults = listOf(Fault.ESTOP.name))
        assertEquals(Page.READY, Signage.of(stopped).page)
        assertEquals(Signage.of(r).title, Signage.of(stopped).title)
        assertFalse(Signage.interruptsNavigation(stopped))
        val ended = stopped.copy(lastOffKind = OffKind.FAULT, lastOffReason = Fault.ESTOP.text, runEndedAgoMs = 1000)
        assertEquals(Page.READY, Signage.of(ended).page)
        assertFalse(Signage.interruptsNavigation(ended))
        assertTrue(Signage.interruptsNavigation(stopped.copy(lamp = LampState.On(0,0))))
    }

    @Test fun headerPresentationDoesNotRemoveTheEstopLampInterlock() {
        val sim = Sim().started()
        sim.setCore(button = 0)
        sim.run(500)
        val decision = sim.lamp()
        assertFalse(decision.accepted)
        assertTrue(decision.reasons.any { it == Fault.ESTOP.text })
        assertFalse(sim.cmds().contains(Cmd.LAMP_ON))
    }

    @Test fun countdownBeatsMoving() {
        assertEquals(Page.COUNTDOWN, Signage.of(r.copy(lamp = LampState.Countdown(0, 1), countdownLeftMs = 9_100, moving = true)).page)
        assertEquals("0:10", Signage.of(r.copy(lamp = LampState.Countdown(0, 1), countdownLeftMs = 9_100)).big)
    }

    @Test fun afterRunPageLastsAMinuteThenReady() {
        val ended = r.copy(lastOffKind = OffKind.TIME_UP, runEndedAgoMs = 59_000)
        assertEquals(Page.RUN_DONE, Signage.of(ended).page)
        assertEquals(Page.READY, Signage.of(ended.copy(runEndedAgoMs = 61_000)).page)
    }

    @Test fun normalStopHasNoDedicatedAftermathPage() {
        assertEquals(Page.READY,Signage.of(r.copy(lastOffKind=OffKind.STOPPED,runEndedAgoMs=100)).page)
    }

    @Test fun routineWaitingUsesHomeWhileRealMotionAndUvKeepTheirOwnViews() {
        val routine=r.copy(taskLine="Ward A · paused")
        assertEquals(Page.READY,Signage.of(routine).page)
        assertEquals("ROBOT STATUS",Signage.of(routine).title)
        assertEquals(Page.MOVING,Signage.of(routine.copy(moving=true)).page)
        assertEquals(Page.UV_ON,Signage.of(routine.copy(lamp=LampState.On(0,0))).page)
    }

    @Test fun phoneLossIsAnInterruptionNotACompletion() {
        val interrupted=r.copy(lastOffKind=OffKind.LOST_PHONE,runEndedAgoMs=100)
        assertEquals("PHONE CONNECTION LOST",Signage.of(interrupted).title)
        assertEquals(Page.RUN_DONE,Signage.of(interrupted.copy(lastOffKind=OffKind.TIME_UP)).page)
        assertFalse(Signage.canShowPairCode(Page.UV_OFF))
        assertFalse(Signage.canShowPairCode(Page.NOT_READY))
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

    @Test fun resumeWarningHasItsOwnWording() {
        val first = r.copy(lamp = LampState.Countdown(0, 1), countdownLeftMs = 9_100)
        val resume = r.copy(lamp = LampState.Countdown(0, 1, resume = true), countdownLeftMs = 9_100)
        assertEquals("UV LIGHT STARTS IN", Signage.of(first).title)
        assertEquals("UV LIGHT RESUMES IN", Signage.of(resume).title)
        assertEquals(Page.COUNTDOWN, Signage.of(resume).page)
        assertTrue(Say.onEnter(resume.lamp, 9_100, true)!!.startsWith("UV lamps will switch back on in 10 seconds"))
        assertTrue(Say.onEnter(first.lamp, 15_000, false)!!.startsWith("UV disinfection starts in 15 seconds"))
    }

    @Test fun pausedNoLongerPromisesANewCountdown() {
        for (warned in listOf(false, true)) {
            val sign = Signage.of(r.copy(lamp = LampState.PersonWait(1, 0, warned = warned)))
            val text = sign.lines.joinToString(" ").lowercase()
            assertFalse(text, "new countdown" in text)
            assertEquals(Page.PAUSED, sign.page)
        }
        assertEquals(Say.HELD, Say.onEnter(LampState.PersonWait(1, 0, warned = true), null, true))
        assertEquals(Say.PERSON, Say.onEnter(LampState.PersonWait(1, 0), null, true))
    }

    @Test fun offIsSpokenOnlyAfterARun() {
        assertEquals(Say.OFF, Say.onEnter(LampState.Off, null, wasRunning = true))
        assertNull(Say.onEnter(LampState.Off, null, wasRunning = false))
    }

    /** The charge trip: one screen for the wait and the drive; spoken as the wait starts and as it sets off, never with a time. */
    @Test fun chargeTripSpeaksTwiceWithoutATimeline() {
        val soon = Say.onChargeEnter("warning", ChargeController.LOW)!!
        assertTrue(soon, soon.startsWith("Battery low.") && "about to go to its charger" in soon)
        assertEquals(Say.CHARGE_GO, Say.onChargeEnter("going", ChargeController.LOW))
        assertFalse("not said for a requested trip", Say.onChargeEnter("warning", "No phone for 60 s")!!.contains("Battery low"))
        for (line in listOf(soon, Say.CHARGE_GO)) assertFalse(line, line.any { it.isDigit() } || "second" in line)
        for (w in listOf("ok", "needed", "locked", "failed", "snoozed")) assertNull(w, Say.onChargeEnter(w, null))
        for (w in Signage.CHARGE_TRIP) {
            val sign = Signage.of(r.copy(charge = w, chargeWhy = ChargeController.LOW, chargeWarningLeftMs = 8_000))
            assertEquals(w, Page.TO_CHARGER, sign.page)
            assertEquals(w, "BATTERY LOW", sign.title)
            assertNull(w, sign.big)
        }
    }

    /** Every spoken line goes with a page: a STOP and the e-stop show READY, so nothing is said. */
    @Test fun offIsSpokenOnlyWhenAnAfterRunPageShows() {
        for ((kind, reason) in listOf(OffKind.TIME_UP to "Time up", OffKind.LOST_PHONE to "Lost the phone",
                OffKind.FAULT to Fault.BUMPER.text)) {
            assertEquals("$kind", Say.OFF, Say.onEnter(LampState.Off, null, wasRunning = true, offKind = kind, offReason = reason))
            assertNotEquals("$kind", Page.READY, Signage.of(r.copy(lastOffKind = kind, lastOffReason = reason, runEndedAgoMs = 100)).page)
        }
        for ((kind, reason) in listOf(OffKind.STOPPED to "Stopped from a phone", OffKind.FAULT to Fault.ESTOP.text)) {
            assertNull("$kind $reason", Say.onEnter(LampState.Off, null, wasRunning = true, offKind = kind, offReason = reason))
            assertEquals("$kind $reason", Page.READY, Signage.of(r.copy(lastOffKind = kind, lastOffReason = reason, runEndedAgoMs = 100)).page)
        }
    }

    @Test fun pairingCodeNeverCoversAWarning() {
        for (p in listOf(Page.UV_ON, Page.COUNTDOWN, Page.PAUSED, Page.ESTOP, Page.MOVING)) assertFalse(p.name, Signage.canShowPairCode(p))
        assertTrue(Signage.canShowPairCode(Page.READY))
    }
}
