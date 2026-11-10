package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

/** On-robot mapping: the screen's drive lease, the hold-to-drive ramp, and the map workflow. */
class ScreenMappingTest {
    private fun offCharger() = Sim().started().also { it.setCore(charger = 0); it.run(1000) }

    // ---- the agent's screen-drive lease

    @Test fun screenDriveAllowedWhenIdleAndHoldsTheRobot() {
        val s = offCharger()
        assertEquals(emptyList<String>(), s.agent.screenDrive(s.now))
        assertTrue(Fault.SCREEN_DRIVE in s.agent.faults(s.now))
        assertFalse("UV is refused while the screen drives", s.lamp(id = "while-driving").accepted)
        s.agent.endScreenDrive()
        assertFalse(Fault.SCREEN_DRIVE in s.agent.faults(s.now))
        assertTrue(s.lamp(id = "after").accepted)
    }

    @Test fun screenDriveLeaseLapsesWithoutRenewal() {
        val s = offCharger()
        assertTrue(s.agent.screenDrive(s.now).isEmpty())
        s.run(2900); assertTrue(s.agent.screenDriving(s.now))
        s.run(200); assertFalse(s.agent.screenDriving(s.now))
    }

    @Test fun neverDrivesWhileUvMayBeOn() {
        val s = offCharger()
        assertTrue(s.lamp().accepted)
        val why = s.agent.screenDrive(s.now)
        assertTrue(why.joinToString(), why.single().contains("UV"))
        assertFalse(s.agent.screenDriving(s.now))
    }

    @Test fun estopAndChargerBlockArrows() {
        val s = Sim().started()
        assertTrue(s.agent.screenDrive(s.now).any { "charger" in it })
        assertTrue("leaving the charger is allowed docked", s.agent.screenDrive(s.now, leavingCharger = true).isEmpty())
        s.setCore(charger = 0, button = 0); s.run(1000)
        assertTrue(s.agent.screenDrive(s.now).any { "emergency stop" in it })
    }

    @Test fun personDetectedBlocksArrows() {
        val s = offCharger()
        s.agent.setSensorManual(true, s.now); s.run(100); s.boardAnswersSensor(); s.run(100)
        assertTrue(s.agent.screenDrive(s.now).isEmpty())
        s.sensor(1); s.run(100)
        assertTrue(s.agent.screenDrive(s.now).any { "Someone moved" in it })
    }

    @Test fun screenDriveDoesNotBlockItsOwnMapChange() {
        val s = offCharger()
        assertTrue(s.agent.screenDrive(s.now).isEmpty())
        assertEquals(emptyList<String>(), s.agent.beginLocalMapChange(s.now))
        assertTrue("the map change stops the arrows", s.agent.screenDrive(s.now).any { "map" in it })
        s.agent.finishLocalMapChange(true)
        assertTrue(s.agent.screenDrive(s.now).isEmpty())
    }

    @Test fun routineAndChargeTripRefusedWhileScreenDrives() {
        val s = Sim(chargeUnlocked = true, tasksUnlocked = true).started().also { it.setCore(charger = 0); it.run(1000) }
        assertTrue(s.agent.screenDrive(s.now).isEmpty())
        assertTrue(Fault.SCREEN_DRIVE in Agent.TRAVEL_BLOCKERS)
        val task = DisinfectionTask("t", "Ward", listOf(TaskStop("Bed 1", 1)), whenDone = WhenDone.STAY)
        s.agent.task.saveRoutine(task)
        assertFalse(s.agent.startLocalRoutine(task.id, SimNav.TASK_POINTS, "charging_pile", "r", s.now).accepted)
    }

    @Test fun screenDriveMotionKeepsItsPageOpen() {
        val s = offCharger()
        assertTrue(s.agent.screenDrive(s.now).isEmpty())
        repeat(20) { s.x += 0.05; s.run(100); s.agent.screenDrive(s.now) }
        val st = s.agent.snapshot(s.now, 0)
        assertTrue(st.moving)
        assertEquals(Page.MOVING, Signage.of(st).page)
        assertFalse(Signage.interruptsNavigation(st))
        s.agent.endScreenDrive()
        assertTrue(Signage.interruptsNavigation(s.agent.snapshot(s.now, 0)))
    }

    // ---- hold-to-drive

    @Test fun holdRampsUpInSmallStairsAndCapsSpeed() {
        val j = Jog(); j.press(Arrow.FORWARD, 0)
        var t = 0L; val seen = ArrayList<Double>()
        repeat(40) { t += 50; j.alive(t); val v = j.next(t, true)!!; j.sent(v); seen += v.vx }
        assertEquals(Jog.START_VX, seen.first(), 1e-9)
        seen.zipWithNext().forEach { (a, b) -> assertTrue(b - a <= Jog.ACCEL * 0.05 + 1e-9) }
        assertEquals(Jog.FORWARD_SPEED, seen.last(), 1e-9)
    }

    @Test fun letGoRampsDownThenEnds() {
        val j = Jog(); j.press(Arrow.BACK, 0)
        var t = 0L
        repeat(20) { t += 50; j.alive(t); j.sent(j.next(t, true)!!) }
        assertEquals(-Jog.BACKWARD_SPEED, j.current.vx, 1e-9)
        j.release()
        var steps = 0
        while (true) { t += 50; val v = j.next(t, true) ?: break; j.sent(v); steps++ }
        assertTrue(j.current.still)
        assertTrue("slows over a few commands, not one jump", steps in 3..10)
        assertNull(j.ended)
    }

    @Test fun lostButtonCountsAsLetGo() {
        val j = Jog(); j.press(Arrow.LEFT, 0); j.sent(j.next(50, true)!!)
        assertNotNull(j.next(500, true))
        assertNull(j.held)
        assertTrue(j.ended!!.contains("Lost track"))
    }

    @Test fun blockedStopsAtOnce() {
        val j = Jog(); j.press(Arrow.FORWARD, 0)
        var t = 0L
        repeat(10) { t += 50; j.alive(t); j.sent(j.next(t, true)!!) }
        val v = j.next(t + 50, false, "Release the emergency stop.")!!
        assertTrue(v.still)
        assertEquals("Release the emergency stop.", j.ended)
    }

    @Test fun reversingGoesThroughZero() {
        val j = Jog(); j.press(Arrow.LEFT, 0)
        var t = 0L
        repeat(10) { t += 50; j.alive(t); j.sent(j.next(t, true)!!) }
        j.press(Arrow.RIGHT, t)
        val seen = ArrayList<Double>()
        repeat(15) { t += 50; j.alive(t); val v = j.next(t, true)!!; j.sent(v); seen += v.vth }
        val first = seen.indexOfFirst { it < 0 }
        assertTrue(first > 0); assertEquals(0.0, seen[first - 1], 1e-9)
    }

    @Test fun oneHoldIsBounded() {
        val j = Jog(); j.press(Arrow.FORWARD, 0)
        j.alive(Jog.HOLD_MAX_MS + 1); j.next(Jog.HOLD_MAX_MS + 1, true)
        assertNull(j.held)
    }

    @Test fun failuresEndTheHoldThenTheStream() {
        val j = Jog(); j.press(Arrow.FORWARD, 0)
        repeat(Jog.FAILS) { assertFalse(j.failed()) }
        assertNull(j.held)
        repeat(Jog.GIVE_UP - Jog.FAILS - 1) { assertFalse(j.failed()) }
        assertTrue(j.failed())
    }

    @Test fun speedJsonIsPlainAndLocaleProof() {
        assertEquals("{\"vx\":0.300,\"vth\":-0.400}", Velocity(0.3, -0.4).json())
    }

    // ---- the map workflow

    private class FakeNav : NavHttp {
        var mode = 2
        var current = "old"
        val maps = linkedMapOf("old" to "Ward A")
        val points = ArrayList<Map<String, Any?>>()
        var pose = Triple(1.25, -2.5, 0.75)
        val calls = ArrayList<String>()
        var savesNewMapAs: String? = "new-1"
        var switchesOnSave = false
        override fun get(path: String): String = when (path) {
            MapWork.MODE -> "{\"mode\":$mode}"
            MapWork.CURRENT_MAP -> Json.obj("name" to current, "alias" to maps[current])
            MapWork.HISTORY -> Json.obj("maps" to Json.Raw(Json.arr(maps.map { (id, a) -> Json.Raw(Json.obj("name" to id, "alias" to a)) })))
            MapWork.POSE -> "{\"x\":${pose.first},\"y\":${pose.second},\"theta\":${pose.third}}"
            MapWork.POINTS -> Json.obj("waypoints" to Json.Raw(Json.arr(points.map { p ->
                Json.Raw(Json.obj("name" to p["name"], "type" to p["type"], "pose" to Json.Raw(p["pose"] as String))) })))
            else -> error("unexpected GET $path")
        }.also { calls += "GET $path" }
        override fun post(path: String, body: String): String {
            calls += "POST $path $body"
            val m = Json.parse(body) as Map<*, *>
            when (path) {
                MapWork.SET_MODE -> mode = (m["mode"] as Number).toInt()
                MapWork.SAVE_MAP -> { check(mode == 1) { "not mapping" }; savesNewMapAs?.let { maps[it] = ""; if (switchesOnSave) current = it } }
                MapWork.RENAME_MAP -> maps[m["name"] as String] = m["alias"] as String
                MapWork.APPLY_MAP -> current = m["name"] as String
                MapWork.POSITION -> {
                    points.removeAll { it["name"] == m["name"] }
                    points += mapOf("name" to m["name"], "type" to m["type"], "pose" to Json.obj(*(m["pose"] as Map<*, *>).map { (k, v) -> k.toString() to v }.toTypedArray()))
                }
            }
            return "{}"
        }
        override fun delete(path: String, body: String): String {
            calls += "DELETE $path $body"
            val names = Json.parse(body) as List<*>
            points.removeAll { it["name"] in names }
            return "{}"
        }
    }

    @Test fun newMapIsSavedNamedAndPutInUse() {
        val nav = FakeNav(); val work = MapWork(nav)
        val start = work.startMapping()
        assertEquals(NavMode.MAPPING, work.mode())
        assertEquals(setOf("old"), start.before)
        val saved = work.saveMapping("  Ward B ", start)
        assertEquals(SavedNewMap("new-1", "Ward B", inUse = true), saved)
        assertEquals("new-1", nav.current); assertEquals("Ward B", nav.maps["new-1"]); assertEquals("Ward A", nav.maps["old"])
        assertEquals(2, nav.mode)
        val order = nav.calls.filter { it.startsWith("POST") }.map { it.split(' ')[1] }
        assertEquals(listOf(MapWork.SET_MODE, MapWork.SAVE_MAP, MapWork.SET_MODE, MapWork.RENAME_MAP, MapWork.APPLY_MAP), order)
    }

    @Test fun robotThatSwitchesByItselfIsNotSwitchedAgain() {
        val nav = FakeNav().apply { switchesOnSave = true }; val work = MapWork(nav)
        val saved = work.saveMapping("Ward B", work.startMapping())
        assertTrue(saved.inUse)
        assertTrue(nav.calls.none { it.startsWith("POST ${MapWork.APPLY_MAP}") })
    }

    @Test fun oldMapIsNeverRenamedWhenTheNewOneCantBeFound() {
        val nav = FakeNav().apply { savesNewMapAs = null }; val work = MapWork(nav)
        val e = runCatching { work.saveMapping("Ward B", work.startMapping()) }.exceptionOrNull()
        assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("Open Maps"))
        assertEquals("Ward A", nav.maps["old"])
        assertTrue(nav.calls.none { it.contains(MapWork.RENAME_MAP) || it.contains(MapWork.APPLY_MAP) })
    }

    @Test fun badMapNameIsRefusedBeforeSaving() {
        val nav = FakeNav(); val work = MapWork(nav); val start = work.startMapping()
        assertThrows(IllegalArgumentException::class.java) { work.saveMapping("   ", start) }
        assertEquals(1, nav.mode)
    }

    @Test fun cancelLeavesMappingAndKeepsTheOldMap() {
        val nav = FakeNav(); val work = MapWork(nav); work.startMapping()
        work.cancelMapping()
        assertEquals(2, nav.mode); assertEquals("old", nav.current); assertEquals(setOf("old"), nav.maps.keys)
    }

    @Test fun pointsAreMarkedAtTheRobotsPose() {
        val nav = FakeNav(); val work = MapWork(nav)
        work.addPointHere(" Bed 1 ", emptyList())
        nav.pose = Triple(0.0, 0.0, 3.14159)
        work.markPileHere()
        val pts = work.points()
        assertEquals(listOf(NavPoint("Bed 1", "delivery", NavPose(1.25, -2.5, 0.75))), pts.points)
        assertEquals(NavPoint("charging_pile", "charge", NavPose(0.0, 0.0, 3.142)), pts.pile)
    }

    @Test fun renameKeepsTheSpotAndDeleteRemoves() {
        val nav = FakeNav(); val work = MapWork(nav)
        val p = work.addPointHere("Bed 1", emptyList())
        nav.pose = Triple(9.0, 9.0, 0.0)
        work.renamePoint(work.points().points.single(), "Bed 2", listOf("Bed 1"))
        assertEquals(listOf(NavPoint("Bed 2", "delivery", p.pose)), work.points().points)
        work.deletePoint("Bed 2")
        assertTrue(work.points().points.isEmpty())
        assertTrue(nav.calls.contains("DELETE ${MapWork.POSITION} [\"Bed 2\"]"))
    }

    @Test fun pointNamesMustSuitRoutines() {
        assertNotNull(MapWork.pointNameProblem("", emptyList()))
        assertNotNull(MapWork.pointNameProblem("charging_pile", emptyList()))
        assertNotNull(MapWork.pointNameProblem("Bed [1]", emptyList()))
        assertNotNull(MapWork.pointNameProblem("bed 1", listOf("Bed 1")))
        assertNotNull(MapWork.pointNameProblem("x".repeat(33), emptyList()))
        assertNull(MapWork.pointNameProblem("Bed 1", listOf("Bed 2")))
        assertEquals("Point 3", MapWork.suggestName(listOf("Bed", "Point 2")))
    }

    @Test fun picturePlacesTheRobot() {
        val pic = MapWork.parsePicture("{\"width\":200,\"height\":100,\"resolution\":0.05,\"origin_x\":-5,\"origin_y\":-2.5,\"image_url\":\"data:image/png;base64,AAAA\"}")!!
        assertTrue(pic.placeable); assertEquals("AAAA", pic.pngBase64)
        assertEquals(100.0, pic.pixelX(0.0), 1e-9); assertEquals(50.0, pic.pixelY(0.0), 1e-9)
        assertNull(MapWork.parsePicture("{\"error_code\":\"007\"}"))
    }
}
