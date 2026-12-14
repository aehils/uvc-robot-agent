package com.expiation.robotagent.core

/**
 * The navigation trip under way, whoever sent it (the phone's GO or Go to charger, a routine,
 * the charge trip), from `nav_result` over serial. Seen from our robot 2026-11-10 [TESTED]:
 * `{6 0 Point 1 …}` taken, `{1 0 Point 1 6.3 …}` set off, `{3 0 charging_approach …}` there,
 * `{4 0 Point 1 …}` cancelled, `{0 0 -1 …}` idle (ignored).
 *
 * So the screen shows ROBOT MOVING for a whole trip, not only while the wheels turn (a turn on
 * the spot ends in a still moment); GOING TO CHARGE for a trip to the charger, through docking;
 * and, when the e-stop ends a trip, where it was going until someone cancels it on the screen.
 */
class TripTracker(private val dockWaitMs: Long = DOCK_WAIT_MS) {
    /** The goal's name while a trip is under way. */
    var goal: String? = null; private set
    /** The goal of a trip the e-stop (or a phone's STOP) ended, until [dismiss] or a new trip. */
    var stopped: String? = null; private set
    /** What ended [stopped]. */
    var stoppedBy: Cause? = null; private set

    enum class Cause { ESTOP, PHONE }
    /** On the way to the charger, or arrived and docking, until it charges. */
    var toCharger = false; private set
    private var arrivedAt: Long? = null

    fun onNavResult(r: Msg.NavResult, now: Long) {
        val name = r.name.trim().takeIf { it.isNotEmpty() && it != "-1" }
        // Stale lines (`{4 0 -1 ..}`, or an old trip's name) keep coming after a cancel: an end only counts for the goal under way.
        val ours = name != null && name == goal
        when {
            r.refused -> if (ours) clear()
            (r.state == 6 || r.state == 1) && name != null -> {
                goal = name; stopped = null; stoppedBy = null; toCharger = isCharger(name); arrivedAt = null
            }
            r.state == 3 && ours -> {
                // Arrived at the charger's approach point: it docks next, still "going to charge".
                if (toCharger && r.code == 0) arrivedAt = now else toCharger = false
                goal = null
            }
            r.state == 4 && ours -> { goal = null; toCharger = false; arrivedAt = null }
        }
    }

    private var phoneStopAt: Long? = null

    /**
     * The e-stop went down: any trip is cancelled (the agent sends the cancel), so remember where it
     * was going. Phones send STOP when they see the e-stop pressed, and that can land before the
     * robot's own serial line says so: a phone's stop under [PHONE_STOP_ESTOP_MS] old is the e-stop's.
     */
    fun onEstopPressed(now: Long) {
        val justStoppedByPhone = stoppedBy == Cause.PHONE && phoneStopAt?.let { now - it < PHONE_STOP_ESTOP_MS } == true
        (goal ?: stopped.takeIf { justStoppedByPhone })?.let { stopped = it; stoppedBy = Cause.ESTOP }
        clear()
    }

    /**
     * A phone's STOP: a trip under way is remembered as stopped, as the e-stop does, so the screen
     * offers Resume and Cancel. A trip the e-stop already stopped now counts as stopped by the phone:
     * phones offer to resume an e-stop's stop by themselves, never a STOP's.
     */
    fun onPhoneStop(now: Long) {
        val g = goal ?: stopped ?: return
        stopped = g; stoppedBy = Cause.PHONE; phoneStopAt = now
        clear()
    }

    fun tick(now: Long, charging: Boolean?) {
        if (charging == true || arrivedAt?.let { now - it >= dockWaitMs } == true) { toCharger = false; arrivedAt = null }
    }

    /** Cancel on the screen, or something else starting (UV, a routine): forget the stopped trip. */
    fun dismiss() { stopped = null; stoppedBy = null }

    private fun clear() { goal = null; toCharger = false; arrivedAt = null }

    companion object {
        /** After arriving at the approach point, how long docking may take before it stops counting as a charge trip. GUESS. */
        const val DOCK_WAIT_MS = 60_000L
        /** A phone's STOP this close before the e-stop is seen pressed was sent because of it. */
        const val PHONE_STOP_ESTOP_MS = 2_000L
        fun isCharger(name: String) = name == "charging_approach" || name.contains("charg", ignoreCase = true)
        /** The goal as people say it. */
        fun spoken(name: String) = if (isCharger(name)) "the charger" else name
    }
}
