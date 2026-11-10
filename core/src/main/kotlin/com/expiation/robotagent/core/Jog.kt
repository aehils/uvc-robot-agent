package com.expiation.robotagent.core

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

/** A speed for the navigation computer's `/cmd/speed`: forward m/s (negative = back), turn rad/s (positive = left). */
data class Velocity(val vx: Double, val vth: Double) {
    val still: Boolean get() = vx == 0.0 && vth == 0.0
    fun json(): String = "{\"vx\":%.3f,\"vth\":%.3f}".format(java.util.Locale.US, vx, vth)

    companion object { val ZERO = Velocity(0.0, 0.0) }
}

/** The robot screen's four arrows. */
enum class Arrow(val word: String) {
    FORWARD("Forward"), BACK("Back"), LEFT("Left"), RIGHT("Right");

    val velocity: Velocity get() = when (this) {
        FORWARD -> Velocity(min(Jog.FORWARD_SPEED, Jog.MAX_LINEAR), 0.0)
        BACK -> Velocity(-min(Jog.BACKWARD_SPEED, Jog.MAX_LINEAR), 0.0)
        LEFT -> Velocity(0.0, min(Jog.TURN_SPEED, Jog.MAX_ANGULAR))
        RIGHT -> Velocity(0.0, -min(Jog.TURN_SPEED, Jog.MAX_ANGULAR))
    }
}

/**
 * Hold-to-drive, the phone's rules (DriveController.hold): while an arrow is held the screen
 * streams `/cmd/speed` every [TICK_MS] on a straight-line ramp, up to speed and back down to zero,
 * never more than one small stair per command. The robot applies each speed at once with no ramp
 * of its own, so this ramp is all that stands between the driver and a hard stop. If commands stop
 * arriving, the robot's own watchdog stops it about a second after the last one.
 *
 * One [Jog] per press-and-drive. Plain state, no clock of its own: the screen's loop asks [next]
 * each tick with the time and whether driving is allowed (the agent's [Agent.screenDrive]), sends
 * what it answers, and reports with [sent] or [failed]. Null from [next]: the stream is done.
 */
class Jog {
    private var arrow: Arrow? = null
    private var pressedAt = 0L
    private var aliveAt = 0L
    private var jumpToZero = false
    private var zeros = 0
    private var failures = 0
    /** The last speed the robot accepted. */
    var current: Velocity = Velocity.ZERO; private set
    /** Why the last hold ended early, for the screen; null after a plain let-go. */
    var ended: String? = null; private set
    val held: Arrow? get() = arrow

    /** [a] pressed down. A press while still slowing from the last one ramps from where it is. */
    fun press(a: Arrow, now: Long) { arrow = a; pressedAt = now; aliveAt = now; zeros = 0; ended = null }

    /** The screen still sees the arrow down. Without word for [ALIVE_TIMEOUT_MS] it counts as let go. */
    fun alive(now: Long) { if (arrow != null) aliveAt = now }

    /** Let go: slow to a stop. */
    fun release() { arrow = null }

    /** Stop now, without the ramp down (the robot already stopped, or something is in the way). */
    fun halt(why: String?) { if (arrow != null || !current.still) ended = why; arrow = null; jumpToZero = true }

    /** What to send now, or null when the robot has been sent zero and there's nothing more to do. */
    fun next(now: Long, allowed: Boolean, problem: String? = null): Velocity? {
        val a = arrow
        when {
            !allowed -> halt(problem ?: "Stopped.")
            a != null && now - aliveAt > ALIVE_TIMEOUT_MS -> { arrow = null; ended = "Lost track of the button. Press again." }
            a != null && now - pressedAt > HOLD_MAX_MS -> { arrow = null; ended = "Let go and press again to keep driving." }
        }
        val target = arrow?.velocity ?: Velocity.ZERO
        val next = if (jumpToZero) Velocity.ZERO else ramp(current, target)
        if (next.still && current.still) {
            if (++zeros > FINAL_ZEROS) return null
        } else zeros = 0
        return next
    }

    /** The robot took [v]. */
    fun sent(v: Velocity) { current = v; failures = 0; if (v.still) jumpToZero = false }

    /** A speed command didn't get through. True: give up on the stream (the robot's watchdog stops it). */
    fun failed(): Boolean {
        failures++
        if (failures >= FAILS && arrow != null) { arrow = null; ended = "The robot isn't answering. Let go and press again." }
        if (failures >= GIVE_UP) { current = Velocity.ZERO; return true }
        return false
    }

    companion object {
        const val FORWARD_SPEED = 0.3   // m/s
        const val BACKWARD_SPEED = 0.2  // m/s: the lidar sees less behind
        const val TURN_SPEED = 0.4      // rad/s, about 23°/s
        const val MAX_LINEAR = 0.3
        const val MAX_ANGULAR = 0.5
        const val ACCEL = 0.4           // m/s²: 0.02 m/s per command
        const val ANGULAR_ACCEL = 0.8   // rad/s²
        const val BRAKE = 0.8           // m/s²: from 0.3 m/s to rest in about 0.35 s
        const val ANGULAR_BRAKE = 1.6
        const val START_VX = 0.05       // from rest, start here at once: slower barely turns the wheels
        const val START_VTH = 0.1
        const val TICK_MS = 50L         // the robot's watchdog needs a command at least every ~1 s
        const val FINAL_ZEROS = 1
        const val FAILS = 3             // failures in a row before a hold ends
        const val GIVE_UP = 8           // ...and before the stream stops trying
        const val ALIVE_MS = 100L       // the screen reports a held arrow this often
        const val ALIVE_TIMEOUT_MS = 400L
        const val HOLD_MAX_MS = 30_000L // one press drives this long at most

        /** One stair from [from] towards [to]. */
        fun ramp(from: Velocity, to: Velocity) = Velocity(
            stair(from.vx, to.vx, ACCEL, BRAKE, START_VX),
            stair(from.vth, to.vth, ANGULAR_ACCEL, ANGULAR_BRAKE, START_VTH),
        )

        /**
         * One axis of [ramp]. From rest it starts at [start] at once; it speeds up at [up] and slows
         * at [down]. At or below [start], slowing to a stop goes straight to zero. Reversing slows to
         * zero first, then starts the other way.
         */
        private fun stair(a: Double, b: Double, up: Double, down: Double, start: Double): Double {
            if (a == b) return b
            val tick = TICK_MS / 1000.0
            val away = a == 0.0 || (sign(a) == sign(b) && abs(b) > abs(a))
            if (away) return if (abs(a) < start) sign(b) * min(start, abs(b)) + 0.0 else toward(a, b, up * tick)
            val goal = if (b != 0.0 && sign(b) == sign(a)) b else 0.0
            val next = toward(a, goal, down * tick)
            return if (goal == 0.0 && abs(next) <= start) 0.0 else next
        }

        private fun toward(a: Double, b: Double, step: Double) =
            (if (abs(b - a) <= step + 1e-9) b else a + step * sign(b - a)) + 0.0 // + 0.0: never -0.0
    }
}
