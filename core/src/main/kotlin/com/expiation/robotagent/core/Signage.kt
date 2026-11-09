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

enum class Page { STARTING, READY, NOT_READY, COUNTDOWN, UV_ON, PAUSED, MOVING, ESTOP, RUN_DONE, UV_OFF, TO_CHARGER }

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

    fun of(s: AgentState?): Sign {
        if (s == null) return Sign(Page.STARTING, Level.CALM, null, "STARTING")
        val faults = s.faults.mapNotNull { runCatching { Fault.valueOf(it) }.getOrNull() }
        val lamp = s.lamp
        return when {
            // While lamps may be lit, nothing else is shown: it's the one sign that must never be missed.
            lamp is LampState.On -> Sign(Page.UV_ON, Level.DANGER, "DANGER", "UV LIGHT ON", clock(s.lampLeftMs),
                listOf("STAY OUT", "UV light harms eyes and skin"))
            s.estop == true -> Sign(Page.ESTOP, Level.STOP, null, "EMERGENCY STOP",
                lines = listOf("UV off · Robot stopped", "Release the button when it is safe"))
            lamp is LampState.PersonWait -> Sign(Page.PAUSED, Level.WARNING, "WARNING", "UV PAUSED",
                lines = listOf("Movement detected",
                    if (lamp.warned) "Leave the room · UV starts when nothing moves" else "Leave the room · a spoken warning comes first"),
                domes = recentDomes(s))
            lamp is LampState.Countdown -> Sign(Page.COUNTDOWN, Level.WARNING, "WARNING",
                if (lamp.resume) "UV LIGHT RESUMES IN" else "UV LIGHT STARTS IN",
                clock(s.countdownLeftMs), listOf("Leave the room now", "Close the door"))
            // R14: the robot is about to move, or moving, by itself. Says so before it goes.
            s.charge == "warning" -> Sign(Page.TO_CHARGER, Level.CAUTION, "CAUTION", "GOING TO CHARGE IN",
                clock(s.chargeWarningLeftMs), listOfNotNull(s.chargeWhy?.takeIf { it != ChargeController.LOW },
                    "The robot will move · keep clear", "Press STOP to keep it here"))
            s.charge == "going" -> Sign(Page.TO_CHARGER, Level.CAUTION, "CAUTION", "GOING TO CHARGE",
                lines = listOf("Keep clear", "Battery " + (s.battery?.let { "$it%" } ?: "low")))
            s.moving -> Sign(Page.MOVING, Level.CAUTION, "CAUTION", "ROBOT MOVING",
                lines = listOfNotNull("Keep clear", s.taskLine, TaskEngine.PHONE_AWAY.takeIf { s.phoneAway }))
            // Phase 2: between stops the robot may set off at any moment, so never READY.
            s.taskLine != null -> Sign(Page.MOVING, Level.CAUTION, "CAUTION", "ROUTINE RUNNING",
                lines = listOfNotNull("The robot may move · keep clear", s.taskLine, TaskEngine.PHONE_AWAY.takeIf { s.phoneAway }))
            s.runEndedAgoMs != null && s.runEndedAgoMs < AFTER_RUN_MS -> afterRun(s)
            faults.any { it.hard && it != Fault.LOCKED } -> Sign(Page.NOT_READY, Level.INFO, null, "NOT READY",
                lines = notReadyLines(faults))
            else -> Sign(Page.READY, Level.CALM, null, "READY",
                lines = listOfNotNull(s.chargeReason.takeIf { s.charge in setOf("needed", "locked", "failed", "snoozed") }))
        }
    }

    private fun afterRun(s: AgentState): Sign = when (s.lastOffKind) {
        OffKind.TIME_UP -> Sign(Page.RUN_DONE, Level.CALM, null, "UV OFF", lines = listOf("Disinfection run complete"))
        OffKind.LOST_PHONE -> Sign(Page.UV_OFF, Level.CAUTION, null, "UV OFF", lines = listOf("Lost contact with the phone"))
        OffKind.PERSON -> Sign(Page.UV_OFF, Level.CAUTION, null, "UV OFF", lines = listOf("Movement detected"))
        OffKind.FAULT -> Sign(Page.UV_OFF, Level.CAUTION, null, "UV OFF", lines = listOfNotNull(s.lastOffReason))
        OffKind.STOPPED, null -> Sign(Page.UV_OFF, Level.INFO, null, "UV OFF", lines = listOf("Stopped"))
    }

    /** With no serial data at all, the board and status faults just repeat it. */
    private fun notReadyLines(faults: List<Fault>): List<String> {
        var f = faults.filter { it.hard && it != Fault.LOCKED }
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
    fun canShowPairCode(page: Page) = page in setOf(Page.STARTING, Page.READY, Page.NOT_READY, Page.RUN_DONE, Page.UV_OFF)

    fun clock(ms: Long?): String? {
        if (ms == null) return null
        val sec = (ms + 999) / 1000
        return "%d:%02d".format(sec / 60, sec % 60)
    }
}

/**
 * What the robot says aloud (R13), one line per change of lamp state. Wording lives here,
 * not in the app, so it is tested with the signs.
 */
object Say {
    fun countdown(seconds: Long, resume: Boolean = false) =
        if (resume) "UV light resumes in $seconds seconds. Leave the room now."
        else "UV disinfection starts in $seconds seconds. Leave the room now and close the door."
    const val ON = "Disinfection in progress. UV light. Stay out."
    const val PERSON = "Movement detected. UV lamps off."
    const val HELD = "Movement detected. Leave the room. UV light waits until nothing moves."
    const val OFF = "UV lamps off."
    fun chargeWarning(seconds: Long, why: String = ChargeController.LOW) = "$why. The robot will move to its charger in $seconds seconds. Keep clear."

    /** The line for entering [st], or null to stay quiet. [countdownLeftMs] for countdowns. */
    fun onEnter(st: LampState, countdownLeftMs: Long?, wasRunning: Boolean): String? = when (st) {
        is LampState.Countdown -> countdown(((countdownLeftMs ?: 0) + 999) / 1000, st.resume)
        is LampState.On -> ON
        is LampState.PersonWait -> if (st.warned) HELD else PERSON
        LampState.Off -> if (wasRunning) OFF else null
    }
}
