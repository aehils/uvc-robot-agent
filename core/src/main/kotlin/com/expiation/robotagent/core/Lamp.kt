package com.expiation.robotagent.core

/** Who started a run. TASK: a routine the agent runs (Phase 2); its lease is the routine's, not the lamps'. */
enum class Source { SCREEN, PHONE, TASK }

/** Reasons the lamps can't be on. [hard] faults end a run; PERSON pauses it (R9). */
enum class Fault(val text: String, val hard: Boolean = true) {
    LOCKED("Lamps are locked on this robot"),
    SERIAL_DOWN("No data from the robot's base"),
    BOARD_SILENT("The power board has gone quiet"),
    NO_CORE_DATA("No status from the robot's base"),
    /** E3: no recent `nav:pose`, so whether the robot is moving or where it is isn't known. */
    NO_POSE("No position from the robot"),
    ESTOP("Emergency stop pressed"),
    BUMPER("Bumper pressed"),
    CLIFF("Drop sensor triggered"),
    MOVING("The robot is moving"),
    LOST_POSITION("The robot lost its position"),
    SENSOR_FAULT("A base sensor reports a fault"),
    SENSOR_NO_ANSWER("The person sensor didn't switch on"),
    SENSOR_OFF("The person sensor is off"),
    PERSON("Someone moved nearby", hard = false),
    CHARGE_TRIP("The robot is going to charge"),
    MAP_CHANGING("A map change is in progress"),
    /** The robot's own screen has its map page open and may drive it by hand ([Agent.screenDrive]). */
    SCREEN_DRIVE("The robot is being driven from its screen"),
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
    /**
     * Lamps off, warning people. [resume] = the short warning before UV comes back after a
     * movement pause, not the first countdown. Both look the same on the wire ("countdown").
     * Movement during it holds the lamps back once it has run; it never restarts it (R9).
     */
    data class Countdown(val endsAt: Long, val lampMsLeft: Long, val resume: Boolean = false, val since: Long = endsAt) : LampState
    data class On(val since: Long, val endsAt: Long) : LampState
    /**
     * Lamps off because something moved ("paused_person" on the wire). Two kinds:
     * - [warned] false: movement with the lamps on. After [Tuning.sensorHoldMs] clear, a
     *   short warning ([Tuning.resumeWarningMs]), then the rest of the time.
     * - [warned] true: the countdown or warning has run, but something moved during it. The
     *   lamps come on as soon as nothing has moved for [Tuning.countdownQuietMs]. No new warning.
     */
    data class PersonWait(val lampMsLeft: Long, val since: Long, val warned: Boolean = false, val resume: Boolean = false) : LampState
}

data class Decision(val accepted: Boolean, val reasons: List<String>, val requestId: String)

/** Why the last run ended, for the robot's screen. */
enum class OffKind { TIME_UP, LOST_PHONE, STOPPED, FAULT, PERSON,
    /** Movement held the lamps off for [Tuning.uvBlockedLimitMs] in a row: the run gives up (a routine skips the stop). */
    BLOCKED }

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

    /** This run so far: time with the lamps on, and movement pauses (entries into [LampState.PersonWait]). */
    var runOnMs = 0L; private set
    var runPersonPauses = 0; private set
    /** The last run that ended: its request, its time lit, its movement pauses. For a routine's report. */
    var lastRunRequestId: String? = null; private set
    var lastRunOnMs = 0L; private set
    var lastRunPersonPauses = 0; private set

    /** When movement last started holding the lamps off, until they light again. */
    private var blockedSince: Long? = null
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
        runOnMs = 0
        runPersonPauses = 0
        blockedSince = null
        state = LampState.Countdown(now + countdownMs, lampMs, since = now)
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
        val s = session
        val wasRunning = s != null
        (state as? LampState.On)?.let { runOnMs += (minOf(now, it.endsAt) - it.since).coerceAtLeast(0) }
        if (s != null) { lastRunRequestId = s.requestId; lastRunOnMs = runOnMs; lastRunPersonPauses = runPersonPauses }
        session = null
        leaseAt = null
        state = LampState.Off
        // Only a run's end says why the lamps went off: a late OFF from a phone after
        // "Time up" or "Lost the phone" mustn't hide the real reason.
        if (wasRunning) { lastOffReason = reason; lastOffKind = kind; lastRunEndedAt = now }
        sendOff(now)
        event(now, "off", if (wasRunning) reason else "$reason (already off)")
    }

    /**
     * [sensorClearForMs] is how long nothing has moved, counted from when the sensor came on
     * (null when it isn't on). Movement *during* a phase is "clear for less than the phase
     * has lasted". The sensor's own person flag can't be used for that: it stays set for
     * [Tuning.sensorHoldMs] after the last movement, longer than [Tuning.countdownQuietMs].
     */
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
        // With the lamps off (a countdown, or held for a person), the robot settling on its point is
        // only a reason to wait, not to end the run: the lamps never light while it moves (below).
        // With them on, any movement is OFF at once, as every hard fault is.
        val lit = state is LampState.On
        faults.firstOrNull { it.hard && (lit || it != Fault.MOVING) }?.let { stop(it.text, now, OffKind.FAULT); return }
        val moving = Fault.MOVING in faults
        val person = Fault.PERSON in faults
        // Movement can't hold a run off for ever (a fan, a curtain): after the limit in a row, it gives up.
        if (state is LampState.PersonWait || (state as? LampState.Countdown)?.resume == true) {
            val since = blockedSince ?: now.also { blockedSince = it }
            if (now - since >= t.uvBlockedLimitMs) { stop(BLOCKED_TEXT, now, OffKind.BLOCKED); return }
        }
        val clear = sensorClearForMs
        fun movedSince(t0: Long) = clear == null || clear < now - t0
        when (val st = state) {
            is LampState.Countdown -> when {
                now < st.endsAt -> {}
                moving -> {} // the countdown has run, but the robot isn't still yet: light once it is
                clear == null -> {} // sensor not on: never light; a silent sensor becomes a fault
                // The countdown has run. Nothing moved during it: lamps on. Otherwise hold
                // them back until it has been quiet long enough.
                !movedSince(st.since) || clear >= t.countdownQuietMs -> lampsOn(now, st.lampMsLeft)
                else -> {
                    state = LampState.PersonWait(st.lampMsLeft, now, warned = true, resume = st.resume)
                    runPersonPauses++
                    event(now, "person", "Movement during the ${if (st.resume) "warning" else "countdown"}: lamps wait for ${t.countdownQuietMs / 1000} s with nothing moving")
                }
            }
            is LampState.On -> when {
                // Only movement since the lamps came on: an earlier one was already waited out.
                person && movedSince(st.since) -> {
                    sendOff(now)
                    val left = (st.endsAt - now).coerceAtLeast(0)
                    if (t.resumeAfterPerson) {
                        runOnMs += now - st.since
                        runPersonPauses++
                        state = LampState.PersonWait(left, now)
                        event(now, "person", "Movement seen: lamps OFF, ${left / 1000} s left")
                    } else {
                        stop("Someone moved nearby", now, OffKind.PERSON)
                    }
                }
                now >= st.endsAt -> stop("Time up", now, OffKind.TIME_UP)
            }
            is LampState.PersonWait -> when {
                st.warned -> if (!moving && clear != null && clear >= t.countdownQuietMs) lampsOn(now, st.lampMsLeft)
                !person && clear != null && clear >= t.sensorHoldMs -> {
                    state = LampState.Countdown(now + t.resumeWarningMs, st.lampMsLeft, resume = true, since = now)
                    event(now, "countdown", "Nothing moved for ${clear / 1000} s: UV resumes in ${t.resumeWarningMs / 1000} s")
                }
            }
            LampState.Off -> {}
        }
    }

    private fun lampsOn(now: Long, ms: Long) {
        blockedSince = null
        wire.send(Cmd.LAMP_ON)
        state = LampState.On(now, now + ms)
        event(now, "on", "Lamps ON for ${ms / 1000} s")
    }

    /** OFF is still being repeated (R5): a routine waits for that before it drives on. */
    val offPending: Boolean get() = offLeft > 0

    /**
     * For the guardian: could the lamps be lit right now, or within the next heartbeat? Errs on yes.
     * A countdown or person-wait counts: ON can go out between two beats, and a crash right after
     * it would otherwise leave the guardian's last beat saying "not lit".
     */
    fun maybeLit(now: Long): Boolean =
        state !is LampState.Off || offLeft > 0 || (lastOffSentAt?.let { now - it < 3_000 } ?: true)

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

    companion object {
        const val BLOCKED_TEXT = "Movement kept the UV off for 10 minutes"
    }
}
