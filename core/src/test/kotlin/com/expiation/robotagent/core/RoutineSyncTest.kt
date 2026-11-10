package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * The phone that connected last hands its routines to the robot (`POST /v1/routines/replace`), so the
 * robot's own screen can start them. The robot keeps one phone's set; the routine under way stays.
 */
class RoutineSyncTest {
    private fun call(port: Int, method: String, path: String, body: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        return code to ((if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "")
    }

    private val wardA = DisinfectionTask("a", "Ward A", listOf(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1)), whenDone = WhenDone.STAY)
    private val wardB = DisinfectionTask("b", "Ward B", listOf(TaskStop("Bed 2", 1)), whenDone = WhenDone.STAY)
    private val wardC = DisinfectionTask("c", "Ward C", listOf(TaskStop("Bed 1", 1)), whenDone = WhenDone.STAY)
    private fun replace(list: List<DisinfectionTask>, rev: String?) =
        """{"routines":${DisinfectionTask.listToJson(list)},"rev":${rev?.let { "\"$it\"" } ?: "null"}}"""

    private fun FakeAgent.saved() = synchronized(lock) { sim.agent.task.routines.map { it.name } }

    private fun stateRoutines(port: Int) = (Json.parseOrNull(call(port, "GET", "/v1/state").second) as Map<*, *>)["routines"] as Map<*, *>

    @Test fun theLastPhonesListReplacesTheOneBeforeAndItsRevShows() {
        FakeAgent(port = 0, nav = true, speed = 25, say = {}).use { f ->
            assertEquals(200, call(f.port, "POST", "/v1/routines/replace", replace(listOf(wardA, wardB), "phone1-rev")).first)
            assertEquals(listOf("Ward A", "Ward B"), f.saved())
            assertEquals("phone1-rev", stateRoutines(f.port)["rev"])
            assertEquals(2L, (stateRoutines(f.port)["count"] as Number).toLong())

            // A second phone connects: its set, and only its set.
            assertEquals(200, call(f.port, "POST", "/v1/routines/replace", replace(listOf(wardC), "phone2-rev")).first)
            assertEquals(listOf("Ward C"), f.saved())
            assertEquals("phone2-rev", stateRoutines(f.port)["rev"])
        }
    }

    @Test fun anyOtherChangeClearsTheRevAndBadEntriesAreLeftOut() {
        FakeAgent(port = 0, nav = true, speed = 25, say = {}).use { f ->
            val nameless = DisinfectionTask("x", "", listOf(TaskStop("Bed 1", 1)))
            call(f.port, "POST", "/v1/routines/replace", replace(listOf(wardA, nameless, wardA), "r1"))
            assertEquals(listOf("Ward A"), f.saved())
            call(f.port, "POST", "/v1/routines/delete", """{"id":"a"}""")
            assertNull(stateRoutines(f.port)["rev"])
            assertEquals(400, call(f.port, "POST", "/v1/routines/replace", """{"rev":"r2"}""").first)
        }
    }

    @Test fun theRoutineUnderWayStaysUntilTheNextList() {
        FakeAgent(port = 0, nav = true, speed = 25, say = {}).use { f ->
            call(f.port, "POST", "/v1/routines/replace", replace(listOf(wardA), "r1"))
            val points = SimNav.TASK_POINTS.joinToString(",", "[", "]") { """{"name":"${it.name}","x":${it.x},"y":${it.y}}""" }
            val (code, body) = call(f.port, "POST", "/v1/task/start", """{"id":"a","points":$points,"pile":"charging_pile","requestId":"r1","controller":"phone"}""")
            assertEquals(body, 200, code)
            call(f.port, "POST", "/v1/routines/replace", replace(listOf(wardB), "r2"))
            assertEquals(listOf("Ward B", "Ward A"), f.saved())
            assertNull("the list isn't the phone's exactly", stateRoutines(f.port)["rev"])
            call(f.port, "POST", "/v1/stop", "{}")
        }
    }
}
