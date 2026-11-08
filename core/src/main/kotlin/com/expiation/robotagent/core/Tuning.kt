package com.expiation.robotagent.core

/**
 * Every number and robot fact the agent depends on, in one place, with how sure we are.
 * Tomorrow's tests (PHASE0_RUNBOOK.md) mostly change values here, not code.
 *
 *   TESTED  seen on the real robot
 *   CODE    read from Reeman's SDK or app
 *   GUESS   our starting value, to tune on the robot
 *   UNKNOWN must be checked before relying on it
 */
data class Tuning(
    // Lamps (R3, R5)
    val maxLampMs: Long = 30 * 60_000L,          // same as the phone's MAX_UV_MINUTES
    val defaultCountdownMs: Long = 15_000L,      // GUESS
    val offRepeats: Int = 3,                     // GUESS: no read-back, so OFF is repeated
    val offRepeatGapMs: Long = 500L,             // GUESS

    // Phone lease (R4)
    val leaseTimeoutMs: Long = 5_000L,           // GUESS, tune on real Wi-Fi

    // Human sensor (R8, R9). It is a motion sensor that reports on change [TESTED].
    val sensorHoldMs: Long = 15_000L,            // R9: nothing moving this long before the resume warning. GUESS
    val sensorConfirmMs: Long = 2_000L,          // board answered `05 00` within 0.6 s [TESTED]
    val resumeAfterPerson: Boolean = true,       // R9: false = movement with the lamps on ends the run
    /** R9: once a countdown has run, the lamps wait until nothing has moved for this long. GUESS, runbook rows 2 and 3 */
    val countdownQuietMs: Long = 10_000L,
    /** R9: the short spoken warning before UV resumes after a movement pause. GUESS, runbook rows 2 and 3 */
    val resumeWarningMs: Long = 10_000L,
    /** Which dome each bit is. TESTED 2026-11-06 (runbook row 1, waving at each dome). Left and right as you face the screen. */
    val domeNames: Map<Int, String> = mapOf(0x01 to "Back", 0x02 to "Right", 0x04 to "Front", 0x08 to "Left"),

    // Link health
    val serialSilentMs: Long = 1_000L,           // pose arrives 10/s [TESTED]
    val boardSilentMs: Long = 2_000L,            // `D0 02 26 F5` about 3/s in every mode [TESTED]
    val coreStaleMs: Long = 2_000L,              // core_data 2/s [TESTED]

    // core_data{bumper cliff button battery charger} [CODE: SDK example]. At rest: {0 0 1 100 2} [TESTED]
    /** TESTED 2026-11-06: the third field is 1 released, 0 while the e-stop is pressed. */
    val estopReleasedValue: Int = 1,
    val chargingValues: Set<Int> = setOf(2),     // 2 while docked and charging [TESTED]; other values UNKNOWN

    // Motion, from nav:pose. TESTED: zero pose change while docked (day-1 and day-2 captures). Thresholds still GUESS.
    // Releasing the e-stop gave one 1 s MOVING blip (2026-11-06): errs safe, left as is.
    val motionWindowMs: Long = 1_000L,
    val motionMetres: Double = 0.05,
    val motionRadians: Double = 0.05,

    /** `misspose` is an event; treat position as lost for this long after one. GUESS */
    val lostPositionLatchMs: Long = 30_000L,
)
