package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class ApiTest {
    private fun call(port: Int, method: String, path: String, body: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().readText()
        return code to text
    }

    @Test fun endToEndOverHttp() {
        val s = Sim().started()
        val lock = Any()
        val api = Api({ block -> synchronized(lock) { block(s.agent) } }, { s.now }, { 0L }, "test")
        val http = MiniHttp(0, api)
        val port = http.start()
        try {
            val info = call(port, "GET", "/v1/info")
            assertEquals(200, info.first)
            assertTrue("no lamp lock any more, still in the contract", info.second.contains("\"lampsUnlocked\":true"))
            assertTrue(call(port, "GET", "/v1/state").second.contains("\"state\":\"off\""))
            assertEquals(400, call(port, "POST", "/v1/lamp/on", "{}").first)
            val on = call(port, "POST", "/v1/lamp/on", """{"forMs":60000,"requestId":"a1","controller":"p1"}""")
            assertEquals(on.second, 200, on.first)
            assertEquals(409, call(port, "POST", "/v1/lease", """{"controller":"p2"}""").first)
            assertEquals(200, call(port, "POST", "/v1/lease", """{"controller":"p1"}""").first)
            assertEquals(200, call(port, "POST", "/v1/stop", """{"reason":"test"}""").first)
            synchronized(lock) { assertNull(s.agent.lamp.session) }
            assertEquals(404, call(port, "GET", "/nope").first)
        } finally {
            http.stop()
        }
    }

    @Test fun jsonFields() {
        val b = """{"forMs": 1500, "requestId":"a\"b", "on":true, "x":null, "e":""}"""
        assertEquals("1500", Json.field(b, "forMs"))
        assertEquals("a\\\"b", Json.field(b, "requestId"))
        assertEquals("true", Json.field(b, "on"))
        assertNull(Json.field(b, "x"))
        assertEquals("", Json.field(b, "e"))
        assertNull(Json.field(b, "missing"))
    }
}
