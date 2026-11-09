package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

/**
 * E3: "not moving" from a pose stream that has stopped is only the last pose not changing.
 * Lamp checks and trips need a pose within [Tuning.poseStaleMs]; everything else keeps coming.
 */
class StaleReadingsTest {
    private val t = Tuning(poseStaleMs = 2_000)

    @Test fun lampsAreRefusedWithoutARecentPose() {
        val s = Sim(t).started()
        s.poseAlive = false
        s.run(1_900)
        assertFalse("still recent", Fault.NO_POSE in s.agent.faults(s.now))
        s.run(300)
        val f = s.agent.faults(s.now)
        assertTrue(f.toString(), Fault.NO_POSE in f)
        assertFalse("the base is still talking: only the pose is stale", Fault.SERIAL_DOWN in f || Fault.NO_CORE_DATA in f)
        assertFalse("the robot still reads as still", s.agent.motion.moving)
        val d = s.lamp()
        assertFalse(d.accepted)
        assertTrue(d.reasons.toString(), Fault.NO_POSE.text in d.reasons)
        assertEquals(Page.NOT_READY, Signage.of(s.agent.snapshot(s.now, 0)).page)
        s.poseAlive = true
        s.run(200)
        assertTrue("back once poses come again", s.lamp(id = "r2").accepted)
    }

    @Test fun aLitRunEndsWhenThePoseGoesStale() {
        val s = Sim(t).started()
        s.lamp(countdown = 5_000); s.boardAnswersSensor(); s.run(5_200)
        assertTrue(s.agent.lamp.state is LampState.On)
        s.poseAlive = false
        s.run(2_200)
        assertNull(s.agent.lamp.session)
        assertEquals(Fault.NO_POSE.text, s.agent.lamp.lastOffReason)
        assertEquals(OffKind.FAULT, s.agent.lamp.lastOffKind)
    }

    private fun routineSim(): Sim {
        val s = Sim(t, unlocked = true, chargeUnlocked = true, nav = SimNav(), tasksUnlocked = true).started()
        s.agent.task.setPoints(SimNav.TASK_POINTS, "charging_pile", pileGiven = true)
        s.setCore(charger = 0) // off the pile, so a trip sets off at once
        s.run(1_000)
        return s
    }

    private val routine = DisinfectionTask("t", "Ward A", listOf(TaskStop("Bed 1", 1)), delaySeconds = 15)

    @Test fun aRoutineWontStartWithoutARecentPoseAndTheTaskHasNoStalePose() {
        val s = routineSim()
        s.poseAlive = false
        s.run(2_200)
        val r = s.agent.robotNow(s.now)
        assertNull("a stale pose isn't passed on as where the robot is", r.pose)
        val d = s.agent.task.start(routine, "phone", "req-1", r)
        assertFalse(d.accepted)
        assertEquals(listOf(Fault.NO_POSE.text + "."), d.reasons)
        assertEquals(0, s.sent.count { it.second is NavToPoint })
    }

    @Test fun aTripInProgressFailsWhenThePoseGoesStale() {
        val s = routineSim()
        assertTrue(s.agent.task.start(routine, "phone", "req-1", s.agent.robotNow(s.now)).accepted)
        var waited = 0L
        while (!s.agent.motion.moving) { s.run(100); s.agent.renewLease("phone", s.now); waited += 100; check(waited < 10_000) }
        assertEquals(TaskStage.Travelling, s.agent.task.run?.stage)
        s.poseAlive = false
        s.run(2_300)
        val events = s.agent.task.events.map { it.detail }
        assertTrue(events.toString(), events.any { Fault.NO_POSE.text in it })
        assertTrue("the trip is cancelled", s.sent.any { it.second == Cmd.NAV_CANCEL })
        assertFalse(s.agent.lamp.state is LampState.On)
    }

    @Test fun theChargeTripWontGoOnAStalePose() {
        val s = Sim(t, chargeUnlocked = true).started()
        s.setCore(battery = 18, charger = 0)
        s.run(1_000)
        s.agent.charge.request("test", null, s.now)
        s.poseAlive = false
        s.run(t.chargeWarningMs + 3_000)
        assertEquals(0, s.sent.count { it.second is NavToPoint || it.second == Cmd.DOCK_START })
        assertTrue(s.agent.charge.word, s.agent.charge.word == "needed")
    }
}
