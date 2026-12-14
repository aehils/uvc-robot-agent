package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

/**
 * Phase 2 (R20–R28): the phone's task tests (DriveControllerTest, "disinfection tasks"), ported to
 * the robot, against the simulated base driving over serial. Nothing here reaches a real robot.
 */
class TaskEngineTest {
    private val base = Tuning()

    private class Robot(val sim: Sim) {
        val a get() = sim.agent
        val e get() = sim.agent.task
        /** The phone: renews the lease every 2 s and talks to the robot, while true. */
        var phoneHere = true
        var phone = "phone"
        private var lastLease = 0L

        fun step() {
            sim.run(100)
            if (phoneHere && sim.now - lastLease >= 2_000) {
                a.phoneSeen(sim.now, phone)
                a.renewLease(phone, sim.now)
                lastLease = sim.now
            }
            assertFalse("lamps on while the robot moves\n" + log(), a.motion.moving && a.lamp.state is LampState.On)
        }

        fun run(ms: Long) { var left = ms; while (left > 0) { step(); left -= 100 } }

        fun until(maxMs: Long = 120_000, cond: () -> Boolean): Long {
            val start = sim.now
            while (!cond()) {
                check(sim.now - start < maxMs) { "timed out\n" + log() }
                step()
            }
            return sim.now - start
        }

        fun r() = a.robotNow(sim.now)
        fun start(task: DisinfectionTask, id: String = "req-${sim.now}") = e.start(task, phone, id, r())
        fun log() = (e.events.map { "task  ${it.what}: ${it.detail}" } + a.lamp.events.map { "lamp  ${it.what}: ${it.detail}" } +
            a.charge.events.map { "charge ${it.what}: ${it.detail}" }).joinToString("\n")
        fun logged(text: String) = e.events.any { text in it.detail }
        fun uvOn() = a.lamp.state is LampState.On
        fun report() = e.lastReport!!
        fun trips() = sim.sent.count { it.second is NavToPoint }
        fun tripsTo(p: String) = sim.sent.count { it.second == NavToPoint(p) }
    }

    private fun robot(t: Tuning = base, tasksUnlocked: Boolean = true, chargeUnlocked: Boolean = true, nav: SimNav = SimNav(),
                      store: TaskStore = MemoryTaskStore()): Robot {
        val s = Sim(t, unlocked = true, chargeUnlocked = chargeUnlocked, nav = nav, tasksUnlocked = tasksUnlocked, taskStore = store).started()
        s.agent.task.setPoints(SimNav.TASK_POINTS, "charging_pile", pileGiven = true)
        return Robot(s)
    }

    private fun task(vararg stops: TaskStop, rounds: Int = 1, whenDone: WhenDone = WhenDone.STAY) =
        DisinfectionTask("t", "Ward A", stops.toList(), delaySeconds = 15, rounds = rounds, whenDone = whenDone)

    // ------------------------------------------------------------------ a routine, start to end

    @Test fun aTaskGoesToEachPointRunsTheLampsThereThenGoesToCharge() {
        val r = robot()
        assertTrue(r.sim.charging)
        assertTrue(r.start(task(TaskStop("Bed 1", 1), TaskStop("Bed 2", 2), whenDone = WhenDone.CHARGER)).accepted)
        assertTrue(r.log(), r.logged("Task \"Ward A\" started: 2 point(s), 3 min of UV"))

        r.until { r.a.lamp.state is LampState.Countdown }
        assertEquals("Bed 1", r.e.atPoint)
        assertEquals(3.0, r.sim.x, 0.05)
        assertFalse("not before the countdown", r.uvOn())
        r.until { r.uvOn() }

        r.until(400_000) { r.e.run == null }
        val rep = r.report()
        assertTrue(rep.completed)
        assertEquals(listOf("Bed 1" to StopOutcome.DONE, "Bed 2" to StopOutcome.DONE), rep.results.map { it.point to it.outcome })
        assertEquals(60_000.0, rep.results[0].uvMs.toDouble(), 1_000.0)
        assertEquals(120_000.0, rep.results[1].uvMs.toDouble(), 1_000.0)
        assertEquals(4.0, r.sim.y, 0.05) // Bed 2
        assertTrue(r.log(), r.logged("Task \"Ward A\" finished: 2 of 2 stop(s) disinfected"))

        // Then back to the charger (with the usual warning), lamps off all the way.
        r.until { r.sim.charging }
        assertEquals(1.0, r.sim.x, 0.05)
        assertFalse(r.uvOn())
        r.run(1_000)
        assertEquals(r.log(), "Docked and charging", r.a.charge.lastResult)
    }

    @Test fun startDisinfectionVisitsEveryPointThenDocksOnTheCharger() {
        val r = robot()
        val route = DisinfectionTask.route(SimNav.TASK_POINTS, minutes = 1, delaySeconds = 15)
        assertEquals(SimNav.TASK_POINTS.map { TaskStop(it.name, 1) }, route.stops)
        assertTrue(r.start(route, id = "first").accepted)
        assertEquals("a repeated request gets the first answer", true, r.start(route, id = "first").accepted)
        assertEquals("already running: refused", listOf("Another task is running."), r.start(route, id = "second").reasons)

        r.until(600_000) { r.e.run == null }
        val rep = r.report()
        assertTrue(r.log(), rep.completed)
        assertEquals(SimNav.TASK_POINTS.map { it.name to StopOutcome.DONE }, rep.results.map { it.point to it.outcome })
        r.until { r.sim.charging }
        assertFalse(r.uvOn())
    }

    @Test fun startDisinfectionIsRefusedWithNoPointsOnTheMap() {
        val r = robot()
        r.e.setPoints(emptyList(), "charging_pile", true)
        val route = DisinfectionTask.route(r.e.points, 1, 15)
        assertEquals("Add a point to the task first.", r.start(route).reasons.single())
        assertNull(r.e.run)
    }

    @Test fun roundsRepeatTheStopsWithoutATripToWhereTheRobotAlreadyIs() {
        val r = robot()
        r.start(task(TaskStop("Bed 1", 1), rounds = 2))
        r.until(300_000) { r.e.run == null }
        assertEquals("round 2 starts where round 1 ended\n" + r.log(), 1, r.trips())
        val rep = r.report()
        assertTrue(rep.completed)
        assertEquals(listOf(1, 2), rep.results.map { it.round })
        assertTrue(rep.results.all { it.outcome == StopOutcome.DONE })
        assertEquals("Bed 1", r.e.atPoint) // STAY: no trip to the charger
        r.run(30_000)
        assertFalse(r.sim.charging)
    }

    @Test fun aRoutineStandingOnItsPointAlreadyDoesntDriveThere() {
        val r = robot()
        r.sim.setCore(charger = 0)
        r.sim.x = 3.0 // Bed 1, without a trip
        r.run(1_500)
        r.start(task(TaskStop("Bed 1", 1)))
        r.until { r.a.lamp.state is LampState.Countdown }
        assertEquals(0, r.trips())
    }

    @Test fun stopMidTaskEndsItWithTheLampsOff() {
        val r = robot()
        r.start(task(TaskStop("Bed 1", 5), TaskStop("Bed 2", 5)))
        r.until { r.uvOn() }
        r.run(30_000)
        r.a.stop("STOP pressed", r.sim.now)
        assertNull(r.e.run)
        val rep = r.report()
        assertFalse(rep.completed)
        assertEquals("STOP pressed", rep.reason)
        assertEquals(StopOutcome.INTERRUPTED, rep.results.single().outcome)
        assertEquals(30_000.0, rep.results.single().uvMs.toDouble(), 1_000.0)
        assertFalse(r.uvOn())
        r.run(30_000)
        assertEquals("never set off for Bed 2", 0, r.tripsTo("Bed 2"))
    }

    // ------------------------------------------------------------------ points it can't reach

    @Test fun aPointThatCantBeReachedIsTriedAgainThenLeftOutAndReported() {
        val nav = SimNav().apply { blocked += "Bed 1" }
        val r = robot(nav = nav)
        r.start(task(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1)))
        r.until { r.e.run?.stage is TaskStage.Retrying }
        val firstFailure = r.sim.now
        assertEquals("Couldn't get to Bed 1", (r.e.run!!.stage as TaskStage.Retrying).problem)
        assertFalse(r.uvOn())

        // Still failing past the retry time: it goes on to Bed 2 by itself.
        r.until(180_000) { r.e.run?.stop?.point == "Bed 2" }
        assertTrue("tried for the retry time\n" + r.log(), r.sim.now - firstFailure >= base.taskRetryMs)
        assertTrue("tried more than once", r.tripsTo("Bed 1") > 1)
        assertEquals(listOf("Bed 1" to StopOutcome.NOT_REACHED), r.e.run!!.results.map { it.point to it.outcome })

        r.until(300_000) { r.e.run == null }
        val rep = r.report()
        assertTrue("the task completed, with a point missing\n" + r.log(), rep.completed)
        assertFalse(rep.good)
        assertEquals(listOf("Bed 1"), rep.notReached)
        assertEquals(1, rep.done)
        assertTrue(rep.detail, "not reached: Bed 1" in rep.detail)
    }

    @Test fun aPointReachedOnASecondTryRunsAsUsual() {
        val r = robot(nav = SimNav().apply { blockedOnce += "Bed 1" })
        r.start(task(TaskStop("Bed 1", 1)))
        r.until { r.e.run?.stage is TaskStage.Retrying }
        r.until(300_000) { r.e.run == null }
        val rep = r.report()
        assertTrue(r.log(), rep.good)
        assertEquals(listOf(StopOutcome.DONE), rep.results.map { it.outcome })
    }

    @Test fun losingTheRobotsBaseDoesntUseUpARetry() {
        val r = robot(nav = SimNav().apply { blocked += "Bed 1" })
        r.start(task(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1)))
        r.until { r.e.run?.stage is TaskStage.Retrying }
        r.sim.serialAlive = false
        r.run(120_000)
        assertEquals("Bed 1", r.e.run?.stop?.point)
        assertTrue(r.e.run!!.results.isEmpty())
    }

    @Test fun aTripThatNeverSetsOffIsRetriedAndSaysWhy() {
        val r = robot(nav = SimNav().apply { ignoresTrips = true })
        r.sim.setCore(charger = 0)
        r.start(task(TaskStop("Bed 1", 1)))
        r.until(60_000) { r.e.run?.stage is TaskStage.Retrying }
        assertTrue(r.log(), r.logged("If its screen asked to confirm, it can't go by itself"))
        assertFalse(r.uvOn())
    }

    @Test fun withNoNavResultArrivalIsKnownFromThePose() {
        val r = robot(nav = SimNav().apply { navResults = false })
        r.start(task(TaskStop("Bed 1", 1)))
        r.until(300_000) { r.e.run == null }
        assertTrue(r.log(), r.report().good)
    }

    // ------------------------------------------------------------------ pause and resume

    @Test fun pausingWithTheLampsOnKeepsTheTimeLeftAndResumeRunsTheRest() {
        val r = robot()
        r.start(task(TaskStop("Bed 1", 2), TaskStop("Bed 2", 1)))
        r.until { r.uvOn() }
        r.run(30_000)
        assertTrue(r.e.pause(r.r()))
        assertEquals(TaskStage.Paused, r.e.run!!.stage)
        assertFalse(r.uvOn())
        assertNull(r.a.lamp.session)
        assertEquals(90_000.0, r.e.run!!.uvLeftMs!!.toDouble(), 1_000.0)
        r.run(60_000)
        assertFalse("stays off while paused", r.uvOn())
        assertEquals("Bed 1", r.e.run!!.stop.point)

        assertEquals(emptyList<String>(), r.e.resume("phone", r.r()))
        val cd = r.a.lamp.state as LampState.Countdown // the whole countdown again, at the same point
        assertEquals(90_000.0, cd.lampMsLeft.toDouble(), 1_000.0)
        assertEquals(15_000L, cd.endsAt - r.sim.now)
        r.until { r.uvOn() }
        r.until(300_000) { r.e.run == null }
        val rep = r.report()
        assertTrue(r.log(), rep.good)
        assertEquals(120_000.0, rep.results[0].uvMs.toDouble(), 2_000.0)
    }

    @Test fun pausingOnTheWayStopsTheRobotAndResumeSetsOffAgain() {
        val r = robot()
        r.sim.setCore(charger = 0)
        r.start(task(TaskStop("Bed 1", 1)))
        r.until { r.e.run?.stage == TaskStage.Travelling && r.a.motion.moving }
        assertTrue(r.e.pause(r.r()))
        assertEquals(Cmd.NAV_CANCEL, r.sim.sent.last().second)
        r.until { !r.a.motion.moving }
        assertEquals(TaskStage.Paused, r.e.run!!.stage)
        assertNull(r.sim.nav!!.goal)

        assertEquals("only the phone holding the routine", listOf("Not this phone's routine."), r.e.resume("other", r.r()))
        assertTrue(r.e.resume("phone", r.r()).isEmpty())
        r.until(300_000) { r.e.run == null }
        assertTrue(r.log(), r.report().good)
    }

    @Test fun endingAPausedTaskReportsTheTimeItHad() {
        val r = robot()
        r.start(task(TaskStop("Bed 1", 2)))
        r.until { r.uvOn() }
        r.run(30_000)
        r.e.pause(r.r())
        r.e.end("Task ended from the app", r.r())
        val res = r.report().results.single()
        assertEquals(StopOutcome.INTERRUPTED, res.outcome)
        assertEquals(30_000.0, res.uvMs.toDouble(), 1_000.0)
    }

    @Test fun aTaskCanFinishBackAtItsFirstPoint() {
        val r = robot()
        r.start(task(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1), whenDone = WhenDone.START))
        r.until(400_000) { r.e.run == null }
        assertEquals(4.0, r.sim.y, 0.05) // at Bed 2
        r.run(20_000)
        assertEquals(3.0, r.sim.x, 0.05)
        assertEquals(2.0, r.sim.y, 0.05) // back at Bed 1
        assertFalse(r.uvOn())
        assertFalse("not the charger", r.sim.charging)
    }

    // ------------------------------------------------------------------ route tests

    @Test fun aRouteTestVisitsEveryPointWithTheLampsOffThenDocks() {
        val r = robot()
        r.start(DisinfectionTask.routeTest(SimNav.TASK_POINTS))
        assertEquals(true, r.e.run?.task?.lampsOff)
        r.until(600_000) {
            assertNull("no lamp run in a route test", r.a.lamp.session)
            r.e.run == null
        }
        assertEquals(0, r.sim.count(Cmd.LAMP_ON))
        val rep = r.report()
        assertTrue(r.log(), rep.good)
        assertEquals("Route test passed", rep.title)
        assertEquals(SimNav.TASK_POINTS.map { it.name to StopOutcome.DONE }, rep.results.map { it.point to it.outcome })
        assertNull(rep.nextStep)
        assertTrue(r.sim.charging)
    }

    @Test fun aRouteTestSaysWhichPointItCouldntReachAndWhatToDo() {
        val r = robot(nav = SimNav().apply { blocked += "Bed 1" })
        r.start(DisinfectionTask.routeTest(SimNav.TASK_POINTS))
        r.until(600_000) { r.e.run == null }
        val rep = r.report()
        assertFalse(rep.good)
        assertEquals("Route test found a problem", rep.title)
        assertEquals(listOf("Bed 1"), rep.notReached)
        assertEquals("Clear the way to Bed 1, then run it again.", rep.nextStep)
    }

    @Test fun aRouteTestWithNoChargingPileSaysSo() {
        val r = robot()
        r.e.setPoints(SimNav.TASK_POINTS, null, pileGiven = true)
        r.start(DisinfectionTask.routeTest(SimNav.TASK_POINTS))
        r.until(600_000) { r.e.run == null }
        val rep = r.report()
        assertFalse(rep.good)
        assertEquals(TaskReport.NO_PILE, rep.reason)
        assertTrue(rep.nextStep!!, "mark the charging pile" in rep.nextStep!!)
    }

    @Test fun aRouteTestThatCantDockSaysSo() {
        val r = robot(chargeUnlocked = false)
        r.start(DisinfectionTask.routeTest(SimNav.TASK_POINTS))
        r.until(600_000) { r.e.run == null }
        assertEquals(TaskReport.NOT_DOCKED, r.report().reason)
        assertEquals("charge-locked: never drove to the pile", 0, r.tripsTo("charging_pile"))
    }

    @Test fun aRouteTestCanBePausedAndStopped() {
        val r = robot()
        r.start(DisinfectionTask.routeTest(SimNav.TASK_POINTS))
        r.until { r.e.run?.stage == TaskStage.Travelling && r.a.motion.moving }
        r.e.pause(r.r())
        r.until { !r.a.motion.moving }
        r.e.resume("phone", r.r())
        r.until { r.e.run?.stage == TaskStage.Travelling }
        r.a.stop("STOP pressed", r.sim.now)
        assertEquals("Route test ended", r.report().title)
        assertFalse(r.uvOn())
    }

    @Test fun aReportSaysWhatToDoNext() {
        val t = DisinfectionTask("t", "Ward A", listOf(TaskStop("Bed 1", 1)))
        fun step(reason: String?, vararg results: StopResult) = TaskReport(t, reason == null, reason, results.toList(), at = 0).nextStep
        assertEquals(null, step(null, StopResult(1, "Bed 1", StopOutcome.DONE, 60_000)))
        assertEquals(null, step("STOP pressed"))
        assertEquals("Charge the robot, then run it again.", step("battery low (14%)"))
        assertEquals("Clear the way to Bed 1, then run it again.", step(null, StopResult(1, "Bed 1", StopOutcome.NOT_REACHED)))
        val odd = TaskReport(t, false, "ON FAILED timed out", emptyList(), at = 0)
        assertFalse("no raw errors for staff", "FAILED" in odd.detail)
    }

    // ------------------------------------------------------------------ routines kept on the robot

    @Test fun tasksAreSavedReplacedAndDeleted() {
        val store = MemoryTaskStore()
        val r = robot(store = store)
        val saved = r.e.saveRoutine(DisinfectionTask("", "  Ward A ", listOf(TaskStop("Bed 1", 99)), rounds = 0))!!
        assertTrue("given an id", saved.id.isNotBlank())
        assertEquals("Ward A", saved.name)
        assertEquals(DisinfectionTask.MAX_UV_MINUTES, saved.stops.single().minutes)
        assertEquals(1, saved.rounds)
        r.e.saveRoutine(saved.copy(name = "Ward B"))
        assertEquals(listOf("Ward B"), r.e.routines.map { it.name })
        assertNull("no stops: not saved", r.e.saveRoutine(DisinfectionTask("", "Empty", emptyList())))
        assertEquals(1, r.e.routines.size)
        assertEquals("kept on the robot", listOf("Ward B"), store.loadRoutines().map { it.name })
        assertTrue(r.e.deleteRoutine(saved.id))
        assertTrue(r.e.routines.isEmpty())
    }

    @Test fun aRoutineIsDeletedUnlessItIsTheOneRunning() {
        val r = robot()
        val saved = r.e.saveRoutine(task(TaskStop("Bed 1", 1)))!!
        r.start(saved)
        assertFalse(r.e.deleteRoutine(saved.id))
        r.a.stop("STOP pressed", r.sim.now)
        assertTrue(r.e.deleteRoutine(saved.id))
    }

    @Test fun deletionSurvivesRestartAndStalePhoneReplacement() {
        val dir = java.nio.file.Files.createTempDirectory("routine-deletion").toFile()
        try {
            val store = FileTaskStore(dir)
            val first = robot(store = store)
            val saved = first.e.saveRoutine(task(TaskStop("Bed 1", 1)))!!
            assertTrue(first.e.deleteRoutine(saved.id))
            val restarted = robot(store = FileTaskStore(dir))
            // A phone still holding it: not shown under "On <phone>", and not saved on the robot again.
            assertTrue(restarted.e.replacePhoneRoutines("t:phone", "Pixel", null, listOf(saved), "stale-phone", 0L).routines.isEmpty())
            assertTrue(restarted.e.routines.isEmpty())
            assertTrue(saved.id in restarted.e.deletedRoutineIds)
        } finally { dir.deleteRecursively() }
    }

    @Test fun savingADeletedRoutineOnPurposeBringsItBack() {
        val store = MemoryTaskStore()
        val r = robot(store = store)
        val saved = r.e.saveRoutine(task(TaskStop("Bed 1", 1)))!!
        assertTrue(r.e.deleteRoutine(saved.id))
        assertNotNull("Save to robot again", r.e.saveRoutine(saved))
        assertEquals(listOf(saved.id), r.e.routines.map { it.id })
        assertFalse("no longer marked deleted", saved.id in r.e.deletedRoutineIds)
        assertFalse(saved.id in store.loadDeletedRoutineIds())
    }

    @Test fun reportsAreKeptOnTheRobotNewestFirst() {
        val store = MemoryTaskStore()
        val r = robot(store = store)
        r.start(task(TaskStop("Bed 1", 1)), id = "a"); r.a.stop("first", r.sim.now)
        assertEquals("not while OFF is still being repeated", listOf("The robot must be still, with the lamps off."),
            r.start(task(TaskStop("Bed 2", 1)), id = "early").reasons)
        r.run(2_000)
        r.start(task(TaskStop("Bed 2", 1)), id = "b"); r.a.stop("second", r.sim.now)
        assertEquals(listOf("second", "first"), store.loadReports().map { it.reason })
        val again = Agent(base, Wire { }, taskStore = store)
        assertEquals("read back after a restart", listOf("second", "first"), again.task.reports.map { it.reason })
    }

    @Test fun theClockNeverStartsUv() {
        val r = robot()
        // Due every day at the time it is now, on any clock.
        (0 until 24 * 60 step 30).forEach { m -> r.e.saveRoutine(task(TaskStop("Bed 1", 1)).copy(id = "due$m", startMinute = m)) }
        r.run(20 * 60_000)
        assertNull(r.e.run)
        assertEquals(0, r.sim.count(Cmd.LAMP_ON))
        assertEquals(0, r.trips())
    }

    // ------------------------------------------------------------------ what stops or refuses a routine

    @Test fun theLowBatteryLevelIsTheUsers() {
        val r = robot()
        r.sim.setCore(battery = 47)
        r.run(1_000)
        val tk = task(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1))
        assertNull(r.e.problem(tk, r.r()))

        r.a.updateSettings("50", null)
        assertTrue(r.e.problem(tk, r.r())!!.startsWith("Battery too low to start"))
        r.a.updateSettings("10", null) // under the floor: not taken
        assertEquals(r.a.t.lowBatteryFloor, r.a.settings.lowBattery)

        // Between stops the level counts too, and with STAY still goes to charge.
        r.a.updateSettings("40", null)
        r.start(tk)
        r.until { r.uvOn() }
        assertEquals("a phone that isn't running it can't", 1, r.a.updateSettings("50", null, controller = "other").size)
        assertTrue(r.a.updateSettings("50", null, controller = "phone").isEmpty())
        r.until { r.e.run == null }
        assertTrue(r.report().reason!!, r.report().reason!!.startsWith("battery low"))
        assertTrue(r.log(), r.a.charge.state is ChargeController.State.Warning || r.a.charge.asked != null)
    }

    @Test fun aTaskNeedsItsPointsOnTheMapAndEnoughBattery() {
        val r = robot()
        val tk = task(TaskStop("Bed 1", 1), TaskStop("Bed 9", 1))
        assertEquals("Bed 9 isn't on this map. Take it out of the routine.", r.e.problem(tk, r.r()))
        assertFalse(r.start(tk).accepted)
        assertNull(r.e.run)
        assertTrue(r.log(), r.logged("not started: Bed 9 isn't on this map"))

        val ok = task(TaskStop("Bed 1", 1))
        assertNull(r.e.problem(ok, r.r()))
        r.sim.setCore(battery = 27)
        r.run(1_000)
        assertTrue(r.e.problem(ok, r.r())!!.startsWith("Battery too low to start"))
    }

    @Test fun aRobotThatHasntHeardTheMapAsksForIt() {
        val s = Sim(base, nav = SimNav(), tasksUnlocked = true).started()
        assertEquals("Load the robot's points first.", s.agent.task.blocker(s.agent.robotNow(s.now)))
    }

    @Test fun lowBatteryBetweenStopsEndsTheTaskAndGoesToCharge() {
        val r = robot()
        r.sim.setCore(battery = 37)
        r.start(task(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1)))
        r.until { r.uvOn() }
        r.sim.setCore(battery = 22) // under 25% before Bed 2
        r.until { r.e.run == null }
        val rep = r.report()
        assertTrue(rep.reason, rep.reason!!.startsWith("battery low"))
        assertEquals(listOf("Bed 1" to StopOutcome.DONE), rep.results.map { it.point to it.outcome })
        r.until { r.sim.charging }
        assertEquals(0, r.tripsTo("Bed 2"))
    }

    @Test fun eStopEndsTheTask() {
        val r = robot()
        r.sim.setCore(charger = 0)
        r.start(task(TaskStop("Bed 1", 1)))
        r.until { r.e.run?.stage == TaskStage.Travelling && r.a.motion.moving }
        r.sim.setCore(button = 0)
        r.until { r.e.run == null }
        val rep = r.report()
        assertEquals("e-stop pressed", rep.reason)
        assertEquals(StopOutcome.NOT_REACHED, rep.results.single().outcome)
        assertEquals(Cmd.NAV_CANCEL, r.sim.sent.last { it.second !is Cmd || it.second == Cmd.NAV_CANCEL }.second)
        r.sim.setCore(button = 1)
        r.run(30_000)
        assertFalse(r.uvOn())
        assertNull(r.a.lamp.session)
    }

    @Test fun aRunningTaskLocksOtherRunsAndRoutines() {
        val r = robot()
        r.start(task(TaskStop("Bed 1", 1)))
        r.until { r.e.run?.stage == TaskStage.Travelling }
        assertEquals(listOf("Another task is running."), r.start(task(TaskStop("Bed 2", 1)), id = "again").reasons)
        assertEquals(listOf("A routine is running"), r.sim.lamp(source = Source.PHONE, phone = "phone", id = "x").reasons)
        assertEquals(listOf("A routine is running"), r.sim.lamp(source = Source.SCREEN, id = "y").reasons)
        r.until { r.a.lamp.state is LampState.Countdown }
        assertEquals("the routine's run is the only one", Source.TASK, r.a.lamp.session!!.source)
    }

    @Test fun aTaskStartedOnThePileUndocksFirst() {
        val r = robot()
        assertTrue(r.sim.charging)
        r.start(task(TaskStop("Bed 1", 1)))
        r.until { r.a.lamp.state is LampState.Countdown }
        val stop = r.sim.sent.indexOfFirst { it.second == Cmd.DOCK_STOP }
        val go = r.sim.sent.indexOfFirst { it.second is NavToPoint }
        assertTrue("dock:stop, then the trip: ${r.sim.cmds()}", stop in 0 until go)
        assertTrue(r.sim.sent[go].first - r.sim.sent[stop].first >= base.undockSettleMs)
        assertEquals(3.0, r.sim.x, 0.05)
        assertFalse(r.sim.charging)
    }

    @Test fun switchingTheLampsOffEndsTheTask() {
        val r = robot()
        r.start(task(TaskStop("Bed 1", 5), TaskStop("Bed 2", 5)))
        r.until { r.uvOn() }
        r.a.stop("Stopped from a phone: switched off from the app", r.sim.now) // POST /v1/lamp/off
        r.until { r.e.run == null }
        assertEquals("Stopped from a phone: switched off from the app", r.report().reason)
        r.run(30_000)
        assertEquals("never set off for Bed 2", 0, r.tripsTo("Bed 2"))
    }

    @Test fun movementAtAStopPausesTheLampsAndTheReportCountsIt() {
        val r = robot()
        r.start(task(TaskStop("Bed 1", 1)))
        r.until { r.uvOn() }
        r.run(10_000)
        r.sim.sensor(0x04); r.run(200); r.sim.sensor(0)
        r.until { r.a.lamp.state is LampState.PersonWait }
        assertFalse(r.uvOn())
        r.until(400_000) { r.e.run == null }
        val res = r.report().results.single()
        assertEquals(StopOutcome.DONE, res.outcome)
        assertEquals(1, res.personPauses)
        assertEquals("lit for the stop's whole time, the pause not counted", 60_000.0, res.uvMs.toDouble(), 1_000.0)
    }

    // ------------------------------------------------------------------ the drive lock (R21)

    @Test fun routinesAreLockedUntilTheLockFileIsThere() {
        val r = robot(tasksUnlocked = false)
        assertEquals(listOf("Routines are locked on this robot."), r.start(task(TaskStop("Bed 1", 1))).reasons)
        assertTrue(r.sim.sent.none { it.second.moves })
    }

    @Test fun lockedMidRoutineNothingMovesAndItStaysOut() {
        val r = robot()
        r.start(task(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1)))
        r.until { r.uvOn() }
        r.a.tasksUnlocked = false
        r.until(300_000) { r.e.run == null }
        assertEquals("never drove to Bed 2", 0, r.tripsTo("Bed 2"))
        assertEquals(listOf("Bed 2"), r.report().notReached)
    }

    @Test fun theChargeLockStillOnlyCoversTheChargeTrip() {
        // Routines unlocked, charge locked: a routine's trips go, the charge trip doesn't.
        val r = robot(chargeUnlocked = false)
        r.start(task(TaskStop("Bed 1", 1), whenDone = WhenDone.CHARGER))
        r.until(300_000) { r.e.run == null }
        assertTrue(r.report().good)
        r.run(30_000)
        assertEquals(0, r.tripsTo("charging_pile"))
        assertTrue(r.a.charge.lastResult!!, "locked" in r.a.charge.lastResult!!)
    }

    // ------------------------------------------------------------------ phone away (R24–R28)

    @Test fun switchOffALostPhoneEndsTheRoutineAt5s() {
        assertTrue("on by default since 2026-11-09 (R28)", base.phoneAwayCarriesOn)
        val r = robot(Tuning(phoneAwayCarriesOn = false))
        r.start(task(TaskStop("Bed 1", 5), TaskStop("Bed 2", 5)))
        r.until { r.uvOn() }
        r.phoneHere = false
        val gone = r.sim.now
        r.until(10_000) { !r.uvOn() }
        assertTrue(r.sim.now - gone <= base.leaseTimeoutMs + 2_100) // the last renewal was up to 2 s before
        assertNull(r.e.run)
        assertEquals("Lost the phone: lamps off", r.report().reason)
        assertEquals(OffKind.LOST_PHONE, r.a.lamp.lastOffKind)
        assertEquals(Page.UV_OFF, Signage.of(r.a.snapshot(r.sim.now, 0)).page)
    }

    @Test fun switchOnTheRoutineFinishesWithoutThePhoneAndTheRobotStaysPut() {
        val t = Tuning(phoneAwayCarriesOn = true)
        val r = robot(t)
        r.start(task(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1))) // STAY
        r.until { r.uvOn() }
        r.phoneHere = false
        r.run(8_000)
        assertTrue("carries on", r.uvOn())
        assertNotNull(r.e.awaySince)
        assertTrue(r.log(), r.logged(TaskEngine.PHONE_AWAY))
        val s = r.a.snapshot(r.sim.now, 0)
        assertTrue(s.toJson(), s.toJson().contains("\"phoneAway\":true"))

        r.until(400_000) { r.e.run == null }
        val rep = r.report()
        assertTrue(r.log(), rep.good)
        assertTrue(rep.phoneAwayMs > 60_000)
        assertTrue(rep.detail, "phone away" in rep.detail)
        val ended = r.sim.now

        // R27 removed 2026-11-10: no phone is no reason to drive anywhere. It stays where the routine left it.
        r.run(180_000)
        assertFalse(r.a.charge.active)
        assertTrue(r.sim.now - ended >= 180_000)
    }

    @Test fun aPhoneThatComesBackSeesTheRunAndTakesTheLeaseAgain() {
        val r = robot(Tuning(phoneAwayCarriesOn = true))
        r.start(task(TaskStop("Bed 1", 2), TaskStop("Bed 2", 1)))
        r.until { r.uvOn() }
        r.phoneHere = false
        r.run(40_000)
        val json = r.a.snapshot(r.sim.now, 0).toJson()
        assertTrue(json, json.contains("\"stage\":\"disinfecting\"") && json.contains("\"stop\":\"Bed 1\""))
        assertTrue(json, json.contains(TaskEngine.PHONE_AWAY))

        assertFalse("a live lease isn't up for grabs, but this one has lapsed", r.e.controller == "other")
        r.phone = "other" // say the first phone's battery died: another one picks it up
        r.phoneHere = true
        r.step()
        assertEquals("other", r.e.controller)
        assertNull(r.e.awaySince)
        r.until(400_000) { r.e.run == null }
        val away = r.report().phoneAwayMs
        assertTrue("$away", away in 35_000..45_000)
    }

    @Test fun aLiveLeaseCantBeTakenByAnotherPhone() {
        val r = robot(Tuning(phoneAwayCarriesOn = true))
        r.start(task(TaskStop("Bed 1", 1)))
        r.run(1_000)
        assertFalse(r.a.renewLease("other", r.sim.now))
        assertEquals("phone", r.e.controller)
    }

    @Test fun nothingElseStartsDuringARoutineButAnythingMayAfterItWithNoPhone() {
        val r = robot(Tuning(phoneAwayCarriesOn = true))
        r.start(task(TaskStop("Bed 1", 1)))
        r.until { r.uvOn() }
        r.phoneHere = false
        r.run(8_000)
        // During the routine: no other run, no settings change.
        assertEquals(listOf("A routine is running"), r.sim.lamp(source = Source.SCREEN, id = "screen-1").reasons)
        assertFalse(r.a.updateSettings("40", null).isEmpty())
        r.until(300_000) { r.e.run == null }
        // After it, anything may start again with no phone (R25's wait removed 2026-11-10).
        assertTrue(r.a.updateSettings("40", null).isEmpty())
        assertTrue(r.sim.lamp(source = Source.SCREEN, id = "screen-2").accepted)
    }

    @Test fun switchOffNoPhoneNeverDrivesTheRobotOff() {
        val r = robot(Tuning(phoneAwayCarriesOn = false))
        r.sim.setCore(charger = 0)
        r.phoneHere = false
        r.run(3 * 60_000)
        assertTrue(r.sim.sent.none { it.second.moves })
    }

    @Test fun anIdleRobotWithNoPhoneStaysWhereItIs() {
        // R27 removed 2026-11-10: switched on with no phone (as after delivery), it never drives off by itself.
        val r = robot(Tuning(phoneAwayCarriesOn = true))
        r.sim.setCore(charger = 0); r.sim.x = 3.0
        r.phoneHere = false
        r.run(5 * 60_000)
        assertFalse(r.a.charge.active)
        assertEquals(0, r.tripsTo("charging_pile"))
    }
}
