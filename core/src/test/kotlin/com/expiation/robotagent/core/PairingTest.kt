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

    /** A try a person would make: a second after the last one. The token, or null. */
    private fun Pairing.tryCode(code: String): String? { clock += 1_000; return (pair(code) as? Pairing.Result.Paired)?.token }

    @Test fun codeForToken() {
        val store = MemoryTokenStore()
        val p = pairing(store)
        assertNull("nothing on screen until asked", p.screen())
        assertEquals(p.codeMs, p.ask())
        val code = p.shownCode()!!
        assertTrue(code, Regex("\\d{6}").matches(code))
        assertNull(p.tryCode(if (code == "000000") "000001" else "000000"))
        val token = p.tryCode(code)!!
        assertTrue(Regex("[0-9a-f]{64}").matches(token))
        assertNull("a code is good once", p.screen())
        clock += 1_000
        assertEquals("used, not expired: nothing on the screen", Pairing.Result.Expired, p.pair(code))
        assertTrue(p.valid(token))
        assertFalse(p.valid("nope")); assertFalse(p.valid(null))
        assertEquals("only the hash is kept", listOf(Pairing.hash(token)), store.load())
        assertTrue("survives a restart", pairing(store).valid(token))
    }

    @Test fun askingAgainKeepsTheSameCode() {
        val p = pairing()
        p.ask(); val a = p.shownCode()
        clock += 30_000
        assertEquals("not extended", p.codeMs - 30_000, p.ask())
        assertEquals(a, p.shownCode())
    }

    @Test fun codesLastFiveMinutesThenTheScreenSaysSoUntilRefreshed() {
        val p = pairing()
        assertEquals(300_000, p.codeMs)
        p.ask(); val code = p.shownCode()!!
        clock += p.codeMs - 1
        assertEquals(code, p.shownCode())
        clock += 1
        assertEquals(Pairing.Screen.Expired, p.screen())
        clock += 1_000
        assertEquals(Pairing.Result.Expired, p.pair(code))
        clock += p.expiredShowMs
        assertNull("the expired line goes away by itself", p.screen())
        // Refresh: a new code straight away.
        p.ask()
        assertTrue(p.screen() is Pairing.Screen.Code)
    }

    @Test fun refreshRightAfterExpiryGivesANewCodeAtOnce() {
        val p = pairing()
        p.ask()
        clock += p.codeMs
        assertEquals(Pairing.Screen.Expired, p.screen())
        p.ask()
        val c = p.screen() as Pairing.Screen.Code
        assertEquals("a full five minutes", p.codeMs, c.leftMs)
    }

    @Test fun wrongCodesAreUnlimitedAndNeverLockOut() {
        val p = pairing()
        p.ask(); val code = p.shownCode()!!
        val wrong = if (code == "123456") "654321" else "123456"
        repeat(50) { assertNull(p.tryCode(wrong)) }
        assertEquals("the code still stands", code, p.shownCode())
        assertNotNull(p.tryCode(code))
    }

    @Test fun triesTooCloseTogetherAreTurnedAwayUnchecked() {
        val p = pairing()
        p.ask(); val code = p.shownCode()!!
        clock += 1_000
        assertEquals(Pairing.Result.Wrong, p.pair(if (code == "123456") "654321" else "123456"))
        clock += p.minTryGapMs - 1
        assertEquals("even the right code, too soon", Pairing.Result.TooFast, p.pair(code))
        clock += 1
        assertTrue(p.pair(code) is Pairing.Result.Paired)
    }

    @Test fun clearForgetsEveryPhone() {
        val store = MemoryTokenStore()
        val p = pairing(store)
        p.ask(); val t = p.tryCode(p.shownCode()!!)!!
        p.clear()
        assertFalse(p.valid(t)); assertEquals(0, p.paired()); assertTrue(store.load().isEmpty())
    }

    @Test fun oldestTokensGoFirst() {
        val p = Pairing(MemoryTokenStore(), required = { true }, now = { clock }, maxTokens = 2)
        val tokens = List(3) { p.ask(); p.tryCode(p.shownCode()!!)!! }
        assertFalse(p.valid(tokens[0])); assertTrue(p.valid(tokens[1])); assertTrue(p.valid(tokens[2]))
    }

    @Test fun fileStore() {
        val f = File.createTempFile("tokens", "")
        try {
            val p = pairing(FileTokenStore(f))
            p.ask(); val t = p.tryCode(p.shownCode()!!)!!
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
        val wrong = call(port, "POST", "/v1/pair", """{"code":"x"}""")
        assertEquals(403, wrong.first)
        assertTrue(wrong.second, wrong.second.contains("\"expired\":false"))
        synchronized(lock) { s.run(1_000) }
        val token = Json.field(call(port, "POST", "/v1/pair", """{"code":"$code"}""").second, "token")!!

        assertEquals(200, call(port, "POST", "/v1/lamp/on", on, token).first)
        assertEquals(200, call(port, "POST", "/v1/lease", """{"controller":"p1"}""", token).first)
        assertEquals("pairing while UV may run is refused", 409, call(port, "POST", "/v1/pair", "{}").first)
        synchronized(lock) { s.run(1_000) }
        val gone = call(port, "POST", "/v1/pair", """{"code":"$code"}""")
        assertTrue("a used code: the phone offers a new one", gone.first == 403 && gone.second.contains("\"expired\":true"))

        // STOP and OFF need nothing, from anyone.
        assertEquals(200, call(port, "POST", "/v1/stop", """{"reason":"no token"}""").first)
        synchronized(lock) { assertNull(s.agent.lamp.session) }
        assertEquals(200, call(port, "POST", "/v1/lamp/off", "{}").first)
        assertEquals(200, call(port, "GET", "/v1/state").first)
        assertEquals(200, call(port, "GET", "/v1/info").first)
    }

    @Test fun streamWatchingIsFreeLeasingNeedsAToken() = rig(required = true) { port, s, lock, p ->
        p.ask(); val token = (p.pair(p.shownCode()!!) as Pairing.Result.Paired).token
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
