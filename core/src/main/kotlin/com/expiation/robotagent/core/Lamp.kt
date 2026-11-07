package com.expiation.robotagent.core

enum class Source { SCREEN, PHONE }

/** Reasons the lamps can't be on. [hard] faults end a run; PERSON pauses it (R9). */
enum class Fault(val text: String, val hard: Boolean = true) {
    LOCKED("Lamps are locked on this robot"),
    SERIAL_DOWN("No data from the robot's base"),
    BOARD_SILENT("The power board has gone quiet"),
    NO_CORE_DATA("No status from the robot's base"),
    ESTOP("Emergency stop pressed"),
    BUMPER("Bumper pressed"),
    CLIFF("Drop sensor triggered"),
    MOVING("The robot is moving"),
    LOST_POSITION("The robot lost its position"),
    SENSOR_FAULT("A base sensor reports a fault"),
    SENSOR_NO_ANSWER("The person sensor didn't switch on"),
    SENSOR_OFF("The person sensor is off"),
    PERSON("Someone moved nearby", hard = false),
}

data class Session(
    val requestId: String,
    val source: Source,
    val controller: String?,
    val lampMs: Long,
    val countdownMs: Long,
    val acceptedAt: Long,
)

sealed interface LampState {
    data object Off : LampState
    data class Countdown(val endsAt: Long, val lampMsLeft: Long) : LampState
    data class On(val since: Long, val endsAt: Long) : LampState
    /** Lamps off because something moved; resumes with a full countdown after the all-clear. */
    data class PersonWait(val lampMsLeft: Long, val since: Long) : LampState
}

data class Decision(val accepted: Boolean, val reasons: List<String>, val requestId: String)

/** Why the last run ended, for the robot's screen. */
enum class OffKind { TIME_UP, LOST_PHONE, STOPPED, FAULT, PERSON }

data class LampEvent(val at: Long, val what: String, val detail: String)

/**
 * Lamp authority (R2–R7, R9). Every ON carries a time limit; the agent runs the timer;
 * a phone-started run needs its lease renewed; OFF is sent several times because there is
 * no read-back. Call [tick] every 100 ms from one thread.
 */
class LampController(private val t: Tuning, private val wire: Wire) {
    var state: LampState = LampState.Off; private set
    var session: Session? = null; private set
    var lastOffReason: String? = null; private set
    var lastOffKind: OffKind? = null; private set
    /** When a run last ended (not when OFF was last sent). */
    var lastRunEndedAt: Long? = null; private set
    var leaseAt: Long? = null; private set
    val events = ArrayDeque<LampEvent>()

    private var offLeft = 0
    private var nextOffAt = 0L
    private var lastOffSentAt: Long? = null
    private val decided = LinkedHashMap<String, Decision>()

    /** R6: OFF before anything else, on every start. */
    fun start(now: Long) {
        sendOff(now)
        event(now, "start", "OFF sent on agent start")
    }

    fun requestOn(
        lampMs: Long, countdownMs: Long, source: Source, controller: String?, requestId: String,
        blockers: List<Fault>, now: Long,
    ): Decision {
        decided[requestId]?.let { return it } // a repeat after a timeout can't start twice
        val reasons = ArrayList<String>()
        blockers.filter { it.hard }.mapTo(reasons) { it.text }
        if (lampMs <= 0) reasons += "No lamp time given"
        if (lampMs > t.maxLampMs) reasons += "Longer than ${t.maxLampMs / 60_000} minutes"
        if (countdownMs < 5_000) reasons += "Countdown shorter than 5 s"
        if (session != null) reasons += "A run is already going"
        if (source == Source.PHONE && controller.isNullOrBlank()) reasons += "No phone id"
        val d = Decision(reasons.isEmpty(), reasons, requestId)
        remember(d)
        if (!d.accepted) {
            event(now, "refused", reasons.joinToString("; "))
            return d
        }
        session = Session(requestId, source, controller, lampMs, countdownMs, now)
        leaseAt = now
        state = LampState.Countdown(now + countdownMs, lampMs)
        event(now, "countdown", "${lampMs / 1000} s of UV after ${countdownMs / 1000} s, from ${source.name.lowercase()}")
        return d
    }

    /** One controller at a time (section 6): only the phone that started the run can renew it. */
    fun renewLease(controller: String, now: Long): Boolean {
        val s = session ?: return false
        if (s.source != Source.PHONE || s.controller != controller) return false
        leaseAt = now
        return true
    }

    /** Lamps off, from anywhere, always. Sends OFF even if we think they're already off. */
    fun stop(reason: String, now: Long, kind: OffKind = OffKind.STOPPED) {
        val wasRunning = session != null
        session = null
        leaseAt = null
        state = LampState.Off
        lastOffReason = reason
        if (wasRunning) { lastOffKind = kind; lastRunEndedAt = now }
        sendOff(now)
        event(now, "off", if (wasRunning) reason else "$reason (already off)")
    }

    fun tick(now: Long, faults: List<Fault>, sensorClearForMs: Long?) {
        if (offLeft > 0 && now >= nextOffAt) {
            wire.send(Cmd.LAMP_OFF)
            lastOffSentAt = now
            offLeft--
            nextOffAt = now + t.offRepeatGapMs
        }
        val s = session ?: return
        val lease = leaseAt
        if (s.source == Source.PHONE && lease != null && now - lease > t.leaseTimeoutMs) {
            stop("Lost the phone: lamps off", now, OffKind.LOST_PHONE); return
        }
        faults.firstOrNull { it.hard }?.let { stop(it.text, now, OffKind.FAULT); return }
        val person = Fault.PERSON in faults
        when (val st = state) {
            is LampState.Countdown -> when {
                person -> {
                    state = LampState.PersonWait(st.lampMsLeft, now)
                    event(now, "person", "Movement during the countdown: waiting for the all-clear")
                }
                now >= st.endsAt -> {
                    wire.send(Cmd.LAMP_ON)
                    state = LampState.On(now, now + st.lampMsLeft)
                    event(now, "on", "Lamps ON for ${st.lampMsLeft / 1000} s")
                }
            }
            is LampState.On -> when {
                person -> {
                    sendOff(now)
                    val left = (st.endsAt - now).coerceAtLeast(0)
                    if (t.resumeAfterPerson) {
                        state = LampState.PersonWait(left, now)
                        event(now, "person", "Movement seen: lamps OFF, ${left / 1000} s left")
                    } else {
                        stop("Someone moved nearby", now, OffKind.PERSON)
                    }
                }
                now >= st.endsAt -> stop("Time up", now, OffKind.TIME_UP)
            }
            is LampState.PersonWait -> {
                val clear = sensorClearForMs ?: 0
                if (!person && clear >= t.sensorHoldMs) {
                    state = LampState.Countdown(now + s.countdownMs, st.lampMsLeft)
                    event(now, "countdown", "All clear for ${clear / 1000} s: full countdown again")
                }
            }
            LampState.Off -> {}
        }
    }

    /** For the guardian: could the lamps be lit right now? Errs on yes. */
    fun maybeLit(now: Long): Boolean =
        state is LampState.On || offLeft > 0 || (lastOffSentAt?.let { now - it < 3_000 } ?: true)

    fun remainingMs(now: Long): Long? = when (val st = state) {
        is LampState.On -> (st.endsAt - now).coerceAtLeast(0)
        is LampState.Countdown -> st.lampMsLeft
        is LampState.PersonWait -> st.lampMsLeft
        LampState.Off -> null
    }

    private fun sendOff(now: Long) {
        wire.send(Cmd.LAMP_OFF)
        lastOffSentAt = now
        offLeft = t.offRepeats - 1
        nextOffAt = now + t.offRepeatGapMs
    }

    private fun remember(d: Decision) {
        decided[d.requestId] = d
        while (decided.size > 50) decided.remove(decided.keys.first())
    }

    private fun event(now: Long, what: String, detail: String) {
        events.addLast(LampEvent(now, what, detail))
        while (events.size > 200) events.removeFirst()
    }
}
