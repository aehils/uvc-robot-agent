package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

/**
 * A phone's Cancel and Resume for trips it didn't send: the robot's screen, its Resume, another
 * phone, the agent's own charge trip. `POST /v1/trip/cancel` needs no token (like STOP);
 * `POST /v1/trip/resume` drives, so it does.
 */
class TripControlsTest {
    private fun page(s: Sim) = Signage.of(s.agent.snapshot(s.now, 0)).page
    private fun api(s: Sim, pairing: Pairing? = null) =
        if (pairing == null) Api({ block -> block(s.agent) }, { s.now }, { 0L }, "test")
        else Api({ block -> block(s.agent) }, { s.now }, { 0L }, "test", pairing)

    private fun stoppedOnTheWayTo(s: Sim, goal: String) {
        s.feed("nav_result{1 0 $goal 6.3 0.0}")
        s.run(300)
        s.setCore(button = 0); s.run(500)
        s.feed("nav_result{4 0 $goal 0 1.0}")
        s.run(200)
        s.setCore(button = 1); s.run(500)
    }

    @Test fun cancelEndsATripThePhoneDidNotSend() {
        val s = Sim().started()
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(300)
        s.clearSent()
        val r = api(s).handle("POST", "/v1/trip/cancel", "{}")
        assertEquals(r.json, 200, r.code)
        assertTrue(Cmd.NAV_CANCEL in s.cmds())
        assertFalse("not docking, so no dock cancel", Cmd.DOCK_STOP in s.cmds())
        assertEquals("and over the web API too", s.agent.rosIp, s.agent.takeNavCancel())
        s.feed("nav_result{4 0 Point 1 0 1.0}")
        s.run(200)
        assertEquals(Page.READY, page(s))
    }

    @Test fun cancelAnswersTripStoppedOnTheRobotScreen() {
        val s = Sim().started()
        stoppedOnTheWayTo(s, "Point 1")
        assertEquals(Page.TRIP_STOPPED, page(s))
        assertEquals(200, api(s).handle("POST", "/v1/trip/cancel", "").code)
        s.run(200)
        assertEquals(Page.READY, page(s))
        assertNull(s.agent.snapshot(s.now, 0).stoppedTrip)
    }

    @Test fun cancelOnTheWayToTheChargerAlsoStopsDocking() {
        val s = Sim().started()
        s.setCore(charger = 0); s.run(1000)
        s.feed("nav_result{1 0 charging_approach 1.2 1.0}")
        s.run(300)
        s.clearSent()
        assertEquals(emptyList<String>(), s.agent.cancelTrip(s.now))
        assertTrue(Cmd.NAV_CANCEL in s.cmds())
        assertTrue(Cmd.DOCK_STOP in s.cmds())
    }

    @Test fun cancelCallsOffTheAgentsOwnChargeTrip() {
        val s = Sim(chargeUnlocked = true).started()
        s.setCore(charger = 0); s.run(1000)
        assertEquals(emptyList<String>(), s.agent.requestLocalCharge(s.now))
        s.run(200)
        assertTrue(s.agent.charge.active)
        assertEquals(emptyList<String>(), s.agent.cancelTrip(s.now))
        assertFalse(s.agent.charge.active)
        assertEquals("Cancelled from a phone", s.agent.charge.lastResult)
    }

    @Test fun nothingToCancelSaysSoAndSendsNothing() {
        val s = Sim().started()
        s.clearSent()
        val r = api(s).handle("POST", "/v1/trip/cancel", "")
        assertEquals(409, r.code)
        assertTrue(r.json.contains("The robot has no trip to cancel."))
        assertTrue(s.cmds().isEmpty())
    }

    @Test fun resumeFromAPhoneDrivesOnLikeTheRobotScreensResume() {
        val s = Sim(tasksUnlocked = true).started()
        stoppedOnTheWayTo(s, "Point 1")
        s.clearSent()
        val r = api(s).handle("POST", "/v1/trip/resume", "")
        assertEquals(r.json, 200, r.code)
        assertEquals(listOf(NavToPoint("Point 1")), s.cmds().filterIsInstance<NavToPoint>())
        assertNull(s.agent.snapshot(s.now, 0).stoppedTrip)
    }

    @Test fun resumeIsRefusedWhileTheEstopIsStillDown() {
        val s = Sim(tasksUnlocked = true).started()
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(300)
        s.setCore(button = 0); s.run(500)
        s.clearSent()
        val r = api(s).handle("POST", "/v1/trip/resume", "")
        assertEquals(409, r.code)
        assertTrue(r.json.contains(Fault.ESTOP.text))
        assertTrue(s.cmds().none { it.moves })
    }

    @Test fun resumeNeedsAPairedPhoneButCancelNeverDoes() {
        val s = Sim(tasksUnlocked = true).started()
        stoppedOnTheWayTo(s, "Point 1")
        val pairing = Pairing(MemoryTokenStore(), required = { true }, now = { s.now })
        val a = api(s, pairing)
        assertEquals(401, a.handle("POST", "/v1/trip/resume", "").code)
        assertEquals("still stopped: nothing drove", Page.TRIP_STOPPED, page(s))
        assertEquals(200, a.handle("POST", "/v1/trip/cancel", "").code)
    }

    @Test fun aPhoneStopMidTripShowsTripStoppedForResumeOrCancel() {
        val s = Sim(tasksUnlocked = true).started()
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(300)
        assertEquals(200, api(s).handle("POST", "/v1/stop", """{"reason":"test"}""").code)
        s.feed("nav_result{4 0 Point 1 0 1.0}") // the phone's cancel_goal lands
        s.run(200)
        val sign = Signage.of(s.agent.snapshot(s.now, 0))
        assertEquals(Page.TRIP_STOPPED, sign.page)
        assertEquals(listOf("Going to Point 1", "Stopped from a phone"), sign.lines)
        val json = s.agent.snapshot(s.now, 0).toJson()
        assertTrue(json, json.contains("\"stoppedByPhone\":\"Point 1\""))
        assertTrue("phones offer to resume an e-stop's stop by themselves, never a STOP's", json.contains("\"stoppedByEstop\":null"))
        s.run(5_000) // STOP's lamp OFF is confirmed first
        s.clearSent()
        assertEquals(emptyList<String>(), s.agent.resumeStoppedTrip(s.now))
        assertEquals(listOf(NavToPoint("Point 1")), s.cmds().filterIsInstance<NavToPoint>())
    }

    @Test fun aPhoneStopAfterTheEstopTurnsItIntoAStopNoPhoneWillResume() {
        val s = Sim().started()
        stoppedOnTheWayTo(s, "Point 1")
        assertTrue(s.agent.snapshot(s.now, 0).toJson().contains("\"stoppedByEstop\":\"Point 1\""))
        api(s).handle("POST", "/v1/stop", "{}")
        s.run(200)
        val json = s.agent.snapshot(s.now, 0).toJson()
        assertTrue(json, json.contains("\"stoppedByEstop\":null"))
        assertTrue(json.contains("\"stoppedByPhone\":\"Point 1\""))
        assertEquals(Page.TRIP_STOPPED, page(s))
    }

    @Test fun thePhonesOwnStopOnSeeingTheEstopKeepsItTheEstops() {
        // Phones send STOP when they see the e-stop pressed: here while the robot already knows.
        val s = Sim().started()
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(300)
        s.setCore(button = 0); s.run(500)
        api(s).handle("POST", "/v1/stop", """{"reason":"e-stop pressed: trip cancelled"}""")
        s.setCore(button = 1); s.run(500)
        val json = s.agent.snapshot(s.now, 0).toJson()
        assertTrue(json, json.contains("\"stoppedByEstop\":\"Point 1\""))
    }

    @Test fun aPhonesStopThatLandsJustBeforeTheRobotSeesTheEstopIsStillTheEstops() {
        val s = Sim().started()
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(300)
        api(s).handle("POST", "/v1/stop", """{"reason":"e-stop pressed: trip cancelled"}""")
        s.run(200)
        s.setCore(button = 0); s.run(500)
        s.setCore(button = 1); s.run(500)
        val json = s.agent.snapshot(s.now, 0).toJson()
        assertTrue(json, json.contains("\"stoppedByEstop\":\"Point 1\""))
    }

    @Test fun anEstopLongAfterAPhonesStopLeavesItThePhones() {
        val s = Sim().started()
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(300)
        api(s).handle("POST", "/v1/stop", "{}")
        s.run(TripTracker.PHONE_STOP_ESTOP_MS + 1_000)
        s.setCore(button = 0); s.run(500)
        s.setCore(button = 1); s.run(500)
        val json = s.agent.snapshot(s.now, 0).toJson()
        assertTrue("never offered to resume by itself", json.contains("\"stoppedByEstop\":null"))
    }

    @Test fun lampOffFromAPhoneIsNotAStopOfTheTrip() {
        val s = Sim().started()
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(300)
        api(s).handle("POST", "/v1/lamp/off", "{}")
        s.run(200)
        assertNull(s.agent.snapshot(s.now, 0).stoppedTrip)
        assertEquals("Point 1", s.agent.snapshot(s.now, 0).tripGoal)
    }

    @Test fun aRoutinesTripIsTheRoutinesToEnd() {
        val s = Sim(nav = SimNav(), tasksUnlocked = true).started(); s.run(2500)
        val task = DisinfectionTask("local", "Ward A", listOf(TaskStop("Bed 1", 1)), whenDone = WhenDone.STAY)
        s.agent.task.saveRoutine(task)
        assertTrue(s.agent.startLocalRoutine(task.id, SimNav.TASK_POINTS, "charging_pile", "r1", s.now).accepted)
        s.run(500)
        assertTrue(s.agent.task.holdsRobot)
        assertEquals(listOf("A routine is driving the robot: end the routine instead."), s.agent.cancelTrip(s.now))
    }
}
