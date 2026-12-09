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
    /** Movement holding the lamps off this long in a row ends the run; a routine skips the stop (decided 2026-11-10). */
    val uvBlockedLimitMs: Long = 10 * 60_000L,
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
    /**
     * E3: no `nav:pose` this long and "not moving" is only the last pose not changing: lamps
     * refused or off, no routine or charge trip. Pose comes 10/s, docked too [TESTED]. GUESS
     */
    val poseStaleMs: Long = 2_000L,
    /** The robot screen's map page holds the robot this long after its last word ([Agent.screenDrive]). */
    val screenDriveLeaseMs: Long = 3_000L,

    // core_data{bumper cliff button battery charger} [CODE: SDK example]. At rest: {0 0 1 100 2} [TESTED]
    /** TESTED 2026-11-06: the third field is 1 released, 0 while the e-stop is pressed. */
    val estopReleasedValue: Int = 1,
    val chargingValues: Set<Int> = setOf(2),     // 2 while docked and charging [TESTED]; 1 off the pile [TESTED 2026-11-09]; others UNKNOWN

    // Motion, from nav:pose. TESTED: zero pose change while docked (day-1 and day-2 captures). Thresholds still GUESS.
    // Releasing the e-stop gave one 1 s MOVING blip (2026-11-06): errs safe, left as is.
    val motionWindowMs: Long = 1_000L,
    val motionMetres: Double = 0.05,
    val motionRadians: Double = 0.05,

    /** `misspose` is an event; treat position as lost for this long after one. GUESS */
    val lostPositionLatchMs: Long = 30_000L,

    // Idle auto-charge (R14). The trip moves the robot, so it is behind its own lock file.
    /** Never lower: Reeman's own app goes to charge at 20% (spec section 3). */
    val lowBatteryFloor: Int = 20,
    /** Until the phone sends its own: the phone's DEFAULT_LOW_BATTERY. CODE */
    val lowBatteryDefault: Int = 25,
    /** The phone's MAX_LOW_BATTERY. CODE */
    val lowBatteryMax: Int = 70,

    // Voice (R13). The phone may set the level (POST /v1/settings), never under the floor.
    /** Until the phone sends one. GUESS: at the unit's max it was too loud in a hallway (2026-11-09). */
    val voiceVolumeDefault: Int = Settings.DEFAULT_VOICE_VOLUME,
    /** Never quieter than this: a warning that can't be heard isn't one. GUESS until a listen on a ward */
    val voiceVolumeFloor: Int = 30,
    /** The pile's point name until the phone sends one: the phone's PILE_POINT. CODE */
    val chargePointDefault: String = "charging_pile",
    /** No run and no motion this long before a trip, so a phone pausing between moves isn't driven away from. GUESS */
    val chargeIdleMs: Long = 120_000L,
    /** Spoken and shown before the robot moves off. Motion or STOP during it calls the trip off. GUESS */
    val chargeWarningMs: Long = 10_000L,
    /** No motion this long after the command: the trip failed (maybe a Confirm dialog, runbook row 7). GUESS */
    val chargeStartMs: Long = 20_000L,
    /** Moved, then still this long without charging: the trip failed. The phone allows ~5 s between arrival and docking. GUESS */
    val chargeStallMs: Long = 60_000L,
    /** The phone's cap on a charge trip (chargeNavStep). CODE */
    val chargeTripMaxMs: Long = 15 * 60_000L,
    /** After a failed trip, wait this long before trying again. GUESS */
    val chargeRetryMs: Long = 10 * 60_000L,
    /** After STOP calls a trip off, don't start another for this long. GUESS */
    val chargeSnoozeMs: Long = 10 * 60_000L,
    /** This close to where it last charged, dock where it is (`dock:start`) instead of driving. The phone's AT_PILE_M. CODE */
    val atPileMetres: Double = 0.3,

    // Wi-Fi setup (R15)
    /** Backstop for the display step: the screen gives up at 40 s (HEAD_STEP_MS) and reports first. GUESS */
    val wifiHeadTimeoutMs: Long = 50_000L,
    /** For `wifi:connect success|fail` after `wifi[..]`. GUESS */
    val wifiNavTimeoutMs: Long = 45_000L,
    /** For `ip:<ssid>:<address>` after the navigation computer joined. GUESS */
    val wifiCheckTimeoutMs: Long = 15_000L,
    val pinTries: Int = 5,
    /**
     * E10: the head unit's signal at or under this is `wifi.weak`. On 2026-11-09 it read -76 to
     * -78 dBm on 5 GHz and dropped off twice. GUESS
     */
    val wifiWeakRssi: Int = -70,
    val pinLockoutMs: Long = 5 * 60_000L,

    // Phase 2: routines run on the robot (R20–R28). Times marked CODE are the phone's (DriveController).
    /**
     * R28: a lost phone doesn't stop a routine (R24–R27). ON since 2026-11-09, by the user's
     * decision, ahead of runbook rows 2 and 3 (the person sensor), which are still open. Off: a
     * lost phone ends a routine's lamps at the 5 s lease, as in Phase 1. Phase 1 lamp runs keep
     * the lease either way.
     */
    val phoneAwayCarriesOn: Boolean = true,
    /**
     * A connected phone's routines stay on the robot's screen this long after its last call
     * ([PhoneRoutines]). The phone reads the state 5 times a second, so 30 s is a phone gone, not
     * a slow link: out of Wi-Fi, the app closed, or switched off. GUESS
     */
    val phoneRoutinesKeepMs: Long = 30_000L,
    /** A stop not reached is tried again for this long, then left out. The phone's TASK_RETRY_MS. CODE */
    val taskRetryMs: Long = 30_000L,
    /** Between tries. The phone's TASK_RETRY_GAP_MS. CODE */
    val taskRetryGapMs: Long = 5_000L,
    /** % over the low-battery level a routine needs to start. The phone's TASK_START_MARGIN. CODE */
    val taskStartMargin: Int = 5,
    /** This close to a point counts as there. The phone's ARRIVED_M. GUESS */
    val arrivedMetres: Double = 0.3,
    /** No motion this long after `nav_point[..]`: the trip failed. GUESS */
    val tripStartMs: Long = 20_000L,
    /** Moved, then still this long short of the point: the trip failed. The robot can wait for a doorway. GUESS */
    val tripStallMs: Long = 60_000L,
    /** No `nav_result`, but still this long after moving and within [arrivedMetres]: arrived. GUESS */
    val tripSettleMs: Long = 3_000L,
    /** The longest one trip may take. GUESS */
    val tripMaxMs: Long = 15 * 60_000L,
    /**
     * After `dock:stop` on the pile, before `nav_point[..]`. UNKNOWN: whether `nav_point` from the pile
     * pulls away by itself (the phone drives 0.3 m forward first; that command isn't on our allowlist).
     */
    val undockSettleMs: Long = 3_000L,
)
