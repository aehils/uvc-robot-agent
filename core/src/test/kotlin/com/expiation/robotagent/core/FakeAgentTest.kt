package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/** The fake agent itself, as the phone and tools/agent.sh will meet it. */
class FakeAgentTest {
    private fun post(port: Int, path: String, body: String, token: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        return code to ((if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "")
    }

    @Test fun streamsAndStopsWithNoTokenWhilePairingIsRequired() {
        val printed = ArrayList<String>()
        FakeAgent(port = 0, requirePairing = true, say = { synchronized(printed) { printed += it } }).use { f ->
            val p = f.port
            assertEquals(401, post(p, "/v1/lamp/on", """{"forMs":60000,"requestId":"a","controller":"laptop"}""").first)

            // Pair the way a person would: ask, read the code off the "screen", send it back.
            assertEquals(200, post(p, "/v1/pair", "{}").first)
            Thread.sleep(300)
            val code = synchronized(printed) { printed.last() }.substringAfterLast(' ')
            val token = Json.field(post(p, "/v1/pair", """{"code":"$code"}""").second, "token")!!
            assertEquals(200, post(p, "/v1/lamp/on", """{"forMs":60000,"requestId":"a","controller":"laptop"}""", token).first)

            WsClient("127.0.0.1", p).use { c ->
                val states = List(5) { c.next()!! }
                assertTrue(states.all { it.contains("\"state\":\"countdown\"") })
                c.send("""{"lease":"laptop","token":"$token"}""")
                assertTrue(c.nextReply()!!.contains("\"ok\":true"))

                assertEquals("STOP needs no token", 200, post(p, "/v1/stop", """{"reason":"no token"}""").first)
                var off = false
                repeat(10) { if (c.next()?.contains("\"state\":\"off\"") == true) off = true }
                assertTrue("the stream shows it off", off)
            }
            synchronized(f.lock) {
                assertNull(f.sim.agent.lamp.session)
                assertEquals("Stopped from a phone: no token", f.sim.agent.lamp.lastOffReason)
            }
        }
    }
}
