package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class PairingTest {
    private var clock = 0L
    private fun pairing(store: TokenStore = MemoryTokenStore(), required: Boolean = true) =
        Pairing(store, required = { required }, now = { clock })

    @Test fun codeForToken() {
        val store = MemoryTokenStore()
        val p = pairing(store)
        assertNull("nothing on screen until asked", p.shownCode())
        assertTrue(p.ask() is Pairing.Ask.Showing)
        val code = p.shownCode()!!
        assertTrue(code, Regex("\\d{6}").matches(code))
        assertNull(p.pair(if (code == "000000") "000001" else "000000"))
        val token = p.pair(code)!!
        assertTrue(Regex("[0-9a-f]{64}").matches(token))
        assertNull("a code is good once", p.shownCode())
        assertNull(p.pair(code))
        assertTrue(p.valid(token))
        assertFalse(p.valid("nope")); assertFalse(p.valid(null))
        assertEquals("only the hash is kept", listOf(Pairing.hash(token)), store.load())
        assertTrue("survives a restart", pairing(store).valid(token))
    }

    @Test fun askingAgainKeepsTheSameCode() {
        val p = pairing()
        p.ask(); val a = p.shownCode()
        clock += 30_000
        val again = p.ask() as Pairing.Ask.Showing
        assertEquals(a, p.shownCode())
        assertEquals("not extended", 90_000, again.leftMs)
    }

    @Test fun codesExpire() {
        val p = pairing()
        p.ask(); val code = p.shownCode()!!
        clock += p.codeMs
        assertNull(p.shownCode())
        assertNull(p.pair(code))
    }

    @Test fun wrongCodesKillItAndLockOut() {
        val p = pairing()
        p.ask(); val code = p.shownCode()!!
        val wrong = if (code == "123456") "654321" else "123456"
        repeat(p.maxTries) { assertNull(p.pair(wrong)) }
        assertNull("the code is dead", p.shownCode())
        assertNull(p.pair(code))
        assertTrue(p.ask() is Pairing.Ask.LockedOut)
        clock += p.lockoutMs
        assertTrue(p.ask() is Pairing.Ask.Showing)
    }

    @Test fun clearForgetsEveryPhone() {
        val store = MemoryTokenStore()
        val p = pairing(store)
        p.ask(); val t = p.pair(p.shownCode()!!)!!
        p.clear()
        assertFalse(p.valid(t)); assertEquals(0, p.paired()); assertTrue(store.load().isEmpty())
    }

    @Test fun oldestTokensGoFirst() {
        val p = Pairing(MemoryTokenStore(), required = { true }, now = { clock }, maxTokens = 2)
        val tokens = List(3) { p.ask(); p.pair(p.shownCode()!!)!! }
        assertFalse(p.valid(tokens[0])); assertTrue(p.valid(tokens[1])); assertTrue(p.valid(tokens[2]))
    }

    @Test fun fileStore() {
        val f = File.createTempFile("tokens", "")
        try {
            val p = pairing(FileTokenStore(f))
            p.ask(); val t = p.pair(p.shownCode()!!)!!
            assertFalse("the token itself isn't on disk", f.readText().contains(t))
            assertTrue(pairing(FileTokenStore(f)).valid(t))
        } finally { f.delete() }
    }

    @Test fun notRequiredAllowsAnyone() {
        assertTrue(pairing(required = false).allows(null))
        assertFalse(pairing(required = true).allows(null))
    }

    // ---- Over HTTP and the stream ----

    private fun call(port: Int, method: String, path: String, body: String? = null, token: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        val text = ((if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText()) ?: ""
        return code to text
    }

    private fun rig(required: Boolean, test: (port: Int, s: Sim, lock: Any, p: Pairing) -> Unit) {
        val s = Sim().started()
        val lock = Any()
        val p = Pairing(MemoryTokenStore(), required = { required }, now = { synchronized(lock) { s.now } })
        val api = Api({ block -> synchronized(lock) { block(s.agent) } }, { synchronized(lock) { s.now } }, { 0L }, "test", p)
        val http = MiniHttp(0, api)
        try { test(http.start(), s, lock, p) } finally { http.stop() }
    }

    @Test fun tokensGuardStartingThingsButNeverStopping() = rig(required = true) { port, s, lock, p ->
        assertTrue(call(port, "GET", "/v1/info").second.contains("\"pairingRequired\":true"))
        val on = """{"forMs":60000,"requestId":"a1","controller":"p1"}"""
        val refused = call(port, "POST", "/v1/lamp/on", on)
        assertEquals(401, refused.first)
        assertTrue(refused.second.contains(Api.PAIR_FIRST))
        assertEquals(401, call(port, "POST", "/v1/lease", """{"controller":"p1"}""").first)
        assertEquals(401, call(port, "POST", "/v1/sensor", """{"on":true}""").first)
        assertEquals(401, call(port, "POST", "/v1/settings", "{}").first)
        assertEquals(401, call(port, "POST", "/v1/lamp/on", on, token = "made-up").first)
        synchronized(lock) { assertNull("nothing started", s.agent.lamp.session) }

        assertEquals(200, call(port, "POST", "/v1/pair", "{}").first)
        val code = p.shownCode()!!
        assertFalse("the code isn't in the state", call(port, "GET", "/v1/state").second.contains(code))
        assertEquals(403, call(port, "POST", "/v1/pair", """{"code":"x"}""").first)
        val token = Json.field(call(port, "POST", "/v1/pair", """{"code":"$code"}""").second, "token")!!

        assertEquals(200, call(port, "POST", "/v1/lamp/on", on, token).first)
        assertEquals(200, call(port, "POST", "/v1/lease", """{"controller":"p1"}""", token).first)
        assertEquals("pairing while UV may run is refused", 409, call(port, "POST", "/v1/pair", "{}").first)

        // STOP and OFF need nothing, from anyone.
        assertEquals(200, call(port, "POST", "/v1/stop", """{"reason":"no token"}""").first)
        synchronized(lock) { assertNull(s.agent.lamp.session) }
        assertEquals(200, call(port, "POST", "/v1/lamp/off", "{}").first)
        assertEquals(200, call(port, "GET", "/v1/state").first)
        assertEquals(200, call(port, "GET", "/v1/info").first)
    }

    @Test fun streamWatchingIsFreeLeasingNeedsAToken() = rig(required = true) { port, s, lock, p ->
        p.ask(); val token = p.pair(p.shownCode()!!)!!
        assertEquals(200, call(port, "POST", "/v1/lamp/on", """{"forMs":60000,"requestId":"a1","controller":"p1"}""", token).first)
        WsClient("127.0.0.1", port).use { c ->
            assertEquals(101, c.status)
            assertNotNull("anyone can watch", c.next())
            c.send("""{"lease":"p1"}""")
            val r = c.nextReply()!!
            assertTrue(r, r.contains("\"ok\":false") && r.contains(Api.PAIR_FIRST))
            c.send("""{"lease":"p1","token":"$token"}""")
            assertTrue(c.nextReply()!!.contains("\"ok\":true"))
        }
        WsClient("127.0.0.1", port, token = token).use { c ->
            c.send("""{"lease":"p1"}""")
            assertTrue("token from the upgrade request", c.nextReply()!!.contains("\"ok\":true"))
        }
    }

    @Test fun withoutTheSwitchEverythingWorksAsBefore() = rig(required = false) { port, _, _, _ ->
        assertTrue(call(port, "GET", "/v1/info").second.contains("\"pairingRequired\":false"))
        assertEquals(200, call(port, "POST", "/v1/lamp/on", """{"forMs":60000,"requestId":"a1","controller":"p1"}""").first)
        assertEquals(200, call(port, "POST", "/v1/lease", """{"controller":"p1"}""").first)
        assertEquals(200, call(port, "POST", "/v1/sensor", """{"on":true}""").first)
        WsClient("127.0.0.1", port).use { c ->
            c.send("""{"lease":"p1"}""")
            assertTrue(c.nextReply()!!.contains("\"ok\":true"))
        }
        assertEquals(200, call(port, "POST", "/v1/stop", "{}").first)
    }
}
