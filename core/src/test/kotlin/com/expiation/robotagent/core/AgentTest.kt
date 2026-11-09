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

    @Test fun hostnameComesOverHttpWhenSerialNeverAnswers() {
        val s = Sim().started()
        assertNull("no address yet: nothing to ask", s.agent.hostnameToFetch(s.now))
        s.feed("ip:WardNet:192.168.0.115")
        assertNull("serial gets its 3 s first", s.agent.hostnameToFetch(s.now))
        s.run(Agent.HOSTNAME_SERIAL_WAIT_MS)
        assertEquals("192.168.0.115", s.agent.hostnameToFetch(s.now))
        assertNull("not again straight away", s.agent.hostnameToFetch(s.now))
        s.agent.onHostnameHttp(null)                      // the call failed
        s.run(Agent.HOSTNAME_RETRY_MS)
        assertEquals("192.168.0.115", s.agent.hostnameToFetch(s.now))
        s.agent.onHostnameHttp("""{"hostname":"wbot11u-251022-003-007"}""")
        assertEquals("wbot11u-251022-003-007", s.agent.rosHostname)
        assertTrue(s.agent.snapshot(s.now, 0).toJson().contains("\"hostname\":\"wbot11u-251022-003-007\""))
        s.run(Agent.HOSTNAME_RETRY_MS)
        assertNull("named: stop asking", s.agent.hostnameToFetch(s.now))
    }

    @Test fun aSerialHostnameIsNeverOverwrittenAndBadBodiesAreIgnored() {
        val s = Sim().started()
        s.feed("hostname:wbot-serial")
        s.feed("ip:WardNet:192.168.0.115")
        s.run(10_000)
        assertNull(s.agent.hostnameToFetch(s.now))
        s.agent.onHostnameHttp("""{"hostname":"other"}""")
        assertEquals("wbot-serial", s.agent.rosHostname)
        for (bad in listOf("not json", """{"hostname":""}""", """{"hostname":"a b"}""", """{"hostname":5}""", "[]", null))
            assertNull(bad, Agent.parseHostname(bad))
    }

    @Test fun pressingTheEstopCancelsNavigationOnceBothWays() {
        val s = Sim().started()
        s.feed("ip:WardNet:192.168.0.115")
        s.run(1_000)
        assertNull("nothing owed before a press", s.agent.takeNavCancel())
        s.clearSent()
        s.setCore(button = 0); s.run(500)
        assertEquals(1, s.count(Cmd.NAV_CANCEL))
        assertEquals("192.168.0.115", s.agent.takeNavCancel())
        assertNull("once per press", s.agent.takeNavCancel())
        s.run(2_000)
        assertEquals("not again while held", 1, s.count(Cmd.NAV_CANCEL))
        s.setCore(button = 1); s.run(1_000)
        assertEquals("nothing on release", 1, s.count(Cmd.NAV_CANCEL))
        s.setCore(button = 0); s.run(500)
        assertEquals("a second press cancels again", 2, s.count(Cmd.NAV_CANCEL))
    }

    @Test fun startingWithTheEstopAlreadyPressedSendsNoCancel() {
        val s = Sim()
        s.setCore(button = 0)
        s.started(); s.run(2_000)
        assertEquals(0, s.count(Cmd.NAV_CANCEL))
    }

    @Test fun stateJsonHasTheSpecShape() {
        val s = Sim().started()
        val j = s.agent.snapshot(s.now, 1793449020000).toJson()
        for (k in listOf("\"api\":1", "\"lamp\":{", "\"state\":\"off\"", "\"sensor\":{", "\"robot\":{", "\"battery\":100", "\"faults\":["))
            assertTrue(k, j.contains(k))
    }
}
