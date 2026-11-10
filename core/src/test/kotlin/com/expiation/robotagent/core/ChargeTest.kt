package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

/** R14, idle auto-charge, against the simulated base. Nothing here reaches a real robot. */
class ChargeTest {
    private val t = Tuning(chargeIdleMs = 5_000, chargeWarningMs = 2_000, chargeStartMs = 4_000, chargeStallMs = 3_000)
    private val pile = NavToPoint("charging_pile")

    /**
     * The Sim starts docked and charging, so the agent learns where the pile is. This drives it
     * 4 m away and leaves it at [battery]%, not charging, settled so it reads as still again.
     */
    private fun low(battery: Int = 18, unlocked: Boolean = true, settings: SettingsStore = MemorySettingsStore()): Sim {
        val s = Sim(t, chargeUnlocked = unlocked, settings = settings).started()
        s.core = "core_data{0 0 1 $battery 0}"
        s.x += 4.0
        s.run(1_500)
        assertFalse(s.agent.motion.moving)
        return s
    }

    private fun Sim.state() = agent.charge.state
    private fun Sim.moved() = sent.filter { it.second.moves }

    /** Until the idle time and the warning have passed. */
    private fun Sim.untilGoing(): Sim { run(t.chargeIdleMs + t.chargeWarningMs + 500); return this }

    @Test fun idleAndLowGoesToChargeAfterAWarning() {
        val s = low()
        assertTrue(s.state().toString(), s.state() is ChargeController.State.Needed)
        s.run(t.chargeIdleMs)
        assertTrue("warns before moving", s.state() is ChargeController.State.Warning)
        assertTrue(s.moved().isEmpty())
        val warn = s.agent.snapshot(s.now, 0)
        assertEquals("the charging screen from the start of the wait", Page.TO_CHARGER, Signage.of(warn).page)
        assertNull("no countdown on it", Signage.of(warn).big)
        assertTrue(warn.toJson().contains("\"charge\":{\"state\":\"warning\""))
        s.run(t.chargeWarningMs + 200)
        assertTrue(s.state() is ChargeController.State.Going)
        assertEquals(listOf(pile), s.moved().map { it.second })
        assertTrue(s.agent.snapshot(s.now, 0).toJson().contains("\"state\":\"going\""))
    }

    @Test fun lampsOffGoesBeforeTheRobotMoves() {
        val s = low()
        s.clearSent()
        s.untilGoing()
        val go = s.sent.indexOfFirst { it.second == pile }
        assertTrue(go >= 0)
        val off = s.sent.indexOfLast { it.second == Cmd.LAMP_OFF && it.first == s.sent[go].first }
        assertTrue("OFF sent in the same tick, before the move: ${s.cmds()}", off in 0 until go)
        assertNull("a precautionary OFF doesn't rewrite why the last run ended", s.agent.lamp.lastOffReason)
    }

    @Test fun neverWhileARunIsGoing() {
        val s = low()
        assertTrue(s.lamp(ms = 60_000, countdown = 60_000).accepted)
        s.boardAnswersSensor()
        s.run(t.chargeIdleMs + t.chargeWarningMs + 1_000)
        assertEquals(ChargeController.State.Needed("Waiting for the UV run to end"), s.state())
        assertTrue(s.moved().isEmpty())
        assertNotNull("the run carries on", s.agent.lamp.session)
        s.agent.stop("done", s.now)
        s.untilGoing()
        assertEquals(listOf(pile), s.moved().map { it.second })
    }

    @Test fun lampsAreRefusedDuringATrip() {
        val s = low()
        s.run(t.chargeIdleMs)
        assertTrue(s.state() is ChargeController.State.Warning)
        val d = s.lamp(id = "during-warning")
        assertFalse(d.accepted)
        assertTrue(d.reasons.toString(), Fault.CHARGE_TRIP.text in d.reasons)
    }

    @Test fun theFloorIs20WhateverThePhoneSays() {
        assertEquals(20, Settings.defaults(t).with(t, "5", null).first.lowBattery)
        assertEquals(70, Settings.defaults(t).with(t, "95", null).first.lowBattery)
        // A stored value under the floor (an old file, say) still acts at 20.
        val s = low(battery = 21, settings = MemorySettingsStore(Settings(5, "charging_pile")))
        s.run(t.chargeIdleMs + t.chargeWarningMs + 500)
        assertEquals(ChargeController.State.Ok, s.state())
        s.core = "core_data{0 0 1 20 0}"
        s.untilGoing()
        assertEquals("at the floor counts as low", listOf(pile), s.moved().map { it.second })
    }

    @Test fun thePhonesLevelIsUsed() {
        val s = low(battery = 40)
        s.run(t.chargeIdleMs + 1_000)
        assertEquals(ChargeController.State.Ok, s.state())
        assertEquals(emptyList<String>(), s.agent.updateSettings("40", "Dock A"))
        s.untilGoing()
        assertEquals(listOf(NavToPoint("Dock A")), s.moved().map { it.second })
        assertEquals(listOf("lowBattery must be a number"), s.agent.updateSettings("lots", null))
        assertEquals(40, s.agent.settings.lowBattery)
    }

    @Test fun lockedRobotSaysSoAndNeverMoves() {
        val s = low(unlocked = false)
        s.run(t.chargeIdleMs * 3)
        assertEquals(ChargeController.State.Locked, s.state())
        assertTrue(s.moved().isEmpty())
        val st = s.agent.snapshot(s.now, 0)
        assertEquals("Battery low: auto-charge is locked on this robot", Signage.of(st).lines.single())
        assertTrue(st.toJson().contains("\"state\":\"locked\""))
    }

    @Test fun motionDuringTheWarningCallsItOff() {
        val s = low()
        s.run(t.chargeIdleMs)
        assertTrue(s.state() is ChargeController.State.Warning)
        s.run(1_500) { s.x += 0.02 } // the phone drives it
        assertTrue(s.state().toString(), s.state() is ChargeController.State.Needed)
        assertTrue(s.moved().isEmpty())
        s.run(t.chargeIdleMs - 1_000)
        assertTrue("the idle time starts again", s.moved().isEmpty())
    }

    @Test fun stopCallsATripOffAndSnoozes() {
        val s = low()
        s.untilGoing()
        s.run(500) { s.x += 0.02 }
        s.agent.stop("STOP on the robot's screen", s.now)
        assertTrue(s.state() is ChargeController.State.Snoozed)
        assertTrue(s.cmds().takeLast(5).containsAll(listOf(Cmd.NAV_CANCEL, Cmd.DOCK_STOP)))
        s.run(t.chargeIdleMs * 4)
        assertEquals("no new trip while snoozed", 1, s.moved().size)
        assertEquals("Called off by STOP", s.agent.charge.lastResult)
    }

    @Test fun stopDuringTheWarningSendsNoCancel() {
        val s = low()
        s.run(t.chargeIdleMs)
        s.clearSent()
        s.agent.stop("STOP", s.now)
        assertTrue(s.state() is ChargeController.State.Snoozed)
        assertFalse(Cmd.NAV_CANCEL in s.cmds())
    }

    @Test fun noMotionMeansItCantDockUnattended() {
        val s = low()
        s.untilGoing()
        s.run(t.chargeStartMs + 200)
        val st = s.state() as ChargeController.State.Failed
        assertTrue(st.reason, "confirm" in st.reason)
        assertTrue(Cmd.NAV_CANCEL in s.cmds())
        assertTrue(s.agent.snapshot(s.now, 0).toJson().contains("\"state\":\"failed\""))
        s.run(5_000)
        assertEquals("no retry straight away", 1, s.moved().size)
    }

    @Test fun estopDuringATripFailsIt() {
        val s = low()
        s.untilGoing()
        s.core = "core_data{0 0 0 18 0}"
        s.run(600)
        assertEquals(ChargeController.State.Failed("Trip stopped: Emergency stop pressed", s.agent.charge.events.last().at), s.state())
    }

    @Test fun dockingEndsTheTripAndNextTimeItDocksWhereItIs() {
        val s = low()
        s.untilGoing()
        s.run(2_000) { s.x += 0.02 }
        s.core = "core_data{0 0 1 18 2}"
        s.run(600)
        assertEquals(ChargeController.State.Ok, s.state())
        assertEquals("Docked and charging", s.agent.charge.lastResult)
        // Charged a bit, then nudged off the contacts without moving away: dock where it stands.
        s.core = "core_data{0 0 1 18 0}"
        s.untilGoing()
        assertEquals(listOf(pile, Cmd.DOCK_START), s.moved().map { it.second })
    }

    @Test fun lockingMidTripCallsItOff() {
        val s = low()
        s.untilGoing()
        s.agent.chargeUnlocked = false
        s.run(200)
        assertEquals("Trip stopped: auto-charge was locked", (s.state() as ChargeController.State.Failed).reason)
        assertTrue(s.cmds().containsAll(listOf(Cmd.NAV_CANCEL, Cmd.DOCK_STOP)))
    }

    @Test fun aRefusedFieldChangesNothing() {
        val s = low(battery = 60)
        assertEquals(listOf("chargePoint isn't a usable point name"), s.agent.updateSettings("40", "a]b"))
        assertEquals(Settings.defaults(t), s.agent.settings)
    }

    @Test fun stallBeforeChargingFails() {
        val s = low()
        s.untilGoing()
        s.run(1_000) { s.x += 0.02 }
        s.run(t.chargeStallMs + 1_500)
        assertEquals("The robot stopped before it was charging", (s.state() as ChargeController.State.Failed).reason)
    }

    @Test fun chargingRobotNeverGoes() {
        val s = Sim(t, chargeUnlocked = true).started()
        s.core = "core_data{0 0 1 10 2}"
        s.run(t.chargeIdleMs * 2)
        assertEquals(ChargeController.State.Ok, s.state())
        assertTrue(s.moved().isEmpty())
    }

    @Test fun settingsOverTheApi() {
        val s = low(battery = 60)
        val api = Api({ b -> b(s.agent) }, { s.now }, { 0L }, "test")
        val r = api.handle("POST", "/v1/settings", """{"lowBattery":30}""")
        assertEquals(r.json, 200, r.code)
        assertTrue(r.json.contains("\"lowBattery\":30"))
        assertEquals(400, api.handle("POST", "/v1/settings", """{"chargePoint":"a]b"}""").code)
        val paired = Api({ b -> b(s.agent) }, { s.now }, { 0L }, "test", Pairing(MemoryTokenStore(), required = { true }, now = { s.now }))
        assertEquals("settings need a token once pairing is on", 401, paired.handle("POST", "/v1/settings", """{"lowBattery":30}""").code)
        // The contract fields are all still there.
        val j = api.handle("GET", "/v1/state", "").json
        for (k in listOf("\"lamp\":{\"state\":\"off\"", "\"sensor\":{", "\"robot\":{", "\"ros\":{", "\"faults\":[", "\"charge\":{", "\"lowBattery\":30"))
            assertTrue(k, j.contains(k))
    }

    @Test fun voiceVolumeIsSetFromThePhoneButNeverUnderTheFloor() {
        val s = Sim(t).started()
        assertEquals(t.voiceVolumeDefault, s.agent.settings.voiceVolume)
        val api = Api({ b -> b(s.agent) }, { s.now }, { 0L }, "test")
        val r = api.handle("POST", "/v1/settings", """{"voiceVolume":45}""")
        assertEquals(r.json, 200, r.code)
        assertTrue(r.json, r.json.contains("\"voiceVolume\":45"))
        api.handle("POST", "/v1/settings", """{"voiceVolume":0}""")
        assertEquals("never silent", t.voiceVolumeFloor, s.agent.settings.voiceVolume)
        api.handle("POST", "/v1/settings", """{"voiceVolume":400}""")
        assertEquals(100, s.agent.settings.voiceVolume)
        assertEquals(400, api.handle("POST", "/v1/settings", """{"voiceVolume":"loud"}""").code)
        assertEquals(100, s.agent.settings.voiceVolume)
        val j = api.handle("GET", "/v1/state", "").json
        assertTrue(j, j.contains("\"voice\":{\"volume\":100,\"floor\":${t.voiceVolumeFloor}}"))
    }

    @Test fun theVoiceTestNeverCutsOffAWarning() {
        val s = Sim(t).started()
        val api = Api({ b -> b(s.agent) }, { s.now }, { 0L }, "test")
        assertFalse(s.agent.takeVoiceTest())
        assertEquals(200, api.handle("POST", "/v1/voice/test", "{}").code)
        assertTrue(s.agent.takeVoiceTest())
        assertFalse("once per ask", s.agent.takeVoiceTest())
        s.lamp(countdown = 5_000)
        val r = api.handle("POST", "/v1/voice/test", "{}")
        assertEquals(r.json, 409, r.code)
        assertFalse(s.agent.takeVoiceTest())
        val paired = Api({ b -> b(s.agent) }, { s.now }, { 0L }, "test", Pairing(MemoryTokenStore(), required = { true }, now = { s.now }))
        assertEquals(401, paired.handle("POST", "/v1/voice/test", "{}").code)
    }

    @Test fun settingsSurviveARestart() {
        val f = java.io.File.createTempFile("settings", ".txt").also { it.deleteOnExit() }
        val a = Sim(t, settings = FileSettingsStore(f)).started()
        a.agent.updateSettings("35", "Dock B")
        val b = Sim(t, settings = FileSettingsStore(f)).started()
        assertEquals(Settings(35, "Dock B"), b.agent.settings)
        b.agent.updateSettings(null, null, voiceVolume = "40")
        assertEquals(40, Sim(t, settings = FileSettingsStore(f)).started().agent.settings.voiceVolume)
        f.writeText("lowBattery=35\nchargePoint=Dock B\n")
        assertEquals("a file from before the voice setting", Settings(35, "Dock B", t.voiceVolumeDefault), FileSettingsStore(f).load(t))
        f.writeText("lowBattery=junk\n")
        assertEquals(Settings.defaults(t), FileSettingsStore(f).load(t))
    }

    @Test fun pointNamesCantEscapeTheFrame() {
        for (bad in listOf("", " ", "a]b", "x];send_to_base[208 2 3 4", "a;b", "a,b", "pile\n"))
            assertFalse(bad, NavToPoint.validPoint(bad))
        assertEquals("nav_point[charging_pile]", pile.text)
        assertTrue(pile.moves && Cmd.DOCK_START.moves)
        assertFalse(Cmd.DOCK_STOP.moves || Cmd.NAV_CANCEL.moves)
    }
}
