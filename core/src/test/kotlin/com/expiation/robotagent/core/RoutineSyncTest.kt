package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * Two lists (2026-11-10): the routines saved on the robot, which no phone's list ever replaces, and
 * each connected phone's (`POST /v1/routines/replace`), held while it's here and never saved. A
 * phone that sends again replaces only its own; a phone gone quiet for [Tuning.phoneRoutinesKeepMs]
 * takes its list with it. Either kind starts on the robot's screen the same way.
 */
class RoutineSyncTest {
    private val wardA = DisinfectionTask("a", "Ward A", listOf(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1)), whenDone = WhenDone.STAY)
    private val wardB = DisinfectionTask("b", "Ward B", listOf(TaskStop("Bed 2", 1)), whenDone = WhenDone.STAY)
    private val wardC = DisinfectionTask("c", "Ward C", listOf(TaskStop("Bed 1", 1)), whenDone = WhenDone.STAY)
    private val kept = DisinfectionTask("kept", "Kept on the robot", listOf(TaskStop("Bed 3", 2)), whenDone = WhenDone.STAY)

    private fun replace(list: List<DisinfectionTask>, rev: String?, name: String? = null) =
        """{"routines":${DisinfectionTask.listToJson(list)},"rev":${rev?.let { "\"$it\"" } ?: "null"}""" +
            (name?.let { ""","name":"$it"""" } ?: "") + "}"

    // ---- in virtual time: the agent on a Sim, the API called directly with each phone's token

    private class Robot {
        val sim = Sim(nav = SimNav(), tasksUnlocked = true, taskStore = MemoryTaskStore()).started().also { it.run(2500) }
        val api = Api({ block -> block(sim.agent) }, { sim.now }, { 0L }, "test")
        val task get() = sim.agent.task
        fun call(method: String, path: String, body: String = "", token: String? = null) = api.handle(method, path, body, token)
        fun state(token: String? = null) = Json.parseOrNull(call("GET", "/v1/state", token = token).json) as Map<*, *>
        fun routinesState(token: String? = null) = state(token)["routines"] as Map<*, *>
        fun saved() = task.routines.map { it.name }
        fun phone(token: String) = task.phones.of(PhoneRoutines.keyOf(token, null))
    }

    @Test fun aPhonesListIsHeldApartAndNeverReplacesTheSavedOnes() {
        val r = Robot()
        r.task.saveRoutine(kept)
        assertEquals(200, r.call("POST", "/v1/routines/replace", replace(listOf(wardA, wardB), "phone1-rev", "Ward phone"), "tok-1").code)
        assertEquals("the robot's own list is untouched", listOf("Kept on the robot"), r.saved())
        assertEquals(listOf("Ward A", "Ward B"), r.phone("tok-1")!!.routines.map { it.name })
        assertEquals("On Ward phone", r.phone("tok-1")!!.label)

        val st = r.routinesState("tok-1")
        assertEquals("the phone sees its own list's rev", "phone1-rev", st["rev"])
        assertEquals(1L, (st["count"] as Number).toLong())
        assertEquals(1L, (st["saved"] as Number).toLong())
        val phones = st["phones"] as List<*>
        val mine = phones.single() as Map<*, *>
        assertEquals("Ward phone", mine["name"]); assertEquals(true, mine["mine"]); assertEquals(2L, (mine["count"] as Number).toLong())
        assertNull("another phone has no list here", r.routinesState("tok-2")["rev"])
        assertEquals(false, ((r.routinesState("tok-2")["phones"] as List<*>).single() as Map<*, *>)["mine"])

        // Both lists, whole, in GET /v1/routines; the saved ones under the old name.
        val all = Json.parseOrNull(r.call("GET", "/v1/routines", token = "tok-1").json) as Map<*, *>
        assertEquals(listOf("Kept on the robot"), (all["routines"] as List<*>).map { (it as Map<*, *>)["name"] })
        val p = (all["phones"] as List<*>).single() as Map<*, *>
        assertEquals(listOf("Ward A", "Ward B"), (p["routines"] as List<*>).map { (it as Map<*, *>)["name"] })
    }

    @Test fun aPhoneThatSendsAgainReplacesOnlyItsOwnList() {
        val r = Robot()
        r.task.saveRoutine(kept)
        r.call("POST", "/v1/routines/replace", replace(listOf(wardA, wardB), "r1", "Phone 1"), "tok-1")
        r.sim.run(100)
        r.call("POST", "/v1/routines/replace", replace(listOf(wardC), "r2", "Phone 2"), "tok-2")
        r.sim.run(100)
        // Phone 1 connects again with a changed list.
        r.call("POST", "/v1/routines/replace", replace(listOf(wardB), "r1b"), "tok-1")
        assertEquals(listOf("Ward B"), r.phone("tok-1")!!.routines.map { it.name })
        assertEquals("a name once given stays", "On Phone 1", r.phone("tok-1")!!.label)
        assertEquals(listOf("Ward C"), r.phone("tok-2")!!.routines.map { it.name })
        assertEquals("r1b", r.routinesState("tok-1")["rev"])
        assertEquals("r2", r.routinesState("tok-2")["rev"])
        assertEquals(listOf("Kept on the robot"), r.saved())
        assertEquals("newest first", listOf("Phone 2", "Phone 1"), r.task.phones.lists.map { it.name })
    }

    @Test fun aPhonesListGoesWhenThePhoneDoesAndComesBackWithIt() {
        val r = Robot()
        r.task.saveRoutine(kept)
        r.call("POST", "/v1/routines/replace", replace(listOf(wardA), "r1"), "tok-1")
        // Reading the state keeps it, however long.
        repeat(4) { r.sim.run(20_000); r.call("GET", "/v1/state", token = "tok-1") }
        assertNotNull("still connected", r.phone("tok-1"))
        // Another phone's calls don't keep this one's list.
        r.sim.run(r.sim.agent.t.phoneRoutinesKeepMs - 5_000) { r.call("GET", "/v1/state", token = "tok-2") }
        assertNotNull(r.phone("tok-1"))
        r.sim.run(5_000) { r.call("GET", "/v1/state", token = "tok-2") }
        assertNull("gone with its phone", r.phone("tok-1"))
        assertNull(r.routinesState("tok-1")["rev"])
        assertTrue((r.routinesState()["phones"] as List<*>).isEmpty())
        assertEquals("the robot's own list stays", listOf("Kept on the robot"), r.saved())

        // Back: its list again.
        r.call("POST", "/v1/routines/replace", replace(listOf(wardA, wardC), "r2"), "tok-1")
        assertEquals(listOf("Ward A", "Ward C"), r.phone("tok-1")!!.routines.map { it.name })
    }

    @Test fun badEntriesAreLeftOutAndSaveAndDeleteActOnlyOnTheRobotsList() {
        val r = Robot()
        val nameless = DisinfectionTask("x", "", listOf(TaskStop("Bed 1", 1)))
        r.call("POST", "/v1/routines/replace", replace(listOf(wardA, nameless, wardA), "r1"), "tok-1")
        assertEquals(listOf("Ward A"), r.phone("tok-1")!!.routines.map { it.name })
        assertEquals(400, r.call("POST", "/v1/routines/replace", """{"rev":"r2"}""", "tok-1").code)

        // Saved deliberately to the robot: in its own list, and the phone's stays as it was.
        assertEquals(200, r.call("POST", "/v1/routines/save", """{"task":${DisinfectionTask.toJson(wardB)}}""", "tok-1").code)
        assertEquals(listOf("Ward B"), r.saved())
        assertEquals("r1", r.routinesState("tok-1")["rev"])
        assertEquals("not on the robot's list", 409, r.call("POST", "/v1/routines/delete", """{"id":"a"}""", "tok-1").code)
        assertEquals(listOf("Ward A"), r.phone("tok-1")!!.routines.map { it.name })
        assertEquals(200, r.call("POST", "/v1/routines/delete", """{"id":"b"}""", "tok-1").code)
        assertTrue(r.saved().isEmpty())
    }

    @Test fun aPhonesRoutineStartsFromTheRobotsScreenLikeASavedOne() {
        val r = Robot()
        r.call("POST", "/v1/routines/replace", replace(listOf(wardA), "r1", "Ward phone"), "tok-1")
        val key = PhoneRoutines.keyOf("tok-1", null)
        val missing = r.sim.agent.startLocalRoutine("a", SimNav.TASK_POINTS, "charging_pile", "req-0", r.sim.now)
        assertFalse("not saved on the robot", missing.accepted)
        val d = r.sim.agent.startLocalRoutine("a", SimNav.TASK_POINTS, "charging_pile", "req-1", r.sim.now, phone = key)
        assertTrue(d.reasons.joinToString(), d.accepted)
        assertEquals(Agent.LOCAL_CONTROLLER, r.task.controller)
        assertEquals("Ward A", r.task.run!!.task.name)

        // The phone goes: the routine carries on, held by the robot.
        r.sim.run(r.sim.agent.t.phoneRoutinesKeepMs + 1_000)
        assertNull(r.phone("tok-1"))
        assertNotNull(r.task.run)
        r.sim.agent.stop("Stopped on robot", r.sim.now)
        assertNull(r.task.run)
        assertTrue("never saved", r.saved().isEmpty())
    }

    @Test fun aPhoneThatLeftCanNoLongerHaveItsRoutineStarted() {
        val r = Robot()
        r.call("POST", "/v1/routines/replace", replace(listOf(wardA), "r1"), "tok-1")
        val key = PhoneRoutines.keyOf("tok-1", null)
        r.sim.run(r.sim.agent.t.phoneRoutinesKeepMs + 1_000)
        val d = r.sim.agent.startLocalRoutine("a", SimNav.TASK_POINTS, "charging_pile", "req-1", r.sim.now, phone = key)
        assertFalse(d.accepted)
        assertTrue(d.reasons.single(), d.reasons.single().contains("no longer on the phone"))
    }

    @Test fun thePhoneCanStartItsOwnHandedOverRoutineById() {
        val r = Robot()
        r.call("POST", "/v1/routines/replace", replace(listOf(wardA), "r1"), "tok-1")
        val points = SimNav.TASK_POINTS.joinToString(",", "[", "]") { """{"name":"${it.name}","x":${it.x},"y":${it.y}}""" }
        val reply = r.call("POST", "/v1/task/start", """{"id":"a","points":$points,"pile":"charging_pile","requestId":"r1","controller":"phone"}""", "tok-1")
        assertEquals(reply.json, 200, reply.code)
        r.call("POST", "/v1/stop", "{}")
    }

    @Test fun atMostFourPhonesTheQuietestGoingFirst() {
        val p = PhoneRoutines(30_000)
        for (i in 1..5) p.replace("k$i", "P$i", null, listOf(wardA), "r$i", now = i * 1_000L)
        assertEquals(listOf("P5", "P4", "P3", "P2"), p.lists.map { it.name })
        assertEquals("On the connected phone", p.replace("k9", " ", null, listOf(wardA), null, 9_000).label)
    }

    // ---- over HTTP: a phone without a token is told apart by its address

    private fun call(port: Int, method: String, path: String, body: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        return code to ((if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "")
    }

    @Test fun overTheNetworkAPhoneWithoutATokenIsItsAddress() {
        FakeAgent(port = 0, nav = true, speed = 25, say = {}).use { f ->
            assertEquals(200, call(f.port, "POST", "/v1/routines/replace", replace(listOf(wardA, wardB), "phone1-rev")).first)
            val st = (Json.parseOrNull(call(f.port, "GET", "/v1/state").second) as Map<*, *>)["routines"] as Map<*, *>
            assertEquals("phone1-rev", st["rev"])
            assertEquals(0L, (st["count"] as Number).toLong())
            synchronized(f.lock) {
                assertTrue(f.sim.agent.task.routines.isEmpty())
                assertEquals(listOf("Ward A", "Ward B"), f.sim.agent.task.phones.of(PhoneRoutines.keyOf(null, "127.0.0.1"))!!.routines.map { it.name })
            }
        }
    }
}
