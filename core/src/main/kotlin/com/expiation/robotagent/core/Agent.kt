package com.expiation.robotagent.core

/** One line of the on-screen log. `out` = we sent it. */
data class LogLine(val at: Long, val out: Boolean, val text: String, val kind: String)

/** Per-kind message counts over a sliding window, to show stream rates and spot silence. */
class RateMeter(private val windowMs: Long = 5_000) {
    private val times = HashMap<String, ArrayDeque<Long>>()
    fun hit(kind: String, now: Long) {
        val q = times.getOrPut(kind) { ArrayDeque() }
        q.addLast(now)
        while (q.isNotEmpty() && now - q.first() > windowMs) q.removeFirst()
    }
    fun rates(now: Long): Map<String, Double> = times.mapValues { (_, q) ->
        while (q.isNotEmpty() && now - q.first() > windowMs) q.removeFirst()
        q.size * 1000.0 / windowMs
    }.filterValues { it > 0 }
}

/**
 * The whole agent minus Android: feed it serial bytes and a 100 ms tick, and it decides.
 * All calls must come from one thread (the app's agent thread). Times are monotonic ms.
 */
class Agent(
    val t: Tuning = Tuning(),
    wire: Wire,
    /** Lamps stay locked unless the robot carries the unlock file (see the app). */
    var lampsUnlocked: Boolean = false,
) {
    private val log = ArrayDeque<LogLine>()
    private val out = Wire { cmd ->
        check(!Cmd.forbidden(cmd.text))
        wire.send(cmd)
        addLog(lastNow, true, cmd.text, "sent")
    }

    val decoder = FrameDecoder()
    val sensor = SensorTracker(t)
    val motion = MotionTracker(t)
    val lamp = LampController(t, out)
    val rates = RateMeter()

    var lastFrameAt: Long? = null; private set
    var lastBoardAt: Long? = null; private set
    var core: Msg.Core? = null; private set
    var coreAt: Long? = null; private set
    var checkSensors: List<Int>? = null; private set
    var lastMissposeAt: Long? = null; private set
    var powerOffAt: Long? = null; private set
    var rosHostname: String? = null; private set
    var rosIp: String? = null; private set
    private var sensorManual = false
    private val lastValue = HashMap<String, String>()
    private var lastNow = 0L

    /** On every opening of the port, including a reopen after a serial failure. */
    fun start(now: Long) {
        lastNow = now
        if (lamp.session != null) { lamp.stop("The serial line was reopened", now, OffKind.FAULT); afterRun() }
        lamp.start(now)                 // R6: OFF first
        out.send(Cmd.IO_CLOSE_ALL)      // a known IO mode, as Reeman's home screen leaves it
        sensor.disarmed()
        out.send(Cmd.HOSTNAME_GET)
        out.send(Cmd.IP_REQUEST)
    }

    fun onBytes(data: ByteArray, n: Int, now: Long) {
        lastNow = now
        for (text in decoder.feed(data, 0, n)) onText(text, now)
    }

    fun onText(text: String, now: Long) {
        lastNow = now
        lastFrameAt = now
        val msg = Messages.parse(text)
        val kind = Messages.kind(text)
        rates.hit(kind, now)
        when (msg) {
            is Msg.Pose -> motion.onPose(msg, now)
            is Msg.Core -> { core = msg; coreAt = now }
            is Msg.Sensor -> sensor.onMask(msg.mask, now)
            Msg.BoardAlive -> lastBoardAt = now
            is Msg.CheckSensors -> checkSensors = msg.values
            Msg.Misspose -> lastMissposeAt = now
            Msg.PowerOff -> {
                powerOffAt = now
                lamp.stop("Power button pressed", now, OffKind.FAULT)
            }
            is Msg.Other -> when {
                text.startsWith("hostname:") -> rosHostname = text.substringAfter(':').trim()
                text.startsWith("ip") -> IPV4.find(text)?.let { rosIp = it.value }
            }
            else -> {}
        }
        // Log what's worth reading: events, sensor frames, and steady streams only when they change.
        val worth = when (msg) {
            is Msg.Sensor, is Msg.Base -> true
            is Msg.Core, is Msg.CheckSensors -> lastValue.put(kind, text) != text
            else -> kind !in ROUTINE
        }
        if (worth) addLog(now, false, Messages.mask(text), kind)
    }

    fun tick(now: Long) {
        lastNow = now
        sensor.tick(now)
        val wasRunning = lamp.session != null
        lamp.tick(now, faults(now), sensor.clearForMs(now))
        if (wasRunning && lamp.session == null) afterRun()
    }

    /** Everything that stops or refuses lamps right now. */
    fun faults(now: Long): List<Fault> {
        val f = ArrayList<Fault>()
        if (!lampsUnlocked) f += Fault.LOCKED
        if (lastFrameAt.let { it == null || now - it > t.serialSilentMs }) f += Fault.SERIAL_DOWN
        if (lastBoardAt.let { it == null || now - it > t.boardSilentMs }) f += Fault.BOARD_SILENT
        val c = core
        if (c == null || coreAt.let { it == null || now - it > t.coreStaleMs }) f += Fault.NO_CORE_DATA
        if (c != null) {
            if (c.button != t.estopReleasedValue) f += Fault.ESTOP
            if (c.bumper != 0) f += Fault.BUMPER
            if (c.cliff != 0) f += Fault.CLIFF
        }
        if (motion.moving) f += Fault.MOVING
        if (lastMissposeAt.let { it != null && now - it < t.lostPositionLatchMs }) f += Fault.LOST_POSITION
        if (checkSensors?.any { it == 0 } == true) f += Fault.SENSOR_FAULT
        if (lamp.session != null) when (sensor.mode) {
            SensorTracker.Mode.OFF -> f += Fault.SENSOR_OFF
            SensorTracker.Mode.NO_ANSWER -> f += Fault.SENSOR_NO_ANSWER
            else -> {}
        }
        if (sensor.person(now)) f += Fault.PERSON
        return f
    }

    /** R8: the sensor goes on with the countdown, not with the lamps. */
    fun requestLamp(lampMs: Long, countdownMs: Long, source: Source, controller: String?, requestId: String, now: Long): Decision {
        lastNow = now
        val blockers = faults(now).filter { it != Fault.SENSOR_OFF && it != Fault.SENSOR_NO_ANSWER }
        val d = lamp.requestOn(lampMs, countdownMs, source, controller, requestId, blockers, now)
        if (d.accepted && lamp.session?.requestId == requestId) armSensor(now)
        return d
    }

    fun stop(reason: String, now: Long) {
        lastNow = now
        val wasRunning = lamp.session != null
        lamp.stop(reason, now)
        if (wasRunning) afterRun()
    }

    fun renewLease(controller: String, now: Long) = lamp.renewLease(controller, now)

    /** Engineering screen: switch the sensor on or off without a run. */
    fun setSensorManual(on: Boolean, now: Long) {
        lastNow = now
        sensorManual = on
        if (on) armSensor(now) else if (lamp.session == null) disarmSensor()
    }

    private fun armSensor(now: Long) {
        if (sensor.mode == SensorTracker.Mode.ON || sensor.mode == SensorTracker.Mode.ARMING) return
        sensor.armed(now)
        out.send(Cmd.IO_HUMAN_SENSOR)
    }

    private fun disarmSensor() {
        out.send(Cmd.IO_CLOSE_ALL)
        sensor.disarmed()
    }

    private fun afterRun() {
        if (!sensorManual) disarmSensor()
    }

    fun logLines(): List<LogLine> = log.toList()

    private fun addLog(now: Long, isOut: Boolean, text: String, kind: String) {
        log.addLast(LogLine(now, isOut, text, kind))
        while (log.size > 400) log.removeFirst()
    }

    fun snapshot(now: Long, wallMs: Long): AgentState {
        val c = core
        return AgentState(
            wallMs = wallMs,
            lamp = lamp.state,
            lampLeftMs = lamp.remainingMs(now),
            countdownLeftMs = (lamp.state as? LampState.Countdown)?.let { (it.endsAt - now).coerceAtLeast(0) },
            lastOffReason = lamp.lastOffReason,
            lastOffKind = lamp.lastOffKind,
            runEndedAgoMs = lamp.lastRunEndedAt?.let { now - it },
            controller = lamp.session?.controller,
            lampsUnlocked = lampsUnlocked,
            sensorMode = sensor.mode,
            sensorMask = sensor.mask,
            person = sensor.person(now),
            lastMovementAgoMs = sensor.lastMovementAt?.let { now - it },
            bitAgoMs = sensor.bitLastSeen.mapValues { now - it.value },
            battery = c?.battery,
            charging = c?.let { it.charger in t.chargingValues },
            estop = c?.let { it.button != t.estopReleasedValue },
            moving = motion.moving,
            serialOk = Fault.SERIAL_DOWN !in faults(now),
            framesGood = decoder.good,
            framesBad = decoder.badChecksum,
            junkBytes = decoder.junkBytes,
            rosHostname = rosHostname,
            faults = faults(now).map { it.name },
            rates = rates.rates(now),
        )
    }

    companion object {
        private val IPV4 = Regex("""\b(\d{1,3}\.){3}\d{1,3}\b""")

        /** Steady streams: counted, not logged. Same list as phase0_tools/report.py. */
        val ROUTINE = setOf(
            "nav:pose", "nav:time_pose", "imu_angle", "laser_tag_pose", "fitness_score",
            "wheel_status", "current_info", "battery_info", "check_sensors", "core_data", "base_data",
        )
    }
}

data class AgentState(
    val wallMs: Long,
    val lamp: LampState,
    val lampLeftMs: Long?,
    val countdownLeftMs: Long?,
    val lastOffReason: String?,
    val lastOffKind: OffKind? = null,
    val runEndedAgoMs: Long? = null,
    val controller: String?,
    val lampsUnlocked: Boolean,
    val sensorMode: SensorTracker.Mode,
    val sensorMask: Int,
    val person: Boolean,
    val lastMovementAgoMs: Long?,
    val bitAgoMs: Map<Int, Long>,
    val battery: Int?,
    val charging: Boolean?,
    val estop: Boolean?,
    val moving: Boolean,
    val serialOk: Boolean,
    val framesGood: Long,
    val framesBad: Long,
    val junkBytes: Long,
    val rosHostname: String?,
    val faults: List<String>,
    val rates: Map<String, Double>,
) {
    val lampWord: String get() = when (lamp) {
        LampState.Off -> "off"
        is LampState.Countdown -> "countdown"
        is LampState.On -> "on"
        is LampState.PersonWait -> "paused_person"
    }

    /** The section 6 live-state shape. `confirmed` stays false until a lamp read-back exists. */
    fun toJson(): String = Json.obj(
        "api" to 1,
        "t" to wallMs,
        "lamp" to Json.Raw(Json.obj(
            "state" to lampWord, "leftMs" to lampLeftMs, "countdownMs" to countdownLeftMs, "confirmed" to false,
            "lastOffReason" to lastOffReason, "unlocked" to lampsUnlocked,
        )),
        "sensor" to Json.Raw(Json.obj(
            "mode" to sensorMode.name.lowercase(), "person" to person, "mask" to sensorMask,
            "lastSeenAgoMs" to lastMovementAgoMs, "healthy" to (sensorMode != SensorTracker.Mode.NO_ANSWER),
        )),
        "robot" to Json.Raw(Json.obj(
            "estop" to estop, "moving" to moving, "battery" to battery, "charging" to charging,
        )),
        "ros" to Json.Raw(Json.obj("serial" to serialOk, "hostname" to rosHostname)),
        "controller" to controller,
        "faults" to Json.Raw(Json.arr(faults)),
    )
}
