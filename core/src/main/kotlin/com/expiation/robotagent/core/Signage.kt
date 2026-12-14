package com.expiation.robotagent.core

/**
 * What the robot's screen tells people around it (R12). One page at a time, chosen by
 * [Signage.of] in a fixed priority order, so the most dangerous true thing always wins.
 *
 * Levels follow the usual safety-sign signal words: DANGER (will hurt you), WARNING
 * (could hurt you), CAUTION (take care). The screen never says "safe": there is no lamp
 * read-back, and the sensor can't see a person standing still.
 */
enum class Level { CALM, INFO, CAUTION, WARNING, DANGER, STOP }

enum class Page { STARTING, READY, NOT_READY, COUNTDOWN, UV_ON, PAUSED, MOVING, ESTOP, RUN_DONE, UV_OFF, TO_CHARGER, TRIP_STOPPED }

data class Sign(
    val page: Page,
    val level: Level,
    /** DANGER, WARNING, CAUTION, or null for plain status pages. */
    val signalWord: String?,
    val title: String,
    /** A big number: countdown or time left. */
    val big: String? = null,
    val lines: List<String> = emptyList(),
    /** Sensor bits that saw movement recently, for the paused page. */
    val domes: Int = 0,
)

object Signage {
    /** How long the "UV off" page stays after a run ends, before READY. */
    const val AFTER_RUN_MS = 60_000L

    /** `charge.state` words that show the charging screen: the wait before it sets off, and the trip. */
    val CHARGE_TRIP = setOf("warning", "going")

    fun of(s: AgentState?): Sign {
        if (s == null) return Sign(Page.STARTING, Level.CALM, null, "STARTING")
        val faults = s.faults.mapNotNull { runCatching { Fault.valueOf(it) }.getOrNull() }
        val lamp = s.lamp
        return when {
            // While lamps may be lit, nothing else is shown: it's the one sign that must never be missed.
            lamp is LampState.On -> Sign(Page.UV_ON, Level.DANGER, "DANGER", "UV LIGHT ON", clock(s.lampLeftMs),
                listOf("STAY OUT", "UV light harms eyes and skin"))
            lamp is LampState.PersonWait -> Sign(Page.PAUSED, Level.WARNING, "WARNING", "UV PAUSED",
                lines = listOf("Movement detected",
                    if (lamp.warned) "Leave the room · UV starts when nothing moves" else "Leave the room · a spoken warning comes first"),
                domes = recentDomes(s))
            lamp is LampState.Countdown -> Sign(Page.COUNTDOWN, Level.WARNING, "WARNING",
                if (lamp.resume) "UV LIGHT RESUMES IN" else "UV LIGHT STARTS IN",
                clock(s.countdownLeftMs), listOf("Leave the room now", "Close the door"))
            // R14: the robot is about to drive to charge by itself, or driving. One screen for the whole
            // trip, no countdown: it says it's going when the wait starts, and again as it sets off ([Say]).
            s.charge in CHARGE_TRIP -> Sign(Page.TO_CHARGER, Level.CAUTION, null,
                if (isLowBatteryReturn(s)) "BATTERY LOW" else "GOING TO CHARGE")
            // Any other trip to the charger (the phone's Go to charger), from setting off until it charges.
            s.toCharger && s.estop != true -> Sign(Page.TO_CHARGER, Level.CAUTION, null, "GOING TO CHARGE")
            // A whole trip, not only while the wheels turn: a turn on the spot ends in a still moment.
            s.moving || (s.tripGoal != null && s.estop != true) -> Sign(Page.MOVING, Level.CAUTION, "CAUTION", "ROBOT MOVING",
                lines = listOfNotNull("Keep clear", s.taskLine, TaskEngine.PHONE_AWAY.takeIf { s.phoneAway }))
            // Phase 2, between stops: the routine's status is the page. "ROBOT STATUS" only tells the
            // screen which layout to use; the status itself is the headline (Signs.kt WelcomeBody).
            s.taskLine != null -> Sign(Page.READY, Level.CALM, null, "ROBOT STATUS", lines = listOf(s.taskLine))
            // The e-stop (or a phone's STOP) ended a trip: say where it was going, until it's resumed or cancelled.
            s.stoppedTrip != null -> Sign(Page.TRIP_STOPPED, Level.INFO, null, "TRIP STOPPED",
                lines = listOf("Going to ${TripTracker.spoken(s.stoppedTrip)}", when {
                    s.estop == true -> "E-stop pressed"
                    s.stoppedByPhone -> "Stopped from a phone"
                    else -> "Stopped by the e-stop"
                }))
            s.runEndedAgoMs != null && s.runEndedAgoMs < AFTER_RUN_MS && afterRunShown(s.lastOffKind, s.lastOffReason) -> afterRun(s)
            faults.any { it.hard && it != Fault.LOCKED && it != Fault.ESTOP } -> Sign(Page.NOT_READY, Level.INFO, null, "NOT READY",
                lines = notReadyLines(faults))
            else -> Sign(Page.READY, Level.CALM, null, "READY",
                lines = listOfNotNull(s.chargeReason.takeIf { s.charge in setOf("needed", "locked", "failed", "snoozed") }))
        }
    }

    private fun afterRun(s: AgentState): Sign = when (s.lastOffKind) {
        OffKind.TIME_UP -> Sign(Page.RUN_DONE, Level.CALM, null, "UV OFF", lines = listOf("Disinfection run complete"))
        OffKind.LOST_PHONE -> Sign(Page.UV_OFF, Level.INFO, null, "PHONE CONNECTION LOST", lines = listOf("RUN INTERRUPTED", "RECONNECT YOUR PHONE"))
        OffKind.BLOCKED -> Sign(Page.UV_OFF, Level.CAUTION, null, "UV OFF", lines = listOf("Movement kept UV off"))
        OffKind.PERSON -> Sign(Page.UV_OFF, Level.CAUTION, null, "UV OFF", lines = listOf("Movement detected"))
        OffKind.FAULT -> Sign(Page.UV_OFF, Level.INFO, null, "ROBOT NEEDS ATTENTION", lines = listOfNotNull(s.lastOffReason))
        OffKind.STOPPED, null -> Sign(Page.UV_OFF, Level.INFO, null, "UV OFF", lines = listOf("Stopped"))
    }

    /**
     * Whether a run that ended this way gets an after-run page. A STOP and the e-stop go straight
     * back to READY (the e-stop shows in the header), so they get no page, and no spoken line ([Say]).
     */
    fun afterRunShown(kind: OffKind?, reason: String?): Boolean =
        kind != OffKind.STOPPED && !(kind == OffKind.FAULT && reason == Fault.ESTOP.text)

    /** A low reading alone never selects the low-battery return screen. */
    fun isLowBatteryReturn(s: AgentState?): Boolean = s != null && s.charge in CHARGE_TRIP &&
        (s.chargeWhy?.let { it == ChargeController.LOW } ?: (s.chargeReason?.startsWith(ChargeController.LOW) == true))

    /** E-stop is persistent header state, not a reason to eject a diagnostic/setup page. */
    fun interruptsNavigation(s: AgentState?): Boolean {
        val sign = of(s)
        // The screen's own map page drives the robot: its motion (or docking) must not close the page
        // that is driving it. The UV pages still win: the page can't hold the robot while UV may be on.
        if (sign.page in setOf(Page.MOVING, Page.TO_CHARGER) && s?.charge !in CHARGE_TRIP &&
            s?.faults?.contains(Fault.SCREEN_DRIVE.name) == true) return false
        return sign.level in setOf(Level.DANGER, Level.WARNING, Level.CAUTION, Level.STOP)
    }

    /** With no serial data at all, the board and status faults just repeat it. */
    private fun notReadyLines(faults: List<Fault>): List<String> {
        var f = faults.filter { it.hard && it != Fault.LOCKED && it != Fault.ESTOP }
        if (Fault.SERIAL_DOWN in f) f = f - Fault.BOARD_SILENT - Fault.NO_CORE_DATA - Fault.NO_POSE
        return f.take(3).map { it.text }
    }

    /** Bits seen within the sensor hold time, plus any set now. */
    private fun recentDomes(s: AgentState): Int {
        var m = s.sensorMask
        for ((bit, ago) in s.bitAgoMs) if (ago < 15_000) m = m or bit
        return m
    }

    /** Pages a pairing code may cover. Never the warnings, never while UV may be on. */
    fun canShowPairCode(page: Page) = page in setOf(Page.STARTING, Page.READY, Page.RUN_DONE)

    fun clock(ms: Long?): String? {
        if (ms == null) return null
        val sec = (ms + 999) / 1000
        return "%d:%02d".format(sec / 60, sec % 60)
    }
}

/**
 * What the robot says aloud (R13), one line per change of lamp state. Wording lives here,
 * not in the app, so it is tested with the signs. Every line goes with a page on the screen:
 * nothing is said for a state that has no page (a STOP, the e-stop).
 */
object Say {
    fun countdown(seconds: Long, resume: Boolean = false) =
        if (resume) "UV lamps will switch back on in $seconds seconds. Leave the room now."
        else "UV disinfection starts in $seconds seconds. Leave the room now and close the door."
    const val ON = "Disinfection in progress. UV light. Stay out."
    const val PERSON = "Movement detected. UV lamps off."
    const val HELD = "Movement detected. Leave the room. UV light waits until nothing moves."
    const val OFF = "UV lamps off."

    /** R14, the wait before a charge trip: that it's going, never when (the screen shows no countdown). */
    fun chargeSoon(why: String?) =
        (if (why == ChargeController.LOW) "Battery low. " else "") + "The robot is about to go to its charger. Keep clear."
    const val CHARGE_GO = "Going to the charger now. Keep clear."

    /** The line for a charge trip's `charge.state` word becoming [word], or null to stay quiet. */
    fun onChargeEnter(word: String, why: String?): String? = when (word) {
        "warning" -> chargeSoon(why)
        "going" -> CHARGE_GO
        else -> null
    }

    /**
     * The line for entering [st], or null to stay quiet. [countdownLeftMs] for countdowns;
     * [offKind] and [offReason], how the run ended, for Off ([Signage.afterRunShown]).
     */
    fun onEnter(st: LampState, countdownLeftMs: Long?, wasRunning: Boolean,
                offKind: OffKind? = null, offReason: String? = null): String? = when (st) {
        is LampState.Countdown -> countdown(((countdownLeftMs ?: 0) + 999) / 1000, st.resume)
        is LampState.On -> ON
        is LampState.PersonWait -> if (st.warned) HELD else PERSON
        LampState.Off -> if (wasRunning && Signage.afterRunShown(offKind, offReason)) OFF else null
    }
}
