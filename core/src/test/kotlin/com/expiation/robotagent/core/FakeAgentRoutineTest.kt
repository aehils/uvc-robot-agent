package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * Brief D's dry run: the fake agent runs a routine over HTTP against the simulated robot, with the
 * phone gone mid-routine. Sim time runs 25× real time. Nothing here reaches a real robot.
 */
class FakeAgentRoutineTest {
    private val speed = 25

    private fun call(port: Int, method: String, path: String, body: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        return code to ((if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "")
    }

    private val points = SimNav.TASK_POINTS.joinToString(",", "[", "]") { """{"name":"${it.name}","x":${it.x},"y":${it.y}}""" }
    private val routine = DisinfectionTask("ward", "Ward A", listOf(TaskStop("Bed 1", 1), TaskStop("Bed 2", 1)), whenDone = WhenDone.STAY)

    /** Renews the lease like the phone, about every second of Sim time, until [stop]. */
    private class Phone(val port: Int, val call: (Int, String, String, String?) -> Pair<Int, String>) {
        @Volatile var here = true
        private val t = Thread {
            while (here) {
                runCatching { call(port, "POST", "/v1/lease", """{"controller":"phone"}""") }
                Thread.sleep(40)
            }
        }.apply { isDaemon = true; start() }
        fun leave() { here = false; t.join() }
    }

    private fun <T> FakeAgent.read(f: (Sim) -> T): T = synchronized(lock) { f(sim) }

    /** Waits on the Sim directly: a GET would count as a phone being there (R27). */
    private fun FakeAgent.until(maxSimMs: Long, cond: (Sim) -> Boolean): Long {
        val start = read { it.now }
        while (!read(cond)) {
            check(read { it.now } - start < maxSimMs) { "timed out\n" + read { s -> s.agent.task.events.joinToString("\n") { it.detail } } }
            Thread.sleep(10)
        }
        return read { it.now } - start
    }

    private fun startRoutine(f: FakeAgent): Pair<Int, String> {
        assertEquals(200, call(f.port, "POST", "/v1/routines/save", """{"task":${DisinfectionTask.toJson(routine)}}""").first)
        assertTrue(call(f.port, "GET", "/v1/routines").second.contains("\"name\":\"Ward A\""))
        return call(f.port, "POST", "/v1/task/start",
            """{"id":"ward","points":$points,"pile":"charging_pile","requestId":"r1","controller":"phone"}""")
    }

    @Test fun switchOffAPhoneLostMidRoutineTurnsTheLampsOffAt5s() {
        FakeAgent(port = 0, nav = true, speed = speed, say = {}, t = Tuning(phoneAwayCarriesOn = false)).use { f ->
            val phone = Phone(f.port, ::call)
            assertEquals(200, startRoutine(f).first)
            f.until(120_000) { it.agent.lamp.state is LampState.On }
            phone.leave()
            val lastLease = f.read { it.agent.task.leaseAt!! }
            f.until(10_000) { it.agent.lamp.state !is LampState.On }
            // Polling sees the end of a 2.5 s simulation batch, not the actual OFF instant.
            val offAt = f.read { it.agent.lamp.events.last { e -> e.what == "off" }.at }
            val took = offAt - lastLease
            assertTrue("$took ms from last lease", took in 0..(f.read { it.agent.t.leaseTimeoutMs } + 100))
            val reports = call(f.port, "GET", "/v1/reports").second
            assertTrue(reports, reports.contains("\"reason\":\"Lost the phone: lamps off\""))
            assertTrue(call(f.port, "GET", "/v1/state").second.contains("\"task\":null"))
        }
    }

    @Test fun switchOnTheRoutineFinishesThenTheRobotChargesAfter60s() {
        FakeAgent(port = 0, nav = true, speed = speed, say = {}, t = Tuning(phoneAwayCarriesOn = true)).use { f ->
            val phone = Phone(f.port, ::call)
            assertEquals(200, startRoutine(f).first)
            f.until(120_000) { it.agent.lamp.state is LampState.On }
            phone.leave()
            f.until(10_000) { it.agent.task.awaySince != null }

            // Nothing new without the routine's phone (R25); STOP would still work for anyone.
            val other = call(f.port, "POST", "/v1/lamp/on", """{"forMs":60000,"requestId":"x","controller":"other"}""")
            assertEquals(409, other.first)
            assertTrue(other.second, other.second.contains("A routine is running"))
            assertEquals(409, call(f.port, "POST", "/v1/task/start", """{"id":"ward","requestId":"r2","controller":"other"}""").first)
            assertEquals(400, call(f.port, "POST", "/v1/settings", """{"lowBattery":40,"controller":"other"}""").first)
            assertEquals("only its own phone resumes it", 409,
                call(f.port, "POST", "/v1/task/resume", """{"controller":"other"}""").first)

            f.until(400_000) { it.agent.task.run == null }
            val report = f.read { it.agent.task.lastReport!! }
            assertTrue(report.detail, report.good)
            assertTrue(report.phoneAwayMs > 60_000)
            val ended = f.read { it.now }

            f.until(120_000) { it.agent.charge.state is ChargeController.State.Warning }
            assertTrue(f.read { it.now } - ended >= 60_000)
            assertEquals(listOf(Agent.WAIT_FOR_PHONE), f.read { it.lamp(source = Source.SCREEN, id = "screen").reasons })
            f.until(120_000) { it.charging }
            assertEquals("Docked and charging", f.read { it.agent.charge.lastResult })
        }
    }

    @Test fun pauseAndEndNeedNoTokenButStartDoes() {
        FakeAgent(port = 0, nav = true, speed = speed, say = {}, requirePairing = true).use { f ->
            assertEquals(401, call(f.port, "POST", "/v1/task/start", """{"id":"ward","requestId":"r1","controller":"phone"}""").first)
            assertEquals(401, call(f.port, "POST", "/v1/routines/save", """{"task":${DisinfectionTask.toJson(routine)}}""").first)
            assertEquals(200, call(f.port, "POST", "/v1/task/pause", "{}").first)
            assertEquals(200, call(f.port, "POST", "/v1/task/end", "{}").first)
            assertEquals(200, call(f.port, "GET", "/v1/reports").first)
        }
    }
}
