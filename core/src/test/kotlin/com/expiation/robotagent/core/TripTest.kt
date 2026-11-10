package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

/**
 * The trip under way, from `nav_result` (the lines are from our robot's capture of 2026-11-10),
 * and what the robot's screen shows for it.
 */
class TripTest {
    private fun page(s: Sim) = Signage.of(s.agent.snapshot(s.now, 0))

    @Test fun movingShowsForTheWholeTripNotOnlyWhileTheWheelsTurn() {
        val s = Sim().started()
        s.feed("nav_result{6 0 Point 1 0 0}")
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(500)
        assertFalse("the Sim's robot stands still, as in a turn's still moment", s.agent.motion.moving)
        assertEquals(Page.MOVING, page(s).page)
        assertEquals("Point 1", s.agent.snapshot(s.now, 0).tripGoal)
        s.feed("nav_result{3 0 Point 1 0.1 6.1}")
        s.run(200)
        assertEquals(Page.READY, page(s).page)
        assertNull(s.agent.snapshot(s.now, 0).tripGoal)
    }

    @Test fun theIdleLinesNameNoGoalAndChangeNothing() {
        val s = Sim().started()
        s.feed("nav_result{0 0 -1 0 0}")
        s.feed("nav_result{4 0 -1 0 0.0}")
        s.run(200)
        assertEquals(Page.READY, page(s).page)
    }

    @Test fun goToChargerShowsGoingToChargeThroughDockingUntilItCharges() {
        val s = Sim().started()
        s.setCore(charger = 0)
        s.run(500)
        s.feed("nav_result{6 0 charging_approach 0 0}")
        s.feed("nav_result{1 0 charging_approach 1.2 1.0}")
        s.run(500)
        assertEquals(Page.TO_CHARGER, page(s).page)
        assertEquals("GOING TO CHARGE", page(s).title)
        s.feed("nav_result{3 0 charging_approach 0.0 2.2}")
        s.feed("nav_result{0 0 -1 0 0}")
        s.run(5_000)
        assertEquals("docking: still going to charge", Page.TO_CHARGER, page(s).page)
        s.setCore(charger = 2)
        s.run(1_000)
        assertEquals(Page.READY, page(s).page)
    }

    @Test fun aChargerTripThatNeverDocksStopsShowingAfterTheDockWait() {
        val s = Sim().started()
        s.setCore(charger = 0)
        s.feed("nav_result{1 0 charging_approach 1.2 1.0}")
        s.feed("nav_result{3 0 charging_approach 0.0 2.2}")
        s.run(TripTracker.DOCK_WAIT_MS + 500)
        assertEquals(Page.READY, page(s).page)
    }

    @Test fun theEstopMidTripSaysWhereItWasGoingUntilCancelledOnTheScreen() {
        val s = Sim().started()
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(500)
        s.clearSent()
        s.setCore(button = 0)
        s.run(500)
        assertTrue("the press cancels the trip", Cmd.NAV_CANCEL in s.cmds())
        s.feed("nav_result{4 0 Point 1 0 1.0}")
        s.run(200)
        val pressed = page(s)
        assertEquals(Page.TRIP_STOPPED, pressed.page)
        assertEquals(listOf("Going to Point 1", "E-stop pressed"), pressed.lines)

        s.setCore(button = 1)
        s.run(5_000)
        val released = page(s)
        assertEquals("still there after release", Page.TRIP_STOPPED, released.page)
        assertEquals(listOf("Going to Point 1", "Stopped by the e-stop"), released.lines)
        assertEquals("Point 1", s.agent.snapshot(s.now, 0).stoppedTrip)
        assertTrue(s.agent.snapshot(s.now, 0).toJson().contains("\"stoppedByEstop\":\"Point 1\""))

        s.clearSent()
        s.agent.cancelStoppedTrip()
        assertTrue("Cancel cancels again, to be sure", Cmd.NAV_CANCEL in s.cmds())
        assertEquals(s.agent.rosIp, s.agent.takeNavCancel())
        s.run(200)
        assertEquals(Page.READY, page(s).page)
    }

    @Test fun anEstopOnTheWayToTheChargerNamesTheCharger() {
        val s = Sim().started()
        s.feed("nav_result{1 0 charging_approach 1.2 1.0}")
        s.run(300)
        s.setCore(button = 0)
        s.run(500)
        assertEquals(listOf("Going to the charger", "E-stop pressed"), page(s).lines)
    }

    @Test fun aNewTripOrAUvRunClearsTheStoppedTrip() {
        val s = Sim(unlocked = true).started()
        s.feed("nav_result{1 0 Point 1 6.3 0.0}")
        s.run(300)
        s.setCore(button = 0); s.run(500); s.setCore(button = 1); s.run(500)
        assertEquals(Page.TRIP_STOPPED, page(s).page)
        s.feed("nav_result{1 0 Point 2 3.0 0.0}")
        s.run(300)
        assertNull(s.agent.snapshot(s.now, 0).stoppedTrip)
        assertEquals(Page.MOVING, page(s).page)

        s.setCore(button = 0); s.run(500); s.setCore(button = 1); s.run(500)
        assertEquals("Point 2", s.agent.snapshot(s.now, 0).stoppedTrip)
        assertTrue(s.lamp().accepted)
        assertNull(s.agent.snapshot(s.now, 0).stoppedTrip)
    }

    private fun stoppedOnTheWayTo(s: Sim, goal: String) {
        s.feed("nav_result{1 0 $goal 6.3 0.0}")
        s.run(300)
        s.setCore(button = 0); s.run(500)
        s.feed("nav_result{4 0 $goal 0 1.0}")
        s.run(200)
    }

    @Test fun resumeDrivesOnToThePointOnceTheEstopIsUp() {
        val s = Sim(tasksUnlocked = true).started()
        stoppedOnTheWayTo(s, "Point 1")
        assertEquals(listOf(Fault.ESTOP.text), s.agent.resumeStoppedTrip(s.now))
        assertFalse(s.cmds().any { it is NavToPoint })
        s.setCore(button = 1); s.run(500)
        s.clearSent()
        assertEquals(emptyList<String>(), s.agent.resumeStoppedTrip(s.now))
        assertEquals(listOf(NavToPoint("Point 1")), s.cmds().filterIsInstance<NavToPoint>())
        assertNull(s.agent.snapshot(s.now, 0).stoppedTrip)
    }

    @Test fun resumeNeedsTheRoutinesLockOpenAndSendsNothingOtherwise() {
        val s = Sim(tasksUnlocked = false).started()
        stoppedOnTheWayTo(s, "Point 1")
        s.setCore(button = 1); s.run(500)
        s.clearSent()
        assertEquals(listOf("Driving from the robot is not enabled on this robot."), s.agent.resumeStoppedTrip(s.now))
        assertTrue(s.cmds().none { it.moves })
        assertEquals("the page stays, so Cancel is still there", Page.TRIP_STOPPED, page(s).page)
    }

    @Test fun resumeIsRefusedDuringAUvRun() {
        val s = Sim(unlocked = true, tasksUnlocked = true).started()
        stoppedOnTheWayTo(s, "Point 1")
        s.setCore(button = 1); s.run(500)
        // A UV run clears the stopped trip, so there is nothing to resume.
        assertTrue(s.lamp().accepted)
        assertEquals(listOf("There is no stopped trip to resume."), s.agent.resumeStoppedTrip(s.now))
    }

    @Test fun resumingAChargerTripIsTheAgentsOwnChargeTrip() {
        val s = Sim(chargeUnlocked = true).started()
        s.setCore(charger = 0); s.run(300)
        stoppedOnTheWayTo(s, "charging_approach")
        s.setCore(button = 1); s.run(500)
        assertEquals(emptyList<String>(), s.agent.resumeStoppedTrip(s.now))
        s.run(200)
        assertTrue(s.agent.charge.active)
        assertEquals(Page.TO_CHARGER, page(s).page)
    }

    @Test fun pushingTheRobotWithNoTripStillShowsMovingAndNoStoppedTrip() {
        val s = Sim().started()
        s.setCore(button = 0); s.run(500); s.setCore(button = 1); s.run(500)
        assertNull(s.agent.snapshot(s.now, 0).stoppedTrip)
        s.x += 1.0
        s.run(300)
        assertEquals(Page.MOVING, page(s).page)
    }
}
