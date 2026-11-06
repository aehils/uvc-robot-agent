package com.expiation.robotagent.core

/**
 * The human sensor, as far as day 1 showed [TESTED 2026-11-05]:
 * - IO mode 3 switches it on; the board answers `05 00` within 0.6 s. Mode 0: no `05` frames.
 * - Four PIR-style domes, one bit each. It reports only on change, so silence means
 *   "unchanged", and a dead sensor looks exactly like an empty room (R10).
 * - It is a motion sensor: a still person 2 m in front went unseen for 41 s.
 *
 * So "person" stays true for [Tuning.sensorHoldMs] after the last non-zero frame, and
 * "clear" only ever means "nothing moved lately", never "the room is empty".
 */
class SensorTracker(private val t: Tuning) {
    enum class Mode { OFF, ARMING, ON, NO_ANSWER }

    var mode = Mode.OFF; private set
    var mask = 0; private set
    var armedAt: Long? = null; private set
    var lastMovementAt: Long? = null; private set
    var lastFrameAt: Long? = null; private set
    val bitLastSeen = HashMap<Int, Long>()
    var frames = 0L; private set

    fun armed(now: Long) {
        if (mode == Mode.ON || mode == Mode.ARMING) return
        mode = Mode.ARMING
        armedAt = now
        mask = 0
    }

    fun disarmed() {
        mode = Mode.OFF
        armedAt = null
        mask = 0
    }

    fun onMask(v: Int, now: Long) {
        frames++
        lastFrameAt = now
        if (mode == Mode.ARMING || mode == Mode.NO_ANSWER) mode = Mode.ON
        mask = v
        if (v != 0) {
            lastMovementAt = now
            var b = 1
            while (b <= 0x80) { if (v and b != 0) bitLastSeen[b] = now; b = b shl 1 }
        }
    }

    fun tick(now: Long) {
        val a = armedAt
        if (mode == Mode.ARMING && a != null && now - a > t.sensorConfirmMs) mode = Mode.NO_ANSWER
    }

    /** Something moved within the hold time (or a bit is still set). Only meaningful when ON. */
    fun person(now: Long): Boolean {
        if (mode != Mode.ON) return false
        if (mask != 0) return true
        val m = lastMovementAt ?: return false
        return now - m < t.sensorHoldMs
    }

    /** How long nothing has moved, since the sensor came on. Null when it isn't on. */
    fun clearForMs(now: Long): Long? {
        if (mode != Mode.ON || mask != 0) return if (mode == Mode.ON) 0 else null
        val since = maxOf(lastMovementAt ?: Long.MIN_VALUE, armedAt ?: now)
        return now - since
    }
}

/** Moving or not, from the pose stream. Thresholds are guesses until pose jitter is measured. */
class MotionTracker(private val t: Tuning) {
    private val poses = ArrayDeque<Triple<Long, Double, Double>>()
    private val thetas = ArrayDeque<Double>()
    var moving = false; private set
    var lastPoseAt: Long? = null; private set

    fun onPose(p: Msg.Pose, now: Long) {
        lastPoseAt = now
        poses.addLast(Triple(now, p.x, p.y)); thetas.addLast(p.theta)
        while (poses.size > 1 && now - poses.first().first > t.motionWindowMs) { poses.removeFirst(); thetas.removeFirst() }
        var maxD = 0.0; var maxR = 0.0
        for (i in poses.indices) {
            val dx = poses[i].second - p.x; val dy = poses[i].third - p.y
            maxD = maxOf(maxD, Math.hypot(dx, dy))
            maxR = maxOf(maxR, angleDiff(thetas[i], p.theta))
        }
        moving = maxD > t.motionMetres || maxR > t.motionRadians
    }

    private fun angleDiff(a: Double, b: Double): Double {
        var d = Math.abs(a - b) % (2 * Math.PI)
        if (d > Math.PI) d = 2 * Math.PI - d
        return d
    }
}
