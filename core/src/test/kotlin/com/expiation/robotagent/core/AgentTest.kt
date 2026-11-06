package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

class AgentTest {
    @Test fun quietDockedRobotHasNoFaultsButTheLock() {
        val s = Sim(unlocked = false).started()
        s.run(5_000)
        assertEquals(listOf(Fault.LOCKED), s.agent.faults(s.now))
        val st = s.agent.snapshot(s.now, 0)
        assertEquals(100, st.battery)
        assertEquals(true, st.charging)
        assertEquals(false, st.estop)
        assertTrue(st.rates["nav:pose"]!! in 9.0..11.0)
    }

    @Test fun sensorHoldsPersonAfterTheLastMovement() {
        val s = Sim().started()
        s.agent.setSensorManual(true, s.now)
        s.boardAnswersSensor()
        assertEquals(SensorTracker.Mode.ON, s.agent.sensor.mode)
        s.sensor(0x08); s.run(100); s.sensor(0)
        s.run(10_000)
        assertTrue(s.agent.sensor.person(s.now))
        s.run(5_100)
        assertFalse(s.agent.sensor.person(s.now))
        assertTrue(s.agent.sensor.bitLastSeen.containsKey(0x08))
    }

    @Test fun manualSensorStaysOnAfterARun() {
        val s = Sim().started()
        s.agent.setSensorManual(true, s.now); s.boardAnswersSensor()
        s.lamp(countdown = 5_000)
        s.agent.stop("x", s.now)
        assertEquals(SensorTracker.Mode.ON, s.agent.sensor.mode)
    }

    @Test fun logKeepsEventsAndSkipsSteadyStreams() {
        val s = Sim().started()
        s.run(3_000)
        s.feed("nav_result{3 0 0 0}")
        val kinds = s.agent.logLines().map { it.kind }
        assertTrue(kinds.contains("nav_result"))
        assertFalse(kinds.contains("nav:pose"))
        assertEquals("core_data logged once while unchanged", 1, kinds.count { it == "core_data" })
    }

    @Test fun stateJsonHasTheSpecShape() {
        val s = Sim().started()
        val j = s.agent.snapshot(s.now, 1793449020000).toJson()
        for (k in listOf("\"api\":1", "\"lamp\":{", "\"state\":\"off\"", "\"sensor\":{", "\"robot\":{", "\"battery\":100", "\"faults\":["))
            assertTrue(k, j.contains(k))
    }
}
