package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

/** The failures found by the 2026-11-10 audit, each pinned now that it's fixed. */
class AuditFixesTest {
    private fun routineSim(speed: Double = 0.2): Sim {
        val s = Sim(chargeUnlocked = true, nav = SimNav(speed = speed), tasksUnlocked = true).started()
        s.agent.task.setPoints(SimNav.TASK_POINTS, "charging_pile", pileGiven = true)
        s.setCore(charger = 0); s.run(1_000)
        return s
    }

    private fun keepLease(s: Sim, ms: Long) { var left = ms; while (left > 0) { s.agent.renewLease("phone", s.now); s.run(1_000); left -= 1_000 } }

    @Test fun aProgramSpammingCodesDoesntKeepAPersonOut() {
        var clock = 0L
        val p = Pairing(MemoryTokenStore(), required = { true }, now = { clock })
        p.ask(); val code = p.shownCode()!!
        val wrong = if (code == "123456") "654321" else "123456"
        // A program at one address tries as fast as it's let through...
        repeat(20) { p.pair(wrong, "10.0.0.66"); clock += 50 }
        // ...and the person's phone, at its own address, still gets its try.
        assertTrue(p.pair(code, "10.0.0.20") is Pairing.Result.Paired)
    }

    @Test fun allCallersTogetherGetTenTriesASecond() {
        var clock = 0L
        val p = Pairing(MemoryTokenStore(), required = { true }, now = { clock })
        p.ask(); val code = p.shownCode()!!
        val wrong = if (code == "123456") "654321" else "123456"
        val answers = (1..15).map { p.pair(wrong, "10.0.1.$it") }
        assertEquals(10, answers.count { it == Pairing.Result.Wrong })
        assertEquals(5, answers.count { it == Pairing.Result.TooFast })
        clock += 1_000
        assertTrue(p.pair(code, "10.0.0.20") is Pairing.Result.Paired)
    }

    @Test fun aChargeTripToAPointNotOnTheMapFailsAtOnceWithTheReason() {
        val s = Sim(chargeUnlocked = true).started()
        s.setCore(charger = 0); s.x = 3.0; s.run(5_000) // away from its pile (and still again), so it drives there
        s.agent.requestLocalCharge(s.now)
        s.run(Tuning().chargeWarningMs + 500)
        assertEquals("going", s.agent.charge.word)
        s.feed("nav_result{6 -3 charging_pile 0 0}")
        s.run(200)
        assertEquals("failed", s.agent.charge.word)
        assertTrue(s.agent.charge.lastResult, s.agent.charge.lastResult!!.contains("refused the trip to charging_pile"))
    }

    @Test fun switchedOnWithNoPhoneTheRobotNeverDrivesOff() {
        val s = Sim(chargeUnlocked = true).started()
        s.setCore(charger = 1) // unpacked off its pile, battery full
        s.run(5 * 60_000)
        assertFalse(s.agent.charge.active)
        assertTrue(s.cmds().none { it.moves })
    }

    @Test fun aStaleCancelLineForAnotherPointLeavesARoutineTripAlone() {
        val s = routineSim()
        val r = DisinfectionTask("t", "Ward A", listOf(TaskStop("Bed 3", 1)), delaySeconds = 15)
        assertTrue(s.agent.task.start(r, "phone", "req-1", s.agent.robotNow(s.now)).accepted)
        keepLease(s, 3_000)
        s.clearSent()
        s.feed("nav_result{4 0 Point 1 0 5.1}") // as seen for 3 min after an e-stop cancel on 2026-11-09
        s.feed("nav_result{4 0 -1 0 0.0}")
        keepLease(s, 3_000)
        assertEquals(TaskStage.Travelling, s.agent.task.run!!.stage)
        assertFalse(Cmd.NAV_CANCEL in s.cmds())
    }

    @Test fun aStaleCancelForThisPointIsIgnoredWhileTheRobotDrivesOn() {
        val s = routineSim()
        val r = DisinfectionTask("t", "Ward A", listOf(TaskStop("Bed 3", 1)), delaySeconds = 15)
        assertTrue(s.agent.task.start(r, "phone", "req-1", s.agent.robotNow(s.now)).accepted)
        keepLease(s, 3_000)
        s.feed("nav_result{4 0 Bed 3 0 1.0}")
        keepLease(s, 6_000)
        assertEquals("the robot kept moving: a stale line", TaskStage.Travelling, s.agent.task.run!!.stage)
    }

    @Test fun aRealCancelStillEndsTheTrip() {
        val s = routineSim()
        s.nav!!.ignoresTrips = false
        val r = DisinfectionTask("t", "Ward A", listOf(TaskStop("Bed 3", 1)), delaySeconds = 15)
        assertTrue(s.agent.task.start(r, "phone", "req-1", s.agent.robotNow(s.now)).accepted)
        keepLease(s, 3_000)
        s.nav.speed = 0.0 // it stops where it is
        s.feed("nav_result{4 0 Bed 3 0 1.0}")
        keepLease(s, 5_000)
        assertTrue(s.agent.task.run!!.stage.toString(), s.agent.task.run!!.stage is TaskStage.Retrying)
    }

    @Test fun theScreenKeepsTheTripThroughStaleLines() {
        val s = Sim().started()
        s.feed("nav_result{1 0 Bed 2 3.0 0.0}")
        s.feed("nav_result{4 0 -1 0 0.0}")
        s.feed("nav_result{4 0 Point 1 0 5.1}")
        s.run(200)
        assertEquals("Bed 2", s.agent.snapshot(s.now, 0).tripGoal)
        s.feed("nav_result{3 0 Bed 2 0.0 3.0}")
        s.run(200)
        assertNull(s.agent.snapshot(s.now, 0).tripGoal)
    }

    @Test fun movementCanHoldARunOffForTenMinutesAtMost() {
        val s = Sim(unlocked = true).started()
        assertTrue(s.lamp(ms = 60_000, countdown = 5_000).accepted)
        s.boardAnswersSensor(); s.run(5_500)
        assertTrue(s.agent.lamp.state is LampState.On)
        var held = 0L
        while (s.agent.lamp.session != null && held < 11 * 60_000) { s.sensor(0x04); s.run(1_000); held += 1_000 }
        assertNull("given up", s.agent.lamp.session)
        assertTrue("$held", held in 10 * 60_000L..10 * 60_000L + 20_000)
        assertEquals(OffKind.BLOCKED, s.agent.lamp.lastOffKind)
        assertEquals(LampController.BLOCKED_TEXT, s.agent.lamp.lastOffReason)
        assertEquals(listOf("Movement kept UV off"), Signage.of(s.agent.snapshot(s.now, 0)).lines)
    }

    @Test fun aRoutineSkipsAStopMovementBlocksAndGoesOn() {
        val s = routineSim(speed = 1.0)
        val r = DisinfectionTask("t", "Ward A", listOf(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1)), delaySeconds = 10)
        assertTrue(s.agent.task.start(r, "phone", "req-1", s.agent.robotNow(s.now)).accepted)
        // At Bed 1, something keeps moving.
        var t = 0L
        while (s.agent.task.run?.stop?.point == "Bed 1" && t < 15 * 60_000) {
            if (s.agent.task.run?.stage == TaskStage.Disinfecting) s.sensor(0x02)
            s.agent.renewLease("phone", s.now); s.run(1_000); t += 1_000
        }
        assertEquals("on to the next stop", "Bed 2", s.agent.task.run?.stop?.point)
        // Bed 2 is quiet: it finishes there.
        keepLease(s, 4 * 60_000)
        val rep = s.agent.task.lastReport!!
        assertEquals(listOf("Bed 1"), rep.skipped)
        assertTrue(rep.notReached.isEmpty())
        assertFalse(rep.good)
        assertEquals("Ward A ended incomplete", rep.title)
        assertTrue(rep.detail, rep.detail.contains("skipped, kept moving: Bed 1"))
        assertTrue(TaskReport.toJson(rep), TaskReport.toJson(rep).contains("SKIPPED"))
    }
}
