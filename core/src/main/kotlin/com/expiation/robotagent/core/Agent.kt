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
    private val wire: Wire,
    /** Legacy simulation/JSON compatibility flag; the Android app always enables UV commands. */
    val lampsUnlocked: Boolean = true,
    /** R14: the charge trip moves the robot, so it has its own development lock file. */
    var chargeUnlocked: Boolean = false,
    private val settingsStore: SettingsStore = MemorySettingsStore(),
    /** Phase 2: routines drive the robot; on by default in the app, off with `files/tasks_locked`. */
    var tasksUnlocked: Boolean = false,
    taskStore: TaskStore = MemoryTaskStore(),
    /** ms since 1970, for reports. */
    private val wall: () -> Long = { System.currentTimeMillis() },
) {
    private val log = ArrayDeque<LogLine>()
    private var cachedLog: List<LogLine>? = null

    /** A wire whose commands that move the robot go only while [unlocked]. Each mover has its own lock. */
    private fun guarded(lock: String, unlocked: () -> Boolean) = Wire { cmd ->
        check(!Cmd.forbidden(cmd.text))
        if (cmd.moves && !unlocked()) {
            addLog(lastNow, true, "NOT SENT ($lock locked): ${cmd.shown}", "refused")
            return@Wire
        }
        wire.send(cmd)
        addLog(lastNow, true, Messages.mask(cmd.shown), "sent") // never cmd.text: it may hold a Wi-Fi password
    }
    private val out = guarded("charge") { chargeUnlocked }
    private val taskOut = guarded("routines") { tasksUnlocked }

    val decoder = FrameDecoder()
    val sensor = SensorTracker(t)
    val motion = MotionTracker(t)
    val lamp = LampController(t, out)
    val rates = RateMeter()
    val charge = ChargeController(t, out) { now -> lampsOff("Going to charge", now) }
    val wifi = WifiSetup(t, out)
    var settings: Settings = settingsStore.load(t); private set
    val task = TaskEngine(t, taskOut, taskStore, object : TaskHost {
        override val lamp get() = this@Agent.lamp
        override val charge get() = this@Agent.charge
        override val tasksUnlocked get() = this@Agent.tasksUnlocked
        override fun lampOn(forMs: Long, countdownMs: Long, controller: String, requestId: String, now: Long) =
            requestLamp(forMs, countdownMs, Source.TASK, controller, requestId, now)
        override fun lampsOff(reason: String, now: Long, kind: OffKind) = this@Agent.lampsOff(reason, now, kind)
        override fun goCharge(why: String, point: String?, now: Long) = charge.request(why, point, now)
    })
    /** Any call from a phone or the laptop (R27: "no phone"). */
    var lastPhoneAt: Long? = null; private set

    var lastFrameAt: Long? = null; private set
    var lastBoardAt: Long? = null; private set
    var core: Msg.Core? = null; private set
    var coreAt: Long? = null; private set
    var checkSensors: List<Int>? = null; private set
    var lastMissposeAt: Long? = null; private set
    var powerOffAt: Long? = null; private set
    var rosHostname: String? = null; private set
    var rosIp: String? = null; private set
    /** The navigation trip under way, from `nav_result`, for the screen ([TripTracker]). */
    val trip = TripTracker()
    private var startedAt: Long? = null
    private var hostnameAskedAt: Long? = null
    private var navCancelOwed = false
    private var voiceTestOwed = false
    /** The navigation computer's network name, from `ip:<ssid>:<address>`. Never logged. */
    var rosSsid: String? = null; private set
    var lastPose: Pair<Double, Double>? = null; private set
    /** E10: the head unit's own Wi-Fi, from the app ([onHeadWifi]). */
    var headWifi: HeadWifi = HeadWifi(); private set
    private var sensorManual = false
    private val lastValue = HashMap<String, String>()
    private var lastNow = 0L

    /** On every opening of the port, including a reopen after a serial failure. */
    fun start(now: Long) {
        lastNow = now
        startedAt = now
        if (lastPhoneAt == null) lastPhoneAt = now
        if (task.run != null) task.end("The serial line was reopened", robotNow(now))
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
            is Msg.Pose -> { motion.onPose(msg, now); lastPose = msg.x to msg.y }
            is Msg.Core -> {
                val pressed = msg.button != t.estopReleasedValue
                // The navigation computer only pauses a trip on the e-stop and carries on when it's
                // released (2026-11-09: the robot drove on 0.5 s after release). Cancel it, whoever
                // sent it: serial here, and the web API through [takeNavCancel].
                if (pressed && core?.let { it.button == t.estopReleasedValue } == true) {
                    trip.onEstopPressed(now)
                    out.send(Cmd.NAV_CANCEL)
                    navCancelOwed = true
                }
                core = msg; coreAt = now
            }
            is Msg.Sensor -> sensor.onMask(msg.mask, now)
            Msg.BoardAlive -> lastBoardAt = now
            is Msg.CheckSensors -> checkSensors = msg.values
            Msg.Misspose -> lastMissposeAt = now
            is Msg.NavResult -> { trip.onNavResult(msg, now); task.onNavResult(msg, now); charge.onNavResult(msg, now) }
            Msg.PowerOff -> {
                powerOffAt = now
                lamp.stop("Power button pressed", now, OffKind.FAULT)
            }
            is Msg.Other -> when {
                text.startsWith("hostname:") -> rosHostname = text.substringAfter(':').trim()
                text.startsWith("ip") -> {
                    IPV4.find(text)?.let { rosIp = it.value }
                    WifiSetup.parseIp(text)?.first?.let { rosSsid = it }
                }
            }
            else -> {}
        }
        wifi.onText(text, now)
        // Log what's worth reading: events, sensor frames, and steady streams only when they change.
        val worth = when (msg) {
            is Msg.Sensor, is Msg.Base -> true
            is Msg.Core, is Msg.CheckSensors -> lastValue.put(kind, text) != text
            else -> kind !in ROUTINE
        }
        if (worth) addLog(now, false, Messages.mask(text), kind)
    }

    private var localMapUntil=0L

    /** Brief reservation around the navigation computer's asynchronous map change. */
    fun beginLocalMapChange(now:Long):List<String> {
        val reasons=localIdleProblems(now)
        if(reasons.isEmpty()) localMapUntil=now+15_000
        return reasons
    }
    fun finishLocalMapChange(confirmed:Boolean, invalidatePoints:Boolean = true) {
        if(confirmed) {localMapUntil=0;if(invalidatePoints) task.setPoints(emptyList(),null,true)}
    }
    private fun localIdleProblems(now:Long):List<String> = when {
        lamp.session!=null -> listOf("End the UV run before using this action.")
        lamp.offPending -> listOf("Wait for the lamps to finish switching off.")
        task.holdsRobot -> listOf("End the current routine first.")
        charge.active -> listOf("The robot is already going to charge.")
        motion.moving -> listOf("Wait until the robot is still.")
        // The screen's own map page may change maps; nothing else may while it drives.
        else -> faults(now).filter {it in TRAVEL_BLOCKERS && it!=Fault.SCREEN_DRIVE}.map {it.text}
    }

    private var screenDriveUntil=0L
    /** The robot screen's map page holds the robot (see [screenDrive]). */
    fun screenDriving(now:Long):Boolean = now<screenDriveUntil

    /**
     * The robot screen's map page: call it at least every second while the page is open, and on
     * every speed command. It holds the robot for the page for [Tuning.screenDriveLeaseMs]
     * (lamps, routines and charge trips are refused meanwhile, [Fault.SCREEN_DRIVE]) and answers
     * why driving by hand must not happen right now: empty means the arrows may move the robot.
     * [leavingCharger]: the page is pulling the robot off its charger, so being docked is fine.
     * The lease is only taken while nothing else holds the robot.
     */
    fun screenDrive(now:Long, leavingCharger:Boolean=false):List<String> {
        lastNow=now
        val held=when {
            lamp.session!=null -> "UV is on. End the run first."
            lamp.offPending -> "Wait for the lamps to switch off."
            task.holdsRobot -> "A routine is running. End it first."
            charge.active -> "The robot is going to charge."
            trip.goal!=null && !screenDriving(now) -> "The robot is on a trip. Wait for it to finish."
            else -> null
        }
        if(held!=null) {screenDriveUntil=0;return listOf(held)}
        screenDriveUntil=now+t.screenDriveLeaseMs
        val c=core.takeIf {coreAt.let {at->at!=null && now-at<=t.coreStaleMs}}
        val problems=ArrayList<String>()
        faults(now).filter {it in SCREEN_DRIVE_BLOCKERS}.mapTo(problems) {when(it) {
            Fault.ESTOP -> "Release the emergency stop."
            Fault.PERSON -> "Someone moved nearby. Wait until it is clear."
            Fault.MAP_CHANGING -> "Wait for the map to finish changing."
            else -> "${it.text}."
        }}
        if(c==null && problems.isEmpty()) problems+="No status from the robot's base."
        if(!leavingCharger && c?.charger?.let {it in t.chargingValues}==true) problems+="On the charger."
        return problems
    }
    /** The page closed: the robot is free again at once. */
    fun endScreenDrive() {screenDriveUntil=0}
    fun requestLocalCharge(now:Long):List<String> {
        if(!chargeUnlocked) return listOf("Return to charger is not enabled on this robot.")
        if(core?.charger?.let {it in t.chargingValues}==true) return listOf("The robot is already charging.")
        val reasons=localIdleProblems(now)
        if(reasons.isEmpty()) charge.request("Requested on robot",null,now)
        return reasons
    }
    /**
     * A routine started on the robot's own screen: one saved on the robot, or with [phone] (a
     * [PhoneRoutines] key) one on that connected phone. Either runs the same way, for the robot.
     */
    fun startLocalRoutine(id:String,points:List<TaskPoint>,pile:String?,requestId:String,now:Long,phone:String?=null):Decision {
        val errors=localIdleProblems(now)
        if(errors.isNotEmpty()) return Decision(false,errors,requestId)
        val chosen=if(phone==null) task.routines.firstOrNull {it.id==id} ?: return Decision(false,listOf("This routine is no longer saved on the robot."),requestId)
            else task.phones.find(id,phone) ?: return Decision(false,listOf("This routine is no longer on the phone. It may have disconnected: refresh the list."),requestId)
        task.setPoints(points,pile,true)
        return task.start(chosen,LOCAL_CONTROLLER,requestId,robotNow(now))
    }

    fun tick(now: Long) {
        lastNow = now
        // Locally started routines belong to the running agent, rather than an absent phone.
        if(task.run!=null && task.controller==LOCAL_CONTROLLER) renewLease(LOCAL_CONTROLLER,now)
        sensor.tick(now)
        val wasRunning = lamp.session != null
        lamp.tick(now, faults(now), sensor.clearForMs(now))
        if (wasRunning && lamp.session == null) afterRun()
        task.tick(robotNow(now))
        task.phones.dropQuiet(now)
        val c = core.takeIf { coreAt.let { at -> at != null && now - at <= t.coreStaleMs } }
        val charging = c?.let { it.charger in t.chargingValues }
        trip.tick(now, charging)
        charge.tick(now, c?.battery, charging, idle = lamp.session == null && !task.holdsRobot, moving = motion.moving,
            blockers = faults(now).filter { it in TRAVEL_BLOCKERS }, unlocked = chargeUnlocked, settings = settings, pose = freshPose(now))
        wifi.tick(now)
    }

    // R27 (no phone for 60 s: go to charge) and R25's "wait for a phone" were removed 2026-11-10 by the
    // user: the phone adds to the robot, it doesn't run it. The robot works the same with no phone.

    /**
     * Every call on the phone link. [controller]: a phone that said who it is (R25: it's back).
     * [caller]: which phone ([PhoneRoutines.keyOf]), so its routines stay on the screen.
     */
    fun phoneSeen(now: Long, controller: String? = null, caller: String? = null) {
        lastPhoneAt = now
        task.phones.seen(caller, now)
        if (controller != null) task.phoneBack()
    }

    /** The robot as the task engine sees it this tick. */
    fun robotNow(now: Long): RobotNow {
        val c = core.takeIf { coreAt.let { at -> at != null && now - at <= t.coreStaleMs } }
        return RobotNow(now, wall(), faults(now), motion.moving, c?.battery, c?.let { it.charger in t.chargingValues }, freshPose(now),
            maxOf(settings.lowBattery, t.lowBatteryFloor))
    }

    /** E3: a `nav:pose` within [Tuning.poseStaleMs]. Without one, [MotionTracker.moving] is only the last answer. */
    fun poseFresh(now: Long): Boolean = motion.lastPoseAt.let { it != null && now - it <= t.poseStaleMs }

    /** The last pose, if recent: what a trip or the pile check may use. */
    fun freshPose(now: Long): Pair<Double, Double>? = lastPose.takeIf { poseFresh(now) }

    /** Everything that stops or refuses lamps right now. */
    fun faults(now: Long): List<Fault> {
        val f = ArrayList<Fault>()
        if(now<localMapUntil) f+=Fault.MAP_CHANGING
        if(now<screenDriveUntil) f+=Fault.SCREEN_DRIVE
        if (!lampsUnlocked) f += Fault.LOCKED
        if (lastFrameAt.let { it == null || now - it > t.serialSilentMs }) f += Fault.SERIAL_DOWN
        if (lastBoardAt.let { it == null || now - it > t.boardSilentMs }) f += Fault.BOARD_SILENT
        val c = core
        if (c == null || coreAt.let { it == null || now - it > t.coreStaleMs }) f += Fault.NO_CORE_DATA
        if (!poseFresh(now)) f += Fault.NO_POSE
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
        if (personNow(now)) f += Fault.PERSON
        if (charge.active) f += Fault.CHARGE_TRIP
        return f
    }

    /**
     * E9: "someone moved", as the lamp rule used it. The sensor holds its flag for
     * [Tuning.sensorHoldMs] after the last movement, longer than [Tuning.countdownQuietMs], so
     * once the lamps light after a quiet countdown its flag is still up for a few seconds. That
     * movement was already waited out: with the lamps on, only movement since they lit counts,
     * which is exactly what pauses them (R9). The PERSON fault, the state's `person`, the screen
     * and the voice all read this one answer.
     */
    fun personNow(now: Long): Boolean {
        if (!sensor.person(now)) return false
        val on = lamp.state as? LampState.On ?: return true
        val clear = sensor.clearForMs(now) ?: return true
        return clear < now - on.since
    }

    /** R8: the sensor goes on with the countdown, not with the lamps. */
    fun requestLamp(lampMs: Long, countdownMs: Long, source: Source, controller: String?, requestId: String, now: Long): Decision {
        lastNow = now
        // A routine's runs are its own (R25: and nothing new while its phone is away).
        if (source != Source.TASK) {
            if (task.holdsRobot) return Decision(false, listOf("A routine is running"), requestId)
        }
        val blockers = faults(now).filter { it != Fault.SENSOR_OFF && it != Fault.SENSOR_NO_ANSWER }
        val d = lamp.requestOn(lampMs, countdownMs, source, controller, requestId, blockers, now)
        if (d.accepted && lamp.session?.requestId == requestId) { armSensor(now); trip.dismiss() }
        return d
    }

    /**
     * STOP: a routine ended, lamps off, and a charge trip (or its warning) called off. [fromPhone]:
     * a phone's STOP, which cancels the trip itself: the screen shows TRIP STOPPED for it (not for a
     * routine's trip: the routine has ended).
     */
    fun stop(reason: String, now: Long, fromPhone: Boolean = false) {
        lastNow = now
        wire.stopped() // E4: first, so nothing queued before the STOP goes out after it
        val routine = task.holdsRobot
        task.end(reason, robotNow(now))
        lampsOff(reason, now)
        charge.userStop(now)
        // Phones send STOP when they see the e-stop pressed: while it's down, the stop stays the e-stop's.
        val estopDown = core?.let { it.button != t.estopReleasedValue } == true
        if (fromPhone && !routine && !estopDown) trip.onPhoneStop(now)
    }

    private fun lampsOff(reason: String, now: Long, kind: OffKind = OffKind.STOPPED) {
        lastNow = now
        val wasRunning = lamp.session != null
        lamp.stop(reason, now, kind)
        if (wasRunning) afterRun()
    }

    /**
     * `POST /v1/settings`. Any refused field: nothing changes. Otherwise kept on the robot. Returns the
     * refusals. R25: while a routine runs, only the phone holding its lease may change them.
     */
    fun updateSettings(lowBattery: String?, chargePoint: String?, controller: String? = null, voiceVolume: String? = null): List<String> {
        if (task.run != null && (controller == null || controller != task.controller || task.awaySince != null))
            return listOf("A routine is running: only the phone running it can change settings")
        val (s, errors) = settings.with(t, lowBattery, chargePoint, voiceVolume)
        if (errors.isEmpty() && s != settings) { settings = s; settingsStore.save(s) }
        return errors
    }

    /**
     * `POST /v1/voice/test`: the phone asks the robot to say its test line, to judge
     * [Settings.voiceVolume] by ear. Refused while lamps or a routine run, so a test line can never
     * cut off a real warning. Returns the refusals; the speaking is the app's, via [takeVoiceTest].
     */
    fun askVoiceTest(): List<String> {
        if (lamp.session != null) return listOf("Not while the lamps are running")
        if (task.run != null) return listOf("Not while a routine is running")
        voiceTestOwed = true
        return emptyList()
    }

    /** True once per [askVoiceTest]. */
    fun takeVoiceTest(): Boolean = voiceTestOwed.also { voiceTestOwed = false }

    /** A Phase 1 lamp run's lease, or a routine's (R26: a phone coming back takes it again). */
    fun renewLease(controller: String, now: Long): Boolean {
        val l = lamp.renewLease(controller, now)
        val r = task.renew(controller, now)
        return l || r
    }

    /** E10: the app's latest WifiManager reading. */
    fun onHeadWifi(w: HeadWifi) { headWifi = w }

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

    fun logLines(): List<LogLine> = cachedLog ?: log.toList().also { cachedLog = it }

    private fun addLog(now: Long, isOut: Boolean, text: String, kind: String) {
        cachedLog = null
        log.addLast(LogLine(now, isOut, text, kind))
        while (log.size > 400) log.removeFirst()
    }

    /**
     * [caller]: the phone reading it ([PhoneRoutines.keyOf]), for `routines.rev` (its own list's)
     * and `mine`. Null (the robot's screen, the stream): the newest phone's.
     */
    fun snapshot(now: Long, wallMs: Long, caller: String? = null): AgentState {
        val c = core
        val currentFaults = faults(now)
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
            person = personNow(now),
            lastMovementAgoMs = sensor.lastMovementAt?.let { now - it },
            bitAgoMs = sensor.bitLastSeen.mapValues { now - it.value },
            battery = c?.battery,
            charging = c?.let { it.charger in t.chargingValues },
            estop = c?.let { it.button != t.estopReleasedValue },
            moving = motion.moving,
            serialOk = Fault.SERIAL_DOWN !in currentFaults,
            framesGood = decoder.good,
            framesBad = decoder.badChecksum,
            junkBytes = decoder.junkBytes,
            rosHostname = rosHostname,
            faults = currentFaults.map { it.name },
            rates = rates.rates(now),
            charge = charge.word,
            chargeReason = charge.reason,
            chargeLastResult = charge.lastResult,
            chargeWarningLeftMs = (charge.state as? ChargeController.State.Warning)?.let { (it.endsAt - now).coerceAtLeast(0) },
            chargeUnlocked = chargeUnlocked,
            lowBattery = maxOf(settings.lowBattery, t.lowBatteryFloor),
            voiceVolume = settings.voiceVolume,
            voiceVolumeFloor = t.voiceVolumeFloor,
            wifiSetup = wifi.fields(),
            headWifi = headWifi,
            headWifiWeak = headWifi.weak(t),
            taskJson = task.runJson(now),
            reportJson = task.lastReport?.let { TaskReport.toJson(it) },
            tasksUnlocked = tasksUnlocked,
            phoneAwayCarriesOn = t.phoneAwayCarriesOn,
            routinesCount = task.routines.size,
            routinesRev = if (caller != null) task.phones.of(caller)?.rev else task.phones.lists.firstOrNull()?.rev,
            phoneRoutines = task.phones.lists.map { PhoneRoutinesState(it.name, it.label, it.routines.size, it.rev, it.key == caller, now - it.seenAt) },
            deletedRoutineIds = task.deletedRoutineIds.toList(),
            taskLine = task.screenLine(),
            phoneAway = task.awaySince != null,
            tripGoal = trip.goal,
            toCharger = trip.toCharger,
            stoppedTrip = trip.stopped.takeIf { !task.holdsRobot && lamp.session == null },
            stoppedByPhone = trip.stoppedBy == TripTracker.Cause.PHONE,
            chargeWhy = when (val trip = charge.state) {
                is ChargeController.State.Warning -> trip.why
                is ChargeController.State.Going -> trip.why
                else -> null
            },
        )
    }

    /**
     * The navigation computer's address to ask for its hostname over HTTP (`/reeman/hostname`),
     * or null if there's no need. On our robot the board never answered `hostname:get` (2026-11-09:
     * `ip:request` answered, `hostname:get` didn't), and without the name the phone can't match the
     * agent to the robot. Asks once the serial line has had [HOSTNAME_SERIAL_WAIT_MS], then every
     * [HOSTNAME_RETRY_MS] until a name comes. Answer with [onHostnameHttp].
     */
    fun hostnameToFetch(now: Long): String? {
        if (rosHostname != null) return null
        val ip = rosIp ?: return null
        val since = startedAt ?: return null
        if (now - since < HOSTNAME_SERIAL_WAIT_MS) return null
        hostnameAskedAt?.let { if (now - it < HOSTNAME_RETRY_MS) return null }
        hostnameAskedAt = now
        return ip
    }

    /**
     * Resume on the robot's "trip stopped" screen: drive on to where the e-stop stopped it, with the
     * same checks as the menu's actions. A trip to the charger is the agent's own charge trip (it
     * docks; charge lock); any other point is `nav_point` again (routines lock). Empty = it went.
     */
    fun resumeStoppedTrip(now: Long): List<String> {
        val goal = trip.stopped ?: return listOf("There is no stopped trip to resume.")
        if (TripTracker.isCharger(goal)) {
            val reasons = requestLocalCharge(now)
            if (reasons.isEmpty()) trip.dismiss()
            return reasons
        }
        if (!tasksUnlocked) return listOf("Driving from the robot is not enabled on this robot.")
        if (!NavToPoint.validPoint(goal)) return listOf("This point can't be sent from the robot.")
        val reasons = localIdleProblems(now)
        if (reasons.isNotEmpty()) return reasons
        taskOut.send(NavToPoint(goal))
        trip.dismiss()
        return emptyList()
    }

    /** Cancel on the robot's "trip stopped" screen: cancels the trip again, both ways (it was already cancelled on the press), and clears the screen. */
    fun cancelStoppedTrip() {
        if (trip.stopped == null) return
        out.send(Cmd.NAV_CANCEL)
        navCancelOwed = true
        trip.dismiss()
    }

    /**
     * A phone's Cancel (`POST /v1/trip/cancel`): calls off the trip under way whoever started it
     * (the robot's screen, Resume, another phone, the agent's own charge trip or its warning), or
     * answers TRIP STOPPED. A routine's trip is the routine's: end the routine. Empty = done.
     */
    fun cancelTrip(now: Long): List<String> {
        lastNow = now
        if (task.holdsRobot) return listOf("A routine is driving the robot: end the routine instead.")
        val navigating = trip.goal != null || trip.toCharger || trip.stopped != null
        if (!charge.active && !navigating) return listOf("The robot has no trip to cancel.")
        if (charge.active) charge.userStop(now, "Cancelled from a phone")
        if (navigating) {
            out.send(Cmd.NAV_CANCEL)
            if (trip.toCharger) out.send(Cmd.DOCK_STOP) // docking at the charger's approach point
            navCancelOwed = true
        }
        trip.dismiss()
        return emptyList()
    }

    /**
     * Once per e-stop press (or Cancel on TRIP STOPPED): the navigation computer's address, for
     * `POST /cmd/cancel_goal` (the call the phone's STOP uses, TESTED), as well as the serial
     * `nav_cancel` ([CODE]) already sent. Null if nothing is owed or the address isn't known yet.
     */
    fun takeNavCancel(): String? {
        if (!navCancelOwed) return null
        val ip = rosIp ?: return null
        navCancelOwed = false
        return ip
    }

    /** The body `/reeman/hostname` sent back, or null if the call failed. A serial answer wins. */
    fun onHostnameHttp(body: String?) {
        if (rosHostname == null) parseHostname(body)?.let { rosHostname = it }
    }

    companion object {
        const val WAIT_FOR_PHONE = "Waiting for a phone: the last routine ran without one"
        const val HOSTNAME_SERIAL_WAIT_MS = 3_000L
        const val HOSTNAME_RETRY_MS = 5_000L
        private val IPV4 = Regex("""\b(\d{1,3}\.){3}\d{1,3}\b""")
        private val HOSTNAME = Regex("""[A-Za-z0-9][A-Za-z0-9._-]{0,62}""")

        /** `{"hostname":"wbot11u-251022-003-007"}` → the name, or null for anything that isn't a plain hostname. */
        fun parseHostname(body: String?): String? =
            ((Json.parseOrNull(body) as? Map<*, *>)?.get("hostname") as? String)?.trim()?.takeIf { HOSTNAME.matches(it) }

        /** Faults that make a charge trip unsafe or blind. MOVING isn't one: the trip itself moves. */
        const val LOCAL_CONTROLLER="robot-screen"
        val TRAVEL_BLOCKERS = setOf(Fault.MAP_CHANGING, Fault.ESTOP, Fault.BUMPER, Fault.CLIFF, Fault.SERIAL_DOWN, Fault.NO_CORE_DATA,
            Fault.NO_POSE, Fault.LOST_POSITION, Fault.SENSOR_FAULT, Fault.SCREEN_DRIVE)

        /**
         * What stops the robot screen's arrows. Not MOVING (a held arrow moves it), and not
         * LOST_POSITION or NO_POSE: driving by hand is how a lost robot is brought back.
         */
        val SCREEN_DRIVE_BLOCKERS = setOf(Fault.ESTOP, Fault.BUMPER, Fault.CLIFF, Fault.SERIAL_DOWN, Fault.NO_CORE_DATA,
            Fault.PERSON, Fault.MAP_CHANGING, Fault.SENSOR_FAULT)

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
    /** R14, see [ChargeController.word]. */
    val charge: String = "ok",
    val chargeReason: String? = null,
    val chargeLastResult: String? = null,
    val chargeWarningLeftMs: Long? = null,
    val chargeUnlocked: Boolean = false,
    val lowBattery: Int? = null,
    /** R13: [Settings.voiceVolume]. */
    val voiceVolume: Int? = null,
    /** R15, [WifiSetup.fields]: no names, no addresses. */
    val wifiSetup: List<Pair<String, Any?>> = emptyList(),
    /** E10: the head unit's signal and band. No names. */
    val headWifi: HeadWifi = HeadWifi(),
    val headWifiWeak: Boolean = false,
    /** Phase 2: [TaskEngine.runJson], the last [TaskReport], the drive lock, the R28 switch. */
    val taskJson: String? = null,
    val reportJson: String? = null,
    val tasksUnlocked: Boolean = false,
    val phoneAwayCarriesOn: Boolean = false,
    /**
     * How many routines are saved on the robot, and the fingerprint (`rev`) of the list the phone
     * reading the state handed over (null: none here, or it has gone).
     */
    val routinesCount: Int = 0,
    val routinesRev: String? = null,
    val deletedRoutineIds: List<String> = emptyList(),
    /** The connected phones' routines ([PhoneRoutines]), newest first: not saved on the robot. */
    val phoneRoutines: List<PhoneRoutinesState> = emptyList(),
    /** For the robot's screen: [TaskEngine.screenLine], and R24's "phone away". */
    val taskLine: String? = null,
    val phoneAway: Boolean = false,
    /** A navigation trip under way (any sender), its goal's name. */
    val tripGoal: String? = null,
    /** On the way to the charger, or docking ([TripTracker.toCharger]). */
    val toCharger: Boolean = false,
    /** The goal of a trip the e-stop (or a phone's STOP, [stoppedByPhone]) ended, until it's cancelled on the screen. */
    val stoppedTrip: String? = null,
    val stoppedByPhone: Boolean = false,
    val chargeWhy: String? = null,
    val voiceVolumeFloor: Int? = null,
) {
    val lampWord: String get() = when (lamp) {
        LampState.Off -> "off"
        is LampState.Countdown -> "countdown"
        is LampState.On -> "on"
        is LampState.PersonWait -> "paused_person"
    }

    /** The section 6 live-state shape. `confirmed` stays false until a lamp read-back exists. */
    /**
     * What the robot's screen can show, with times in whole seconds and counters left out: two states
     * with the same key draw the same. The app publishes a new state when this changes, or once a
     * second, rather than every 100 ms tick (the screen used to redraw 10 times a second).
     */
    fun screenKey(): AgentState = copy(
        wallMs = 0, rates = emptyMap(), framesGood = 0, framesBad = 0, junkBytes = 0,
        lampLeftMs = lampLeftMs?.let { (it + 999) / 1000 }, countdownLeftMs = countdownLeftMs?.let { (it + 999) / 1000 },
        runEndedAgoMs = runEndedAgoMs?.let { it / 1000 }, lastMovementAgoMs = lastMovementAgoMs?.let { it / 1000 },
        bitAgoMs = bitAgoMs.mapValues { it.value / 1000 }, chargeWarningLeftMs = chargeWarningLeftMs?.let { (it + 999) / 1000 },
    )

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
        // Added by brief C. Everything above is the contract and stays as it is.
        "charge" to Json.Raw(Json.obj(
            "state" to charge, "reason" to chargeReason, "lastResult" to chargeLastResult,
            "warningMs" to chargeWarningLeftMs, "lowBattery" to lowBattery, "unlocked" to chargeUnlocked,
        )),
        // Brief C's setup fields, then E10's head-unit signal: {state, headOk, navOk, sameNetwork, rssi, mhz, weak}.
        "wifi" to Json.Raw(Json.obj(*(wifiSetup + listOf(
            "rssi" to headWifi.rssi, "mhz" to headWifi.mhz, "weak" to headWifiWeak)).toTypedArray())),
        "voice" to Json.Raw(Json.obj("volume" to voiceVolume, "floor" to voiceVolumeFloor)),
        // Added for Phase 2. Null when no routine runs / none has ended.
        "task" to taskJson?.let { Json.Raw(it) },
        "lastReport" to reportJson?.let { Json.Raw(it) },
        "routines" to Json.Raw(Json.obj("unlocked" to tasksUnlocked, "phoneAwayCarriesOn" to phoneAwayCarriesOn,
            "count" to routinesCount, "rev" to routinesRev, "deletedIds" to deletedRoutineIds,
            // Added 2026-11-10: two lists. `saved` is `count` again, by name; `phones` the connected phones' (GET /v1/routines has them whole).
            "saved" to routinesCount,
            "phones" to Json.Raw(phoneRoutines.joinToString(",", "[", "]") { it.toJson() }))),
        // Added 2026-11-10: the trip under way, from nav_result, whoever sent it.
        "trip" to Json.Raw(Json.obj("goal" to tripGoal, "toCharger" to toCharger, "stoppedByEstop" to stoppedTrip.takeIf { !stoppedByPhone },
            "stoppedByPhone" to stoppedTrip.takeIf { stoppedByPhone })),
    )
}

/** One connected phone's routine list in the state: [mine] for the phone reading it; [agoMs] since its last call. */
data class PhoneRoutinesState(val name: String?, val label: String, val count: Int, val rev: String?, val mine: Boolean, val agoMs: Long) {
    fun toJson(): String = Json.obj("name" to name, "label" to label, "count" to count, "rev" to rev, "mine" to mine, "agoMs" to agoMs)
}
