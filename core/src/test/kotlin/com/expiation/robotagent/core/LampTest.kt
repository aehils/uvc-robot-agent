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

    @Test fun movementPausesThenFullCountdownBeforeResuming() {
        val t = Tuning(sensorHoldMs = 15_000)
        val s = Sim(t).started()
        assertTrue(s.lamp(ms = 60_000, countdown = 10_000).accepted)
        s.boardAnswersSensor()
        s.run(10_100)
        assertTrue(s.agent.lamp.state is LampState.On)
        s.run(5_000)
        val before = s.count(Cmd.LAMP_OFF)
        s.sensor(0x04); s.run(100)
        assertTrue(s.agent.lamp.state is LampState.PersonWait)
        assertTrue("OFF sent at once", s.count(Cmd.LAMP_OFF) > before)
        s.sensor(0x00)
        s.run(14_000)
        assertTrue("still waiting inside the hold time", s.agent.lamp.state is LampState.PersonWait)
        s.run(1_500)
        assertTrue("full countdown again", s.agent.lamp.state is LampState.Countdown)
        s.run(9_000)
        assertEquals(1, s.count(Cmd.LAMP_ON))
        s.run(1_500)
        assertEquals("lamps back on for the rest", 2, s.count(Cmd.LAMP_ON))
        val left = s.agent.lamp.remainingMs(s.now)!!
        assertTrue("about 54 s left (5 s already used), not a fresh 60: $left", left in 52_000..56_000)
    }

    @Test fun personDuringCountdownWaits() {
        val s = Sim().started()
        assertTrue(s.lamp(countdown = 10_000).accepted)
        s.boardAnswersSensor()
        s.run(3_000)
        s.sensor(0x02); s.run(100); s.sensor(0x00)
        s.run(12_000)
        assertEquals("not on: waiting for 15 s clear, then a new countdown", 0, s.count(Cmd.LAMP_ON))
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
