package com.expiation.robotagent.core

/**
 * One made-up state per screen page, for the preview mode and screenshot checks.
 * Not a simulation: just enough to draw each page.
 */
object Samples {
    val ready = AgentState(
        wallMs = 0, lamp = LampState.Off, lampLeftMs = null, countdownLeftMs = null, lastOffReason = null,
        controller = "phone", lampsUnlocked = true, sensorMode = SensorTracker.Mode.OFF, sensorMask = 0,
        person = false, lastMovementAgoMs = null, bitAgoMs = emptyMap(), battery = 87, charging = true,
        estop = false, moving = false, serialOk = true, framesGood = 1000, framesBad = 0, junkBytes = 0,
        rosHostname = "wbot11u-251022-003-007", faults = emptyList(), rates = emptyMap(),
    )

    val all: List<Pair<Page, AgentState>> = listOf(
        Page.READY to ready,
        Page.COUNTDOWN to ready.copy(lamp = LampState.Countdown(0, 300_000), countdownLeftMs = 12_000, lampLeftMs = 300_000,
            sensorMode = SensorTracker.Mode.ON, charging = false),
        Page.UV_ON to ready.copy(lamp = LampState.On(0, 0), lampLeftMs = 272_000, sensorMode = SensorTracker.Mode.ON, charging = false),
        Page.PAUSED to ready.copy(lamp = LampState.PersonWait(180_000, 0), lampLeftMs = 180_000, sensorMode = SensorTracker.Mode.ON,
            sensorMask = 0, person = true, bitAgoMs = mapOf(0x04 to 3_000L, 0x08 to 2_000L), charging = false),
        Page.MOVING to ready.copy(moving = true, charging = false),
        Page.TO_CHARGER to ready.copy(battery = 19, charging = false, charge = "going", chargeWhy = ChargeController.LOW,
            chargeReason = "Battery low: going to charge", lowBattery = 25),
        Page.TRIP_STOPPED to ready.copy(estop = true, stoppedTrip = "Point 1", faults = listOf(Fault.ESTOP.name), charging = false),
        Page.ESTOP to ready.copy(estop = true, faults = listOf(Fault.LOCKED.name, Fault.ESTOP.name), charging = false),
        Page.RUN_DONE to ready.copy(lastOffKind = OffKind.TIME_UP, lastOffReason = "Time up", runEndedAgoMs = 5_000, charging = false),
        Page.UV_OFF to ready.copy(lastOffKind = OffKind.LOST_PHONE, lastOffReason = "Lost the phone: lamps off", runEndedAgoMs = 5_000, charging = false),
        Page.NOT_READY to ready.copy(serialOk = false, faults = listOf(Fault.LOCKED.name, Fault.SERIAL_DOWN.name, Fault.NO_CORE_DATA.name), battery = null),
    )
}
