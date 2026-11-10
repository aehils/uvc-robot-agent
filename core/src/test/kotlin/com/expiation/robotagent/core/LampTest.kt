package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

class LampTest {
    @Test fun startSendsOffFirst() {
        val s = Sim()
        s.agent.start(s.now)
        assertEquals(Cmd.LAMP_OFF, s.cmds().first())
        s.run(2_000)
        assertEquals("OFF is repeated", 3, s.count(Cmd.LAMP_OFF))
        assertEquals(0, s.count(Cmd.LAMP_ON))
    }

    @Test fun lockedRobotRefusesAndSendsNothing() {
        val s = Sim(unlocked = false).started()
        s.clearSent()
        val d = s.lamp()
        assertFalse(d.accepted)
        assertTrue(d.reasons.contains(Fault.LOCKED.text))
        s.run(30_000)
        assertEquals(0, s.count(Cmd.LAMP_ON))
        assertEquals(0, s.count(Cmd.IO_HUMAN_SENSOR))
    }

    @Test fun theGuardianTreatsACountdownAsMaybeLit() {
        val s = Sim().started()
        s.run(5_000)
        assertFalse("idle, OFF long since sent", s.agent.lamp.maybeLit(s.now))
        assertTrue(s.lamp(ms = 20_000, countdown = 10_000).accepted)
        s.boardAnswersSensor()
        s.run(1_000)
        assertTrue("ON may go out before the next heartbeat", s.agent.lamp.maybeLit(s.now))
    }

    @Test fun timedRunGoesOnAfterCountdownAndOffAtTheEnd() {
        val s = Sim().started()
        s.clearSent()
        assertTrue(s.lamp(ms = 20_000, countdown = 10_000).accepted)
        assertEquals("sensor on with the countdown (R8)", Cmd.IO_HUMAN_SENSOR, s.cmds().first())
        s.boardAnswersSensor()
        s.run(9_900)
        assertEquals(0, s.count(Cmd.LAMP_ON))
        s.run(200)
        assertEquals(1, s.count(Cmd.LAMP_ON))
        val onAt = s.sent.first { it.second == Cmd.LAMP_ON }.first
        s.run(21_000)
        val offAt = s.sent.first { it.second == Cmd.LAMP_OFF && it.first > onAt }.first
        assertEquals(20_000.0, (offAt - onAt).toDouble(), 150.0)
        assertEquals(3, s.sent.count { it.second == Cmd.LAMP_OFF && it.first > onAt })
        assertEquals("Time up", s.agent.lamp.lastOffReason)
        assertTrue("sensor back to mode 0 after the run", s.cmds().last() == Cmd.IO_CLOSE_ALL || s.cmds().contains(Cmd.IO_CLOSE_ALL))
    }

    /** The robot settling on its point during the countdown (seen on 2026-11-10) waits; it doesn't end the run. */
    @Test fun aTwitchInTheCountdownWaitsAndTheLampsLightOnceStill() {
        val s = Sim().started()
        s.clearSent()
        assertTrue(s.lamp(ms = 20_000, countdown = 10_000).accepted)
        s.boardAnswersSensor()
        s.run(3_000)
        s.run(1_500) { s.x += 0.02 } // ~0.3 m in 1.5 s: MOVING
        assertTrue(Fault.MOVING in s.agent.faults(s.now))
        assertNotNull("the run is still on", s.agent.lamp.session)
        s.run(6_000)
        assertEquals(1, s.count(Cmd.LAMP_ON))
        assertNull(s.agent.lamp.lastOffReason)
    }

    @Test fun stillMovingWhenTheCountdownEndsHoldsTheLampsBack() {
        val s = Sim().started()
        s.clearSent()
        assertTrue(s.lamp(ms = 20_000, countdown = 5_000).accepted)
        s.boardAnswersSensor()
        s.run(8_000) { s.x += 0.02 }
        assertEquals("never lit while it moves", 0, s.count(Cmd.LAMP_ON))
        assertNotNull(s.agent.lamp.session)
        s.run(3_000)
        assertEquals("lit once still", 1, s.count(Cmd.LAMP_ON))
    }

    @Test fun movementWithTheLampsOnIsStillOffAtOnce() {
        val s = Sim().started()
        assertTrue(s.lamp(ms = 60_000, countdown = 10_000).accepted)
        s.boardAnswersSensor()
        s.run(12_000)
        assertEquals(1, s.count(Cmd.LAMP_ON))
        s.run(1_500) { s.x += 0.02 }
        assertNull(s.agent.lamp.session)
        assertEquals(Fault.MOVING.text, s.agent.lamp.lastOffReason)
    }

    @Test fun tooLongIsRefused() {
        val s = Sim().started()
        assertFalse(s.lamp(ms = 31 * 60_000L).accepted)
    }

    @Test fun repeatedRequestIdCantStartTwice() {
        val s = Sim().started()
        val a = s.lamp(id = "same")
        val b = s.lamp(id = "same")
        assertTrue(a.accepted); assertEquals(a, b)
        assertFalse(s.lamp(id = "other").accepted)
    }

    @Test fun sensorThatNeverAnswersEndsTheRun() {
        val s = Sim().started()
        assertTrue(s.lamp().accepted)
        s.run(3_000)   // no `05` frame comes back
        assertNull(s.agent.lamp.session)
        assertEquals(Fault.SENSOR_NO_ANSWER.text, s.agent.lamp.lastOffReason)
        assertEquals(0, s.count(Cmd.LAMP_ON))
    }

    @Test fun phoneLeaseLostTurnsLampsOff() {
        val s = Sim().started()
        assertTrue(s.lamp(source = Source.PHONE, phone = "p1", countdown = 5_000).accepted)
        s.boardAnswersSensor()
        s.run(8_000) { now -> if (now % 2_000 == 0L) s.agent.renewLease("p1", now) }
        assertEquals(1, s.count(Cmd.LAMP_ON))
        assertFalse("another phone can't renew", s.agent.renewLease("p2", s.now))
        s.run(6_000)  // phone gone
        assertNull(s.agent.lamp.session)
        assertEquals("Lost the phone: lamps off", s.agent.lamp.lastOffReason)
    }

    // ---- R9 movement rules (decided 2026-11-07) ----

    /** Runs [ms] and records every lamp state seen, to check what never happened. */
    private fun Sim.watch(ms: Long, seen: MutableList<LampState>) = run(ms) { seen += agent.lamp.state }

    @Test fun movementEarlyInTheCountdownRestartsNothing() {
        val s = Sim().started()
        assertTrue(s.lamp(ms = 60_000, countdown = 15_000).accepted)
        s.boardAnswersSensor()
        val seen = ArrayList<LampState>()
        s.watch(3_000, seen)
        s.sensor(0x04); s.watch(100, seen); s.sensor(0x00)
        s.watch(11_800, seen)
        assertEquals(0, s.count(Cmd.LAMP_ON))
        s.watch(200, seen)
        assertEquals("on when the countdown has run: 12 s quiet by then", 1, s.count(Cmd.LAMP_ON))
        assertTrue("never paused, never a second countdown", seen.none { it is LampState.PersonWait })
        assertEquals(1, seen.filterIsInstance<LampState.Countdown>().distinct().size)
    }

    @Test fun movementLateInTheCountdownHoldsTheLampsPastIt() {
        val s = Sim().started()
        val t0 = s.now
        assertTrue(s.lamp(ms = 60_000, countdown = 15_000).accepted)
        s.boardAnswersSensor()
        s.run(12_000)
        s.sensor(0x02); s.run(100); s.sensor(0x00)
        s.run(2_900)  // countdown has run, but only 3 s quiet
        val held = s.agent.lamp.state
        assertTrue("held past the countdown: $held", held is LampState.PersonWait && held.warned)
        val st = s.agent.snapshot(s.now, 0)
        assertEquals("the phone sees paused_person", "paused_person", st.lampWord)
        assertEquals("no lamp time used", 60_000L, st.lampLeftMs)
        assertEquals(Page.PAUSED, Signage.of(st).page)
        s.run(6_900)
        assertEquals(0, s.count(Cmd.LAMP_ON))
        s.run(200)
        assertEquals("on 10 s after the last movement, no new countdown", 1, s.count(Cmd.LAMP_ON))
        assertEquals(22_000.0, (s.sent.first { it.second == Cmd.LAMP_ON }.first - t0).toDouble(), 150.0)
        val offs = s.count(Cmd.LAMP_OFF)
        s.run(5_000)
        assertTrue("an old movement doesn't switch them straight back off", s.agent.lamp.state is LampState.On)
        assertEquals(offs, s.count(Cmd.LAMP_OFF))
    }

    /** E9: after a held countdown the sensor's own flag outlasts the quiet wait by ~5 s. */
    @Test fun lampsLitAfterAQuietCountdownReportNoPersonUntilSomethingMovesAgain() {
        val t = Tuning(sensorHoldMs = 15_000, countdownQuietMs = 10_000)
        val s = Sim(t).started()
        assertTrue(s.lamp(ms = 60_000, countdown = 15_000).accepted)
        s.boardAnswersSensor()
        s.run(12_000)
        s.sensor(0x02); s.run(100); s.sensor(0x00)
        s.run(2_900)
        val held = s.agent.snapshot(s.now, 0)
        assertTrue("held, lamps off: movement is still news", held.person && Fault.PERSON.name in held.faults)
        s.run(7_200) // 10 s quiet: lit
        assertTrue(s.agent.lamp.state is LampState.On)
        assertTrue("the sensor's own flag is still up (the case this is about)", s.agent.sensor.person(s.now))
        val lit = s.agent.snapshot(s.now, 0)
        assertFalse("state.person agrees with the lamps", lit.person)
        assertFalse("no PERSON fault with the lamps on", Fault.PERSON.name in lit.faults)
        assertTrue(Json.parseOrNull(lit.toJson()).let { (it as Map<*, *>)["sensor"] as Map<*, *> }["person"] == false)
        assertEquals(Page.UV_ON, Signage.of(lit).page)
        assertEquals(Say.ON, Say.onEnter(lit.lamp, null, wasRunning = true))

        // R9 unchanged: movement 2 s after lighting, still inside the old 15 s hold, pauses at once.
        s.run(2_000)
        val offs = s.count(Cmd.LAMP_OFF)
        s.sensor(0x01); s.run(100); s.sensor(0x00)
        val paused = s.agent.lamp.state
        assertTrue("paused: $paused", paused is LampState.PersonWait && !paused.warned)
        assertTrue("OFF at once", s.count(Cmd.LAMP_OFF) > offs)
        val st = s.agent.snapshot(s.now, 0)
        assertTrue("movement after lighting is reported", st.person && Fault.PERSON.name in st.faults)
        assertEquals(Page.PAUSED, Signage.of(st).page)
        assertEquals(Say.PERSON, Say.onEnter(st.lamp, null, wasRunning = true))
    }

    @Test fun movementWithLampsOnThenShortWarningThenTheRest() {
        val s = Sim(Tuning(sensorHoldMs = 15_000, resumeWarningMs = 10_000)).started()
        assertTrue(s.lamp(ms = 60_000, countdown = 10_000).accepted)
        s.boardAnswersSensor()
        s.run(10_100)
        assertTrue(s.agent.lamp.state is LampState.On)
        s.run(5_000)
        val before = s.count(Cmd.LAMP_OFF)
        s.sensor(0x04); s.run(100)
        val paused = s.agent.lamp.state
        assertTrue("paused, not held: $paused", paused is LampState.PersonWait && !paused.warned)
        assertTrue("OFF sent at once", s.count(Cmd.LAMP_OFF) > before)
        s.sensor(0x00)
        s.run(14_800)
        assertTrue("still waiting inside the hold time", s.agent.lamp.state is LampState.PersonWait)
        s.run(300)
        val warning = s.agent.lamp.state
        assertTrue("a resume warning: $warning", warning is LampState.Countdown && warning.resume)
        val st = s.agent.snapshot(s.now, 0)
        assertEquals("shown as a countdown on the wire", "countdown", st.lampWord)
        assertTrue("countdownMs is the warning, not the 10 s session countdown by chance: ${st.countdownLeftMs}",
            st.countdownLeftMs!! in 9_500..10_000)
        assertEquals("UV LIGHT RESUMES IN", Signage.of(st).title)
        s.run(9_500)
        assertEquals(1, s.count(Cmd.LAMP_ON))
        s.run(600)
        assertEquals("lamps back on for the rest", 2, s.count(Cmd.LAMP_ON))
        val left = s.agent.lamp.remainingMs(s.now)!!
        assertTrue("about 55 s left (5 s already used), not a fresh 60: $left", left in 53_000..56_000)
    }

    @Test fun resumeWarningUsesItsOwnLengthNotTheSessionCountdown() {
        val s = Sim(Tuning(resumeWarningMs = 6_000)).started()
        s.lamp(ms = 60_000, countdown = 20_000); s.boardAnswersSensor(); s.run(20_100)
        s.sensor(0x01); s.run(100); s.sensor(0x00)
        s.run(15_100)
        assertTrue(s.agent.lamp.state is LampState.Countdown)
        assertTrue(s.agent.snapshot(s.now, 0).countdownLeftMs!! <= 6_000)
    }

    @Test fun movementDuringTheWarningHoldsItWithoutRestarting() {
        val s = Sim().started()
        s.lamp(ms = 60_000, countdown = 10_000); s.boardAnswersSensor(); s.run(10_100)
        s.sensor(0x08); s.run(100); s.sensor(0x00)
        s.run(15_100)
        assertTrue((s.agent.lamp.state as LampState.Countdown).resume)
        val seen = ArrayList<LampState>()
        s.watch(8_000, seen)
        s.sensor(0x02); s.watch(100, seen); s.sensor(0x00)
        s.watch(2_000, seen)  // the warning has run, 2 s after the movement
        val held = s.agent.lamp.state
        assertTrue("held: $held", held is LampState.PersonWait && held.warned && held.resume)
        assertEquals("the warning never started again", 1, seen.filterIsInstance<LampState.Countdown>().distinct().size)
        assertEquals("PAUSED", Signage.of(s.agent.snapshot(s.now, 0)).page.name)
        s.watch(7_800, seen)
        assertEquals(1, s.count(Cmd.LAMP_ON))
        s.watch(300, seen)
        assertEquals("on 10 s after the movement", 2, s.count(Cmd.LAMP_ON))
    }

    @Test fun resumeAfterPersonFalseEndsTheRunOnMovement() {
        val s = Sim(Tuning(resumeAfterPerson = false)).started()
        s.lamp(ms = 60_000, countdown = 15_000); s.boardAnswersSensor()
        s.run(12_000)
        s.sensor(0x04); s.run(100); s.sensor(0x00)
        s.run(3_000)
        assertTrue("movement in the countdown still only holds", s.agent.lamp.state is LampState.PersonWait)
        s.run(8_000)
        assertTrue(s.agent.lamp.state is LampState.On)
        s.sensor(0x04); s.run(100)
        assertNull(s.agent.lamp.session)
        assertEquals(OffKind.PERSON, s.agent.lamp.lastOffKind)
        assertEquals("Someone moved nearby", s.agent.lamp.lastOffReason)
    }

    @Test fun sensorIsOnOnlyFromTheCountdownToTheEndOfTheRun() {
        val s = Sim().started()
        s.clearSent()
        s.run(5_000)
        assertEquals("idle: sensor off", 0, s.count(Cmd.IO_HUMAN_SENSOR))
        assertEquals(SensorTracker.Mode.OFF, s.agent.sensor.mode)
        s.core = "core_data{0 0 0 100 2}"; s.run(500)
        assertFalse(s.lamp(id = "refused").accepted)
        assertEquals("a refused run doesn't arm it", 0, s.count(Cmd.IO_HUMAN_SENSOR))
        s.core = "core_data{0 0 1 100 2}"; s.run(500)
        assertTrue(s.lamp(ms = 20_000, countdown = 10_000).accepted)
        assertEquals("armed with the countdown", Cmd.IO_HUMAN_SENSOR, s.cmds().last())
        s.boardAnswersSensor()
        s.run(12_000)
        s.sensor(0x04); s.run(100); s.sensor(0x00)
        s.run(5_000)
        assertTrue(s.agent.lamp.state is LampState.PersonWait)
        assertEquals("not switched off mid-run", 0, s.count(Cmd.IO_CLOSE_ALL))
        assertEquals(SensorTracker.Mode.ON, s.agent.sensor.mode)
        s.agent.stop("test", s.now)
        assertEquals("back to mode 0 when the run ends", 1, s.count(Cmd.IO_CLOSE_ALL))
        assertEquals(SensorTracker.Mode.OFF, s.agent.sensor.mode)
        assertEquals(1, s.count(Cmd.IO_HUMAN_SENSOR))
    }

    // ---- lastOffReason ----

    @Test fun lateOffKeepsWhyTheRunEnded() {
        val s = Sim().started()
        s.lamp(ms = 5_000, countdown = 5_000); s.boardAnswersSensor(); s.run(11_000)
        assertEquals("Time up", s.agent.lamp.lastOffReason)
        val endedAt = s.agent.lamp.lastRunEndedAt
        s.agent.stop("Stopped from a phone: done", s.now)
        assertEquals("the phone's late OFF doesn't hide it", "Time up", s.agent.lamp.lastOffReason)
        assertEquals(OffKind.TIME_UP, s.agent.lamp.lastOffKind)
        assertEquals(endedAt, s.agent.lamp.lastRunEndedAt)
        assertTrue(s.agent.lamp.events.last().detail.endsWith("(already off)"))
        assertEquals("OFF still sent", Cmd.LAMP_OFF, s.sent.last().second)
    }

    @Test fun lateOffKeepsLostThePhone() {
        val s = Sim().started()
        s.lamp(source = Source.PHONE, phone = "p1", countdown = 5_000); s.boardAnswersSensor()
        s.run(7_000)
        assertEquals("Lost the phone: lamps off", s.agent.lamp.lastOffReason)
        s.agent.stop("Stopped from a phone: no reason given", s.now)
        assertEquals("Lost the phone: lamps off", s.agent.lamp.lastOffReason)
        assertEquals(OffKind.LOST_PHONE, s.agent.lamp.lastOffKind)
    }

    @Test fun offWithNoRunEverLeavesNoReason() {
        val s = Sim().started()
        s.agent.stop("STOP on the robot's screen", s.now)
        assertNull(s.agent.lamp.lastOffReason)
        assertNull(s.agent.lamp.lastOffKind)
    }

    @Test fun hardFaultsEndTheRun() {
        for ((name, breakIt) in listOf<Pair<String, (Sim) -> Unit>>(
            "estop" to { it.core = "core_data{0 0 0 100 2}" },
            "bumper" to { it.core = "core_data{1 0 1 100 2}" },
            "serial" to { it.serialAlive = false },
            "board" to { it.boardAlive = false },
            "moving" to { it.x = 1.5 },
            "misspose" to { it.feed("misspose") },
        )) {
            val s = Sim().started()
            assertTrue(name, s.lamp(countdown = 5_000).accepted)
            s.boardAnswersSensor()
            s.run(5_200)
            assertTrue(name, s.agent.lamp.state is LampState.On)
            val offs = s.count(Cmd.LAMP_OFF)
            breakIt(s)
            s.run(2_600)
            assertNull(name, s.agent.lamp.session)
            assertTrue(name, s.count(Cmd.LAMP_OFF) > offs)
        }
    }

    @Test fun powerButtonTurnsLampsOff() {
        val s = Sim().started()
        s.lamp(countdown = 5_000); s.boardAnswersSensor(); s.run(5_200)
        s.feed("power_off")
        assertEquals("Power button pressed", s.agent.lamp.lastOffReason)
    }

    @Test fun refusedWhileEstopPressed() {
        val s = Sim().started()
        s.core = "core_data{0 0 0 100 2}"
        s.run(1_000)
        val d = s.lamp()
        assertFalse(d.accepted)
        assertTrue(d.reasons.contains(Fault.ESTOP.text))
    }

    @Test fun stopAlwaysSendsOff() {
        val s = Sim().started()
        s.clearSent()
        s.agent.stop("test", s.now)
        assertEquals(Cmd.LAMP_OFF, s.cmds().first())
    }

    @Test fun portReopenMidRunEndsTheRun() {
        val s = Sim().started()
        s.lamp(countdown = 5_000); s.boardAnswersSensor(); s.run(5_200)
        assertTrue(s.agent.lamp.state is LampState.On)
        s.agent.start(s.now)
        assertNull(s.agent.lamp.session)
        assertEquals("The serial line was reopened", s.agent.lamp.lastOffReason)
        s.run(3_000)
        assertEquals(1, s.count(Cmd.LAMP_ON))
    }
}
