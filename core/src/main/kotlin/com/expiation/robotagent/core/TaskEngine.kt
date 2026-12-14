package com.expiation.robotagent.core

import java.util.UUID

/** What the task engine reads from the robot on each tick. */
data class RobotNow(
    val now: Long,
    /** ms since 1970, for reports. The head unit's clock may be wrong. */
    val wall: Long,
    val faults: List<Fault>,
    val moving: Boolean,
    val battery: Int?,
    val charging: Boolean?,
    val pose: Pair<Double, Double>?,
    /** Under this between stops a routine ends and goes to charge: the phone's level, never under the floor. */
    val lowBattery: Int,
)

/** The rest of the agent, as the engine needs it. */
interface TaskHost {
    val lamp: LampController
    val charge: ChargeController
    /** The drive lock (off with `files/tasks_locked`): routines drive the robot. */
    val tasksUnlocked: Boolean
    fun lampOn(forMs: Long, countdownMs: Long, controller: String, requestId: String, now: Long): Decision
    fun lampsOff(reason: String, now: Long, kind: OffKind)
    fun goCharge(why: String, point: String?, now: Long)
}

/**
 * Phase 2 (R20–R28): the phone's task engine (DriveController's "disinfection tasks"), on the robot.
 * One stop at a time, moved along by [tick]:
 *  1. to the stop's point with `nav_point[..]` over serial (R21), undocking first if the robot is
 *     on its pile; no trip if it is standing there already. Not reached: with the lamps off, it
 *     tries again for [Tuning.taskRetryMs], then leaves the stop out, and the report names it.
 *  2. a lamp run through [LampController], as for any run: the routine's countdown, then the lamps
 *     for the stop's minutes, with the sensor rules (R9) and every interlock (R11).
 *  3. on to the next stop only once OFF has been repeated: the lamps are never on while it drives.
 * Every stop, every round, then [WhenDone]. Whatever ends a lamp run early ends the routine; so
 * does the e-stop at any time. Battery under the low level between stops ends it and sends the
 * robot to charge. [pause] holds it until [resume]. **The clock never starts one (R23).**
 *
 * A trip is watched by `nav_result` [CODE, not yet seen from our robot], and, failing that, by
 * motion and the pose: arrived once still within [Tuning.arrivedMetres] of the point.
 *
 * The phone holds a lease on the routine, as on a Phase 1 lamp run. Lost for [Tuning.leaseTimeoutMs]:
 * with [Tuning.phoneAwayCarriesOn] off (the default, R28) the routine ends, lamps off; on, it
 * carries on (R24), the time away goes in the report (R26), and nothing new starts until a phone
 * is back (R25).
 */
class TaskEngine(private val t: Tuning, private val wire: Wire, private val store: TaskStore, private val host: TaskHost) {
    var deletedRoutineIds: Set<String> = store.loadDeletedRoutineIds(); private set
    var routines: List<DisinfectionTask> = store.loadRoutines().map { it.coerced() }; private set
    /** Newest first, at most [TaskReport.MAX_HISTORY]. */
    var reports: List<TaskReport> = store.loadReports(); private set
    var run: TaskRun? = null; private set
    /** The phone holding the routine's lease. */
    var controller: String? = null; private set
    var leaseAt: Long? = null; private set
    /** Since when no phone has held the lease, while a routine runs; null while one does. */
    var awaySince: Long? = null; private set
    private var awayMs = 0L
    /** R25: the last routine ran on without a phone; nothing new until one comes back. */
    var awayLatched = false; private set
    /** When the last routine ended (monotonic), for R27. */
    var endedAt: Long? = null; private set
    /** The map's points as the phone last sent them; the robot can't read them itself. */
    var points: List<TaskPoint> = emptyList(); private set
    private var pointsKnown = false
    /** The charging pile's point; null when the phone said the map has none. */
    private var pile: String? = null
    private var pileKnown = false
    /** The saved point the robot is standing on, once it arrived there. */
    var atPoint: String? = null; private set
    private var trip: Trip? = null
    private var lampRequestId: String? = null
    private val decided = LinkedHashMap<String, Decision>()
    val events = ArrayDeque<LampEvent>()

    val lastReport: TaskReport? get() = reports.firstOrNull()

    /** A routine has the robot: no idle auto-charge, no other runs. A route test trying the charger lets go. */
    val holdsRobot: Boolean get() = run.let { it != null && it.stage != TaskStage.Docking }

    private sealed interface TripEnd {
        data object Arrived : TripEnd
        data class Failed(val why: String) : TripEnd
    }

    /** [sentAt] null: undocking first, `nav_point` goes at [undockUntil]. */
    private data class Trip(
        val point: TaskPoint, val sentAt: Long?, val undockUntil: Long? = null, val movedAt: Long? = null,
        val stillSince: Long? = null, val arrived: Boolean = false, val failed: String? = null,
        /** A "cancelled" line for this point: real only if the robot then stays still ([CANCEL_CONFIRM_MS]). */
        val cancelledAt: Long? = null,
    )

    // ------------------------------------------------------------------ routines saved on the robot (R22)

    /**
     * The connected phones' routines, held apart from [routines] (which no phone's list ever
     * replaces) and never saved: see [PhoneRoutines].
     */
    val phones = PhoneRoutines(t.phoneRoutinesKeepMs)

    /**
     * A connected phone's whole list ([PhoneRoutines.replace]), less any routine deleted on the robot's
     * screen: that phone deletes its own copy when it sees `deletedIds`, so it isn't shown meanwhile.
     */
    fun replacePhoneRoutines(key: String, name: String?, controller: String?, list: List<DisinfectionTask>, rev: String?, now: Long) =
        phones.replace(key, name, controller, list.filter { it.id !in deletedRoutineIds }, rev, now)

    /** The routine [id], saved on the robot first, then from a connected phone (the caller's own, [key], first). */
    fun findRoutine(id: String, key: String? = null): DisinfectionTask? =
        routines.firstOrNull { it.id == id } ?: phones.find(id, key) ?: phones.find(id)

    /**
     * Adds [task], or replaces the saved one with its id; a blank id is a new one. Null if it has no name or stops.
     * Saving one on purpose ("Save to robot") lifts an earlier deletion of its id.
     */
    fun saveRoutine(task: DisinfectionTask): DisinfectionTask? {
        val r = task.coerced().let { if (it.id.isBlank()) it.copy(id = UUID.randomUUID().toString()) else it }
        if (r.name.isEmpty() || r.stops.isEmpty()) return null
        if (r.id in deletedRoutineIds) {
            deletedRoutineIds = deletedRoutineIds - r.id
            store.saveDeletedRoutineIds(deletedRoutineIds)
        }
        routines = if (routines.any { it.id == r.id }) routines.map { if (it.id == r.id) r else it } else routines + r
        store.saveRoutines(routines)
        return r
    }

    /**
     * Deletes a routine saved on the robot (not the one under way). Its id is remembered, and shown
     * as `deletedIds`, so phones holding a copy delete theirs too.
     */
    fun deleteRoutine(id: String): Boolean {
        if (run?.task?.id == id) return false
        val r = routines.firstOrNull { it.id == id } ?: return false
        deletedRoutineIds = deletedRoutineIds + id
        store.saveDeletedRoutineIds(deletedRoutineIds)
        routines = routines - r
        store.saveRoutines(routines)
        return true
    }

    /** The map as the phone has it: the routine points, and the pile (null: the map has none). */
    fun setPoints(list: List<TaskPoint>, pileName: String?, pileGiven: Boolean) {
        points = list
        pointsKnown = true
        if (pileGiven) { pile = pileName; pileKnown = true }
    }

    // ------------------------------------------------------------------ why not

    /** What in [task] keeps it from starting on this map (no points, or points the map doesn't have), or null. */
    fun taskFault(task: DisinfectionTask): String? {
        if (task.stops.isEmpty()) return "Add a point to the task first."
        if (!pointsKnown) return null
        val missing = task.stops.map { it.point }.distinct().filter { p -> points.none { it.name == p } }
        return when (missing.size) {
            0 -> null
            1 -> "${missing.single()} isn't on this map. Take it out of the routine."
            else -> "${missing.joinToString()} aren't on this map. Take them out of the routine."
        }
    }

    /** Why no routine can start now (the robot, not the routine), or null. */
    fun blocker(r: RobotNow): String? = when {
        !host.tasksUnlocked -> "Routines are locked on this robot."
        run != null -> "Another task is running."
        !pointsKnown -> "Load the robot's points first."
        r.battery != null && r.battery < r.lowBattery + t.taskStartMargin -> "Battery too low to start (${r.battery}%)."
        Fault.ESTOP in r.faults -> "The e-stop is pressed."
        host.charge.active -> "The robot is going to charge."
        host.lamp.session != null || host.lamp.offPending || r.moving -> "The robot must be still, with the lamps off."
        else -> r.faults.firstOrNull { it in Agent.TRAVEL_BLOCKERS }?.let { "${it.text}." }
    }

    /** Why the lamps would be refused now, for a routine with UV. */
    private fun uvProblem(r: RobotNow): String? = r.faults.firstOrNull { it.hard && it !in NOT_UV_BLOCKERS }?.text

    fun problem(task: DisinfectionTask, r: RobotNow): String? = taskFault(task) ?: blocker(r) ?: uvProblem(r).takeUnless { task.lampsOff }

    // ------------------------------------------------------------------ from the phone

    /** `POST /v1/task/start`. A repeated [requestId] gets the first answer. */
    fun start(task: DisinfectionTask, controller: String, requestId: String, r: RobotNow): Decision {
        decided[requestId]?.let { return it }
        val tk = task.coerced()
        val why = problem(tk, r)
        val d = Decision(why == null, listOfNotNull(why), requestId)
        decided[requestId] = d
        while (decided.size > 50) decided.remove(decided.keys.first())
        if (why != null) { event(r.now, "refused", "Task \"${tk.name}\" not started: $why"); return d }
        this.controller = controller
        leaseAt = r.now
        awaySince = null
        awayMs = 0
        awayLatched = false
        run = TaskRun(tk, round = 1, index = 0, stage = TaskStage.Checking, results = emptyList())
        event(r.now, "started", "Task \"${tk.name}\" started: ${tk.stops.size} point(s)" +
            (if (tk.rounds > 1) " × ${tk.rounds} rounds" else "") + if (tk.lampsOff) ", lamps off" else ", ${tk.uvMinutes} min of UV")
        beginStop(r)
        return d
    }

    /**
     * Renews the routine's lease. Only its phone, unless the lease has run out: then any phone that
     * comes back takes it over (R26).
     */
    fun renew(controller: String, now: Long): Boolean {
        if (run == null) return false
        val lapsed = awaySince != null
        if (controller != this.controller && !lapsed) return false
        if (controller != this.controller) event(now, "lease", "Another phone took over the routine")
        this.controller = controller
        leaseAt = now
        awaySince?.let {
            awayMs += now - it
            event(now, "phone back", "Phone back after ${Signage.clock(now - it)}")
        }
        awaySince = null
        awayLatched = false
        return true
    }

    /** A phone has been in touch (R25): after a routine ran without one, things may start again. */
    fun phoneBack() { if (run == null) awayLatched = false }

    /**
     * Holds the routine where it is: a trip is cancelled, and the lamps go off with the stop's UV
     * time kept. On [resume] the robot goes back to the stop if it has to, and the full countdown
     * runs again, since someone may have walked in. False when it can't be paused now.
     */
    fun pause(r: RobotNow): Boolean {
        val run = run ?: return false
        if (run.stage == TaskStage.Paused || run.stage == TaskStage.LampsOff || run.stage == TaskStage.Docking) return false
        var left = run.uvLeftMs
        var done = run.uvDoneMs
        var pauses = run.personPauses
        if (run.stage == TaskStage.Disinfecting) {
            val lamp = host.lamp
            val s = lamp.session?.takeIf { it.requestId == lampRequestId } ?: return false // its lamps have just gone off
            val st = lamp.state
            if (st is LampState.On && r.now >= st.endsAt) return false // its time is up: about to move on anyway
            val l = lamp.remainingMs(r.now) ?: return false
            left = l
            done += (s.lampMs - l).coerceAtLeast(0)
            host.lampsOff("Task paused", r.now, OffKind.STOPPED)
            pauses += lamp.lastRunPersonPauses
        }
        cancelTrip()
        this.run = run.copy(stage = TaskStage.Paused, retryUntil = null, uvLeftMs = left, uvDoneMs = done, personPauses = pauses)
        event(r.now, "paused", "Task paused")
        return true
    }

    /** Reasons it can't, or empty once resumed. Only the phone holding the lease. */
    fun resume(controller: String, r: RobotNow): List<String> {
        val run = run ?: return listOf("No routine is running.")
        if (run.stage != TaskStage.Paused) return listOf("The routine isn't paused.")
        if (controller != this.controller || awaySince != null) return listOf("Not this phone's routine.")
        if (Fault.ESTOP in r.faults || r.moving || host.lamp.session != null || host.lamp.offPending)
            return listOf("The robot must be still, with the lamps off.")
        event(r.now, "resumed", "Task resumed")
        this.run = run.copy(stage = TaskStage.Checking)
        beginStop(r)
        return emptyList()
    }

    /** Ends the routine the way STOP does: any trip is cancelled, the lamps go off. */
    fun end(reason: String, r: RobotNow) = endTask(reason, r)

    /** From the serial line: how the robot's own navigation sees the trip. */
    fun onNavResult(m: Msg.NavResult, now: Long) {
        val tr = trip ?: return
        if (tr.sentAt == null) return
        // Only lines about this trip's point. On our robot (2026-11-09/10) stale `{4 0 -1 ..}` and
        // `{4 0 Point 1 ..}` lines keep coming for up to 3 min after a cancel, so a "cancelled" line is
        // only taken as real once the robot stays still after it ([tickTrip]).
        if (m.name.trim() != tr.point.name) return
        trip = when {
            m.refused -> tr.copy(failed = "the robot refused the trip (code ${m.code})")
            m.failed -> tr.copy(failed = "the trip failed (code ${m.code})")
            m.cancelled -> if (tr.cancelledAt == null) tr.copy(cancelledAt = now) else tr
            m.arrived -> tr.copy(arrived = true)
            else -> tr
        }
    }

    // ------------------------------------------------------------------ the engine

    /** Every 100 ms, after the lamp controller. Moves the routine on when a stage is over. */
    fun tick(r: RobotNow) {
        if (r.moving && trip == null) atPoint = null
        val run = run ?: return
        if (Fault.ESTOP in r.faults) return endTask("e-stop pressed", r, OffKind.FAULT)
        val lease = leaseAt
        if (lease != null && r.now - lease > t.leaseTimeoutMs && awaySince == null) {
            if (!t.phoneAwayCarriesOn) return endTask("Lost the phone: lamps off", r, OffKind.LOST_PHONE)
            awaySince = lease
            awayLatched = true
            event(r.now, "phone away", PHONE_AWAY)
        }
        when (val st = run.stage) {
            TaskStage.Checking, TaskStage.Paused -> Unit
            TaskStage.Docking -> {
                val c = host.charge
                when {
                    r.charging == true -> finishTask(run, null, r)
                    c.active || c.asked != null -> Unit
                    else -> finishTask(run, TaskReport.NOT_DOCKED, r)
                }
            }
            is TaskStage.Retrying -> {
                // Losing the robot's base says nothing about the point: its time starts again once it answers.
                if (Fault.SERIAL_DOWN in r.faults) {
                    this.run = run.copy(stage = st.copy(nextTryAt = r.now + t.taskRetryGapMs), retryUntil = r.now + t.taskRetryMs)
                    return
                }
                // Not while the robot is still slowing down.
                if (r.now < st.nextTryAt || r.moving) return
                if (r.now >= (run.retryUntil ?: 0)) giveUpOnStop(st.problem, r) else beginStop(r)
            }
            TaskStage.Travelling -> when (val end = tickTrip(r)) {
                null -> Unit
                TripEnd.Arrived -> {
                    trip = null
                    atPoint = run.stop.point
                    event(r.now, "arrived", "Reached ${run.stop.point}")
                    startStopUv(r)
                }
                is TripEnd.Failed -> {
                    cancelTrip()
                    stopFailed("Couldn't get to ${run.stop.point}", r, end.why)
                }
            }
            TaskStage.Disinfecting -> {
                val lamp = host.lamp
                if (lamp.session?.requestId == lampRequestId) return
                val ours = lamp.lastRunRequestId == lampRequestId
                // Movement kept the lamps off too long here: skip this stop, go on with the rest (2026-11-10).
                if (ours && lamp.lastOffKind == OffKind.BLOCKED) {
                    event(r.now, "skipped", "Task: ${run.stop.point} skipped: ${LampController.BLOCKED_TEXT.lowercase()}")
                    this.run = run.copy(
                        stage = TaskStage.LampsOff,
                        results = run.results + StopResult(run.round, run.stop.point, StopOutcome.SKIPPED, run.uvDoneMs + lamp.lastRunOnMs,
                            run.personPauses + lamp.lastRunPersonPauses),
                    )
                    return
                }
                if (!ours || lamp.lastOffKind != OffKind.TIME_UP)
                    return endTask(if (ours) plain(lamp.lastOffReason) else "the lamps went off", r, null)
                this.run = run.copy(
                    stage = TaskStage.LampsOff,
                    results = run.results + StopResult(run.round, run.stop.point, StopOutcome.DONE, run.uvDoneMs + lamp.lastRunOnMs,
                        run.personPauses + lamp.lastRunPersonPauses),
                )
            }
            // OFF is repeated a few times (R5): on once the last one has gone.
            TaskStage.LampsOff -> if (!host.lamp.offPending) nextStop(r)
        }
    }

    /** The current stop: low battery ends the routine; else to the stop's point, unless the robot is on it. */
    private fun beginStop(r: RobotNow) {
        val run = run ?: return
        val b = r.battery
        if (b != null && b < r.lowBattery) {
            endTask("battery low ($b%)", r)
            host.goCharge("Battery low", pile, r.now)
            return
        }
        val point = points.firstOrNull { it.name == run.stop.point }
            ?: return giveUpOnStop("${run.stop.point} is no longer on the map", r)
        this.run = run.copy(stage = TaskStage.Checking)
        if (atPoint == point.name && !r.moving) return startStopUv(r)
        // Standing on it already, though it didn't arrive by a trip (say, the last routine ended here)?
        val here = r.pose
        val to = point.pose
        if (here != null && to != null && dist(here, to) <= t.arrivedMetres && !r.moving) {
            atPoint = point.name
            return startStopUv(r)
        }
        if (!host.tasksUnlocked || !NavToPoint.validPoint(point.name)) return stopFailed("Couldn't set off for ${point.name}", r)
        travel(point, r)
        this.run = this.run!!.copy(stage = TaskStage.Travelling)
    }

    private fun travel(point: TaskPoint, r: RobotNow) {
        atPoint = null
        if (r.charging == true) {
            wire.send(Cmd.DOCK_STOP)
            trip = Trip(point, sentAt = null, undockUntil = r.now + t.undockSettleMs)
            event(r.now, "undock", "Undock: charging ended, setting off for ${point.name} in ${t.undockSettleMs / 1000} s")
        } else {
            wire.send(NavToPoint(point.name))
            trip = Trip(point, sentAt = r.now)
            event(r.now, "trip", "Going to ${point.name}")
        }
    }

    private fun tickTrip(r: RobotNow): TripEnd? {
        var x = trip ?: return TripEnd.Failed("no trip")
        val now = r.now
        if (x.sentAt == null) {
            if (now >= (x.undockUntil ?: now)) {
                wire.send(NavToPoint(x.point.name))
                trip = x.copy(sentAt = now)
                event(now, "trip", "Going to ${x.point.name}")
            }
            return null
        }
        x = if (r.moving) x.copy(movedAt = now, stillSince = null) else x.copy(stillSince = x.stillSince ?: now)
        // A "cancelled" line the robot drove on through was a stale one: forget it.
        x.cancelledAt?.let { c -> if (r.moving && now - c > CANCEL_GRACE_MS) x = x.copy(cancelledAt = null) }
        trip = x
        val sent = x.sentAt!!
        val still = x.stillSince
        val near = r.pose != null && x.point.pose != null && dist(r.pose, x.point.pose!!) <= t.arrivedMetres
        val blocker = r.faults.firstOrNull { it in Agent.TRAVEL_BLOCKERS }
        return when {
            x.failed != null -> TripEnd.Failed(x.failed)
            x.cancelledAt != null && still != null && now - x.cancelledAt >= CANCEL_CONFIRM_MS && now - still >= CANCEL_CONFIRM_MS ->
                TripEnd.Failed("the trip was cancelled")
            blocker != null -> TripEnd.Failed(blocker.text)
            x.arrived -> if (r.moving) null else TripEnd.Arrived
            x.movedAt == null && now - sent > t.tripStartMs ->
                TripEnd.Failed("the robot didn't set off. If its screen asked to confirm, it can't go by itself")
            x.movedAt != null && still != null && now - still >= t.tripSettleMs && near -> TripEnd.Arrived
            x.movedAt != null && still != null && now - still > t.tripStallMs -> TripEnd.Failed("the robot stopped on its way")
            now - sent > t.tripMaxMs -> TripEnd.Failed("the trip took over ${t.tripMaxMs / 60_000} min")
            else -> null
        }
    }

    /** A trip of ours is out: cancel it. Undocking (nothing sent yet) just stops there. */
    private fun cancelTrip() {
        if (trip?.sentAt != null) wire.send(Cmd.NAV_CANCEL)
        trip = null
    }

    /** At the stop: the countdown starts, then the lamp controller runs the lamps as for any run. */
    private fun startStopUv(r: RobotNow) {
        val run = run ?: return
        if (r.moving || host.lamp.session != null || host.charge.active) return stopFailed("Couldn't start the lamps at ${run.stop.point}", r)
        if (!run.task.lampsOff) uvProblem(r)?.let { return stopFailed("Couldn't start the lamps at ${run.stop.point}: $it", r) }
        if (run.task.lampsOff) {
            event(r.now, "reached", "Route test: reached ${run.stop.point} (${run.number} of ${run.total})")
            this.run = run.copy(results = run.results + StopResult(run.round, run.stop.point, StopOutcome.DONE))
            return nextStop(r)
        }
        val stop = run.stop
        val forMs = run.uvLeftMs ?: (stop.minutes * 60_000L)
        val id = "task-${run.task.id}-${run.number}-${r.now}"
        val d = host.lampOn(forMs, run.task.delaySeconds * 1000L, controller ?: "routine", id, r.now)
        if (!d.accepted) return stopFailed("Couldn't start the lamps at ${stop.point}: ${d.reasons.firstOrNull() ?: "refused"}", r)
        lampRequestId = id
        this.run = run.copy(stage = TaskStage.Disinfecting, retryUntil = null)
        event(r.now, "countdown", "Task: at ${stop.point} (${run.number} of ${run.total}). UV lamps on in ${run.task.delaySeconds} s, for ${uvTimeText(forMs)}")
    }

    /** A trip failed: try it again soon, until the stop's time is up. Lamps off throughout. */
    private fun stopFailed(problem: String, r: RobotNow, detail: String? = null) {
        val run = run ?: return
        val until = run.retryUntil ?: (r.now + t.taskRetryMs).also {
            event(r.now, "retrying", "Task: $problem${detail?.let { d -> " ($d)" } ?: ""}. Trying again for ${t.taskRetryMs / 1000} s")
        }
        this.run = run.copy(stage = TaskStage.Retrying(problem, r.now + t.taskRetryGapMs), retryUntil = until)
    }

    /** Leaves the stop out and goes on; the report says it wasn't reached. */
    private fun giveUpOnStop(problem: String, r: RobotNow) {
        val run = run ?: return
        event(r.now, "skipped", "Task: $problem. Going on without it")
        this.run = run.copy(results = run.results + unfinished(run))
        nextStop(r)
    }

    /** What became of a stop left before its time ran: not reached, unless it had started there. */
    private fun unfinished(run: TaskRun) =
        if (run.uvLeftMs != null) StopResult(run.round, run.stop.point, StopOutcome.INTERRUPTED, run.uvDoneMs, run.personPauses)
        else StopResult(run.round, run.stop.point, StopOutcome.NOT_REACHED)

    private fun nextStop(r: RobotNow) {
        val run = run ?: return
        var round = run.round
        var index = run.index + 1
        if (index >= run.task.stops.size) {
            index = 0
            round++
        }
        if (round > run.task.rounds) return finishTask(run, null, r)
        this.run = run.copy(round = round, index = index, stage = TaskStage.Checking, retryUntil = null, uvLeftMs = null, uvDoneMs = 0, personPauses = 0)
        beginStop(r)
    }

    /** The points are done. A route test goes on to try the charger, on its pile already or not. */
    private fun testDocking(run: TaskRun, r: RobotNow) {
        val docking = run.copy(stage = TaskStage.Docking)
        when {
            pileKnown && pile == null -> finishTask(docking, TaskReport.NO_PILE, r)
            r.charging == true -> finishTask(docking, null, r)
            else -> {
                event(r.now, "docking", "Route test: trying the charger")
                this.run = docking
                host.goCharge("Route test", pile, r.now)
            }
        }
    }

    private fun finishTask(run: TaskRun, reason: String?, r: RobotNow) {
        if (run.task.lampsOff && run.stage != TaskStage.Docking) return testDocking(run, r)
        cancelTrip()
        this.run = null
        val report = TaskReport(run.task, completed = true, reason = reason, results = run.results, at = r.wall, phoneAwayMs = closeAway(r.now))
        addReport(report, r.now)
        event(r.now, "finished", "Task \"${run.task.name}\" finished: ${report.done} of ${report.total} stop(s) " +
            (if (run.task.lampsOff) "reached" else "disinfected") + (reason?.let { ", $it" } ?: ""))
        when (run.task.whenDone) {
            WhenDone.CHARGER -> host.goCharge("Routine finished", pile, r.now)
            WhenDone.START -> backToFirstPoint(run, r)
            WhenDone.STAY -> Unit
        }
    }

    /** To the routine's first point, unless the robot is standing on it. Not watched: the routine is over. */
    private fun backToFirstPoint(run: TaskRun, r: RobotNow) {
        val first = run.task.stops.first().point
        val point = points.firstOrNull { it.name == first }
            ?: return event(r.now, "stay", "Task: $first is no longer on the map, so the robot stays here")
        val here = r.pose
        val to = point.pose
        when {
            here != null && to != null && dist(here, to) <= t.arrivedMetres -> atPoint = first
            r.moving || !host.tasksUnlocked || !NavToPoint.validPoint(first) -> event(r.now, "stay", "Task: couldn't set off back to $first")
            else -> { wire.send(NavToPoint(first)); event(r.now, "trip", "Back to $first") }
        }
    }

    /**
     * Ends the routine under way, if any, and switches the lamps off if they may be on. The stop it
     * was at counts as interrupted (lamps on, or counting down) or not reached. [kind] null: the
     * lamps have ended already, and say why themselves.
     */
    private fun endTask(reason: String, r: RobotNow, kind: OffKind? = OffKind.STOPPED) {
        val run = run ?: return
        cancelTrip()
        this.run = null
        val lamp = host.lamp
        if (kind != null || lamp.session != null) host.lampsOff(reason, r.now, kind ?: OffKind.STOPPED)
        val ours = lampRequestId != null && lamp.lastRunRequestId == lampRequestId
        val here = when (run.stage) {
            TaskStage.Checking -> run.uvDoneMs.takeIf { it > 0 }?.let { unfinished(run) } // else never set off for it
            TaskStage.LampsOff, TaskStage.Docking -> null // already counted
            TaskStage.Disinfecting -> StopResult(run.round, run.stop.point, StopOutcome.INTERRUPTED,
                run.uvDoneMs + (if (ours) lamp.lastRunOnMs else 0), run.personPauses + (if (ours) lamp.lastRunPersonPauses else 0))
            TaskStage.Travelling, TaskStage.Paused, is TaskStage.Retrying -> unfinished(run)
        }
        val report = TaskReport(run.task, completed = false, reason = reason, results = run.results + listOfNotNull(here), at = r.wall,
            phoneAwayMs = closeAway(r.now))
        addReport(report, r.now)
        event(r.now, "ended", "Task \"${run.task.name}\" ended: $reason. ${report.done} of ${report.total} stop(s) disinfected")
    }

    /** The routine is over: the time away so far, and the lease with it. The R25 latch stays. */
    private fun closeAway(now: Long): Long {
        awaySince?.let { awayMs += now - it }
        awaySince = null
        controller = null
        leaseAt = null
        lampRequestId = null
        endedAt = now
        return awayMs
    }

    private fun addReport(report: TaskReport, now: Long) {
        reports = (listOf(report) + reports).take(TaskReport.MAX_HISTORY)
        store.saveReports(reports)
    }

    /** The lamp controller's reasons, in the words the report's advice knows. */
    private fun plain(reason: String?): String = when (reason) {
        null -> "the lamps went off"
        Fault.MOVING.text -> "the robot moved"
        else -> reason
    }

    private fun event(now: Long, what: String, detail: String) {
        events.addLast(LampEvent(now, what, detail))
        while (events.size > 200) events.removeFirst()
    }

    /** For `GET /v1/state`: the routine under way, or null. R26: where it is and what happened while away. */
    fun runJson(now: Long): String? {
        val run = run ?: return null
        val since = awaySince
        val lamp = host.lamp
        val uvLeft = if (run.stage == TaskStage.Disinfecting && lamp.session?.requestId == lampRequestId) lamp.remainingMs(now) else run.uvLeftMs
        return Json.obj(
            "id" to run.task.id,
            "name" to run.task.name,
            "stage" to run.stage.word,
            "problem" to (run.stage as? TaskStage.Retrying)?.problem,
            "round" to run.round,
            "rounds" to run.task.rounds,
            "stop" to run.stop.point,
            "number" to run.number,
            "total" to run.total,
            "uvLeftMs" to uvLeft,
            "lampsOff" to run.task.lampsOff,
            "controller" to controller,
            "phoneAway" to (since != null),
            "phoneAwayMs" to (awayMs + (since?.let { now - it } ?: 0)),
            "results" to Json.Raw(Json.arr(run.results.map {
                Json.Raw(Json.obj("round" to it.round, "point" to it.point, "outcome" to it.outcome.name, "uv_ms" to it.uvMs,
                    "person_pauses" to it.personPauses))
            })),
            "events" to Json.Raw(Json.arr(events.toList().takeLast(20).map {
                Json.Raw(Json.obj("agoMs" to now - it.at, "what" to it.what, "detail" to it.detail))
            })),
        )
    }

    /** One line for the robot's screen, or null with no routine. */
    fun screenLine(): String? {
        val run = run ?: return null
        val where = when (run.stage) {
            TaskStage.Travelling -> "to ${run.stop.point}"
            TaskStage.Docking -> "trying the charger"
            TaskStage.Paused -> "paused"
            is TaskStage.Retrying -> "can't reach ${run.stop.point}, trying again"
            else -> "at ${run.stop.point}"
        }
        return "${run.task.name} · ${run.number} of ${run.total} · $where"
    }

    companion object {
        /** How long the robot must stay still after a "cancelled" line for it to count. GUESS. */
        const val CANCEL_CONFIRM_MS = 2_000L
        /** Still moving this long after a "cancelled" line: it was a stale one (a real cancel stops the robot well within it). GUESS. */
        const val CANCEL_GRACE_MS = 3_000L
        const val PHONE_AWAY = "Phone away, finishing the routine"
        /** Faults that refuse lamps but aren't the routine's to report before it starts. */
        private val NOT_UV_BLOCKERS = setOf(Fault.SENSOR_OFF, Fault.SENSOR_NO_ANSWER, Fault.MOVING, Fault.CHARGE_TRIP)

        fun dist(a: Pair<Double, Double>, b: Pair<Double, Double>) = Math.hypot(a.first - b.first, a.second - b.second)

        private fun uvTimeText(ms: Long): String = if (ms % 60_000 == 0L) "${ms / 60_000} min" else Signage.clock(ms)!!
    }
}
