package com.expiation.robotagent.core

import java.io.File

/**
 * What the phone may change on the robot (`POST /v1/settings`). [voiceVolume] is the spoken
 * warnings' loudness, in percent of the speech stream's range, never under
 * [Tuning.voiceVolumeFloor]: the phone can make them quieter, never silent. Later: which voice.
 */
data class Settings(val lowBattery: Int, val chargePoint: String, val voiceVolume: Int = DEFAULT_VOICE_VOLUME) {
    /** The new settings and the reasons any field was refused. Unknown fields are ignored. */
    fun with(t: Tuning, lowBattery: String?, chargePoint: String?, voiceVolume: String? = null): Pair<Settings, List<String>> {
        val errors = ArrayList<String>()
        var s = this
        if (lowBattery != null) {
            val n = lowBattery.toDoubleOrNull()?.toInt()
            if (n == null) errors += "lowBattery must be a number"
            else s = s.copy(lowBattery = n.coerceIn(t.lowBatteryFloor, t.lowBatteryMax))
        }
        if (chargePoint != null) {
            if (NavToPoint.validPoint(chargePoint)) s = s.copy(chargePoint = chargePoint)
            else errors += "chargePoint isn't a usable point name"
        }
        if (voiceVolume != null) {
            val n = voiceVolume.toDoubleOrNull()?.toInt()
            if (n == null) errors += "voiceVolume must be a number"
            else s = s.copy(voiceVolume = n.coerceIn(t.voiceVolumeFloor, 100))
        }
        return s to errors
    }

    companion object {
        const val DEFAULT_VOICE_VOLUME = 60
        fun defaults(t: Tuning) = Settings(t.lowBatteryDefault, t.chargePointDefault, t.voiceVolumeDefault)
    }
}

interface SettingsStore {
    fun load(t: Tuning): Settings
    fun save(s: Settings)
}

class MemorySettingsStore(private var s: Settings? = null) : SettingsStore {
    override fun load(t: Tuning) = s ?: Settings.defaults(t)
    override fun save(s: Settings) { this.s = s }
}

/** `key=value` lines in the app's files. A bad or missing file gives the defaults. */
class FileSettingsStore(private val file: File) : SettingsStore {
    override fun load(t: Tuning): Settings {
        val d = Settings.defaults(t)
        val kv = runCatching { file.readLines() }.getOrDefault(emptyList())
            .filter { '=' in it }.associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        return d.with(t, kv["lowBattery"], kv["chargePoint"], kv["voiceVolume"]).first
    }

    override fun save(s: Settings) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText("lowBattery=${s.lowBattery}\nchargePoint=${s.chargePoint}\nvoiceVolume=${s.voiceVolume}\n")
        tmp.renameTo(file)
    }
}

/**
 * R14: idle auto-charge. With no run and nothing moving for [Tuning.chargeIdleMs], and the
 * battery at or under the phone's level (never under [Tuning.lowBatteryFloor]), it warns for
 * [Tuning.chargeWarningMs], switches the lamps off, then drives to the pile and docks.
 *
 * The robot moving away by itself is the surprise to guard against, so: motion during the
 * warning calls it off, STOP calls it off and snoozes it, a failed trip waits before the next,
 * and nothing moves while [unlocked] is false (the charge lock file). The trip is watched by
 * motion and the charger flag only: what `nav_result` says isn't known yet.
 */
class ChargeController(private val t: Tuning, private val wire: Wire, private val lampsOff: (now: Long) -> Unit) {
    sealed interface State {
        /** Nothing to do. */
        data object Ok : State
        /** The battery is low, but the robot can't go yet. */
        data class Needed(val reason: String) : State
        /** The battery is low and auto-charge is locked on this robot. */
        data object Locked : State
        /** [why]: "Battery low", or why it was asked for (see [request]). */
        data class Warning(val endsAt: Long, val why: String = LOW) : State
        data class Going(val since: Long, val dockOnly: Boolean, val movedAt: Long? = null, val why: String = LOW, val point: String? = null) : State
        data class Failed(val reason: String, val at: Long) : State
        data class Snoozed(val until: Long) : State
    }

    var state: State = State.Ok; private set
    /** How the last trip ended, for the phone and the screen. */
    var lastResult: String? = null; private set
    var idleSince: Long? = null; private set
    /** Where the robot last sat charging: close to it, dock without driving. */
    var pilePose: Pair<Double, Double>? = null; private set
    val events = ArrayDeque<LampEvent>()

    /** Asked for whatever the battery says (see [request]): why, and the pile's point if not the settings'. */
    data class Asked(val why: String, val point: String?)
    var asked: Asked? = null; private set

    /**
     * Go to charge once, whatever the battery reads: a routine that ends at the charger, low
     * battery between stops, or R27 (no phone). Same warning, same STOP, same lock as R14, and no
     * idle wait. Cleared once the trip starts, fails or is called off, so it is never retried.
     */
    fun request(why: String, point: String?, now: Long) {
        if (active) return
        asked = Asked(why, point?.takeIf { NavToPoint.validPoint(it) })
        if (state is State.Failed || state is State.Snoozed) state = State.Ok
        event(now, "asked", why)
    }

    /** The trip is under way (or about to be): lamps refused. */
    val active: Boolean get() = state is State.Warning || state is State.Going

    /**
     * [idle]: no lamp run. [blockers]: hard faults that make driving unsafe or blind.
     * [pose] is the latest `nav:pose`, null if none.
     */
    fun tick(
        now: Long, battery: Int?, charging: Boolean?, idle: Boolean, moving: Boolean,
        blockers: List<Fault>, unlocked: Boolean, settings: Settings, pose: Pair<Double, Double>?,
    ) {
        idleSince = if (idle && !moving) idleSince ?: now else null
        if (charging == true) {
            // The charger flag lags the pose (and the phone found it stale), so only a still robot marks the pile.
            if (pose != null && !moving) pilePose = pose
            if (state is State.Going) { lastResult = "Docked and charging"; event(now, "charging", "Docked and charging") }
            asked = null
            if (state !is State.Ok) state = State.Ok
            return
        }
        val low = battery != null && battery <= maxOf(settings.lowBattery, t.lowBatteryFloor)
        when (val st = state) {
            is State.Going -> {
                val stop = blockers.firstOrNull()
                when {
                    !unlocked -> fail("Trip stopped: auto-charge was locked", now)
                    stop != null -> fail("Trip stopped: ${stop.text}", now)
                    now - st.since > t.chargeTripMaxMs -> fail("Didn't reach the charger in ${t.chargeTripMaxMs / 60_000} min", now)
                    moving -> state = st.copy(movedAt = now)
                    st.movedAt == null && now - st.since > t.chargeStartMs ->
                        fail("The robot didn't move. If its screen asked to confirm, it can't dock by itself", now)
                    st.movedAt != null && now - st.movedAt > t.chargeStallMs -> fail("The robot stopped before it was charging", now)
                }
            }
            is State.Warning -> when {
                !unlocked -> state = State.Locked
                !idle -> needed("Waiting for the UV run to end", now)
                moving -> { asked = null; needed("Called off: the robot moved", now) }
                blockers.isNotEmpty() -> needed("Can't go: ${blockers.first().text}", now)
                now >= st.endsAt -> go(now, settings, pose)
            }
            is State.Failed -> if (asked != null || now - st.at >= t.chargeRetryMs) { state = State.Ok; evaluate(now, low, idle, moving, blockers, unlocked) }
            is State.Snoozed -> if (asked != null || now >= st.until) { state = State.Ok; evaluate(now, low, idle, moving, blockers, unlocked) }
            State.Ok, State.Locked, is State.Needed -> evaluate(now, low, idle, moving, blockers, unlocked)
        }
    }

    private fun evaluate(now: Long, low: Boolean, idle: Boolean, moving: Boolean, blockers: List<Fault>, unlocked: Boolean) {
        val since = idleSince
        val ask = asked
        val why = if (low) LOW else ask?.why ?: LOW
        if (!unlocked && ask != null) {
            // Asked for, but this robot may not drive by itself: say so once, and don't keep it for later.
            asked = null
            lastResult = "${ask.why}: auto-charge is locked on this robot"
            event(now, "called off", lastResult!!)
        }
        state = when {
            !low && asked == null -> State.Ok
            !unlocked -> State.Locked
            !idle -> State.Needed("Waiting for the UV run to end")
            moving -> State.Needed("Waiting: the robot is in use")
            blockers.isNotEmpty() -> State.Needed("Can't go: ${blockers.first().text}")
            asked != null || (since != null && now - since >= t.chargeIdleMs) -> {
                event(now, "warning", "$why: going to charge in ${t.chargeWarningMs / 1000} s")
                State.Warning(now + t.chargeWarningMs, why)
            }
            else -> State.Needed("Going to charge once the robot has been idle ${t.chargeIdleMs / 60_000} min")
        }
    }

    private fun needed(reason: String, now: Long) {
        event(now, "called off", reason)
        state = State.Needed(reason)
    }

    private fun go(now: Long, settings: Settings, pose: Pair<Double, Double>?) {
        lampsOff(now) // never move with lamps that might be lit
        val pile = pilePose
        val atPile = pile != null && pose != null && Math.hypot(pile.first - pose.first, pile.second - pose.second) <= t.atPileMetres
        val point = asked?.point ?: settings.chargePoint
        val why = (state as? State.Warning)?.why ?: asked?.why ?: LOW
        asked = null
        val cmd: Out = if (atPile) Cmd.DOCK_START else NavToPoint(point)
        wire.send(cmd)
        state = State.Going(now, dockOnly = atPile, why = why, point = if (atPile) null else point)
        event(now, "going", if (atPile) "Docking where it is (dock:start)" else "Driving to $point")
    }

    private fun fail(reason: String, now: Long) {
        cancelTrip()
        asked = null
        lastResult = reason
        state = State.Failed(reason, now)
        event(now, "failed", reason)
    }

    /** The navigation computer said no to our trip (a point not on the map, say): fail now with its reason, not after [Tuning.chargeStartMs]. */
    fun onNavResult(m: Msg.NavResult, now: Long) {
        val st = state as? State.Going ?: return
        if (st.point == null || m.name.trim() != st.point) return
        when {
            m.refused -> fail("The robot refused the trip to ${st.point} (code ${m.code}). Is it on the map?", now)
            m.failed -> fail("The trip to ${st.point} failed (code ${m.code})", now)
        }
    }

    /** STOP from anywhere (or a phone's Cancel, [why]): a trip or its warning is called off, and none starts for a while. */
    fun userStop(now: Long, why: String = "Called off by STOP") {
        val wasAsked = asked != null
        asked = null
        if (!active) { if (wasAsked) { state = State.Snoozed(now + t.chargeSnoozeMs); event(now, "stopped", why) }; return }
        cancelTrip()
        lastResult = why
        state = State.Snoozed(now + t.chargeSnoozeMs)
        event(now, "stopped", why)
    }

    private fun cancelTrip() {
        if (state !is State.Going) return
        wire.send(Cmd.NAV_CANCEL)
        wire.send(Cmd.DOCK_STOP)
    }

    /** Why the trip was started ("Battery low", or what asked for it), while it waits or goes. */
    val why: String? get() = when (val st = state) {
        is State.Warning -> st.why
        is State.Going -> st.why
        else -> null
    }

    /** For the phone: `ok`, `needed`, `locked`, `warning`, `going`, `failed`, `snoozed`. */
    val word: String get() = when (state) {
        State.Ok -> "ok"
        is State.Needed -> "needed"
        State.Locked -> "locked"
        is State.Warning -> "warning"
        is State.Going -> "going"
        is State.Failed -> "failed"
        is State.Snoozed -> "snoozed"
    }

    /** Fit to show: why the robot is or isn't going to charge. */
    val reason: String? get() = when (val st = state) {
        State.Ok -> null
        is State.Needed -> st.reason
        State.Locked -> (asked?.why ?: LOW) + ": auto-charge is locked on this robot"
        is State.Warning -> "${st.why}: going to charge"
        is State.Going -> "Going to charge"
        is State.Failed -> st.reason
        is State.Snoozed -> "Auto-charge called off by STOP"
    }

    private fun event(now: Long, what: String, detail: String) {
        events.addLast(LampEvent(now, what, detail))
        while (events.size > 100) events.removeFirst()
    }

    companion object {
        const val LOW = "Battery low"
    }
}
