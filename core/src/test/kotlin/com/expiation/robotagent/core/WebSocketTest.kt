package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

class WebSocketTest {
    private val mask = byteArrayOf(0x12, 0x34, 0x56, 0x78)

    @Test fun acceptKeyFromTheRfc() {
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WsFrame.accept("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    @Test fun lengthsRoundTripMaskedAndNot() {
        for (n in listOf(0, 1, 125, 126, 127, 65_535, 65_536, 70_000)) {
            val p = ByteArray(n) { (it % 251).toByte() }
            val masked = WsFrame.read(ByteArrayInputStream(WsFrame.encode(WsFrame.TEXT, p, mask)), max = 1 shl 20)
            assertArrayEquals("masked $n", p, masked.payload)
            assertTrue(masked.masked && masked.fin)
            val plain = WsFrame.read(ByteArrayInputStream(WsFrame.encode(WsFrame.BINARY, p)), requireMask = false, max = 1 shl 20)
            assertArrayEquals("plain $n", p, plain.payload)
            assertEquals(WsFrame.BINARY, plain.opcode)
        }
    }

    @Test fun headerBytesAreTheRfcOnes() {
        // RFC 6455 5.7: a single-frame unmasked text message "Hello".
        assertArrayEquals(byteArrayOf(0x81.toByte(), 0x05, 0x48, 0x65, 0x6c, 0x6c, 0x6f), WsFrame.text("Hello"))
        // ...and the masked one, with the RFC's mask.
        val rfc = byteArrayOf(0x81.toByte(), 0x85.toByte(), 0x37, 0xfa.toByte(), 0x21, 0x3d, 0x7f, 0x9f.toByte(), 0x4d, 0x51, 0x58)
        assertEquals("Hello", WsFrame.read(ByteArrayInputStream(rfc)).text)
        assertArrayEquals(rfc, WsFrame.encode(WsFrame.TEXT, "Hello".toByteArray(), byteArrayOf(0x37, 0xfa.toByte(), 0x21, 0x3d)))
    }

    @Test fun badFramesAreRefused() {
        fun code(bytes: ByteArray) = try { WsFrame.read(ByteArrayInputStream(bytes)); -1 } catch (e: WsFrame.ProtocolError) { e.code }
        assertEquals("client must mask", 1002, code(WsFrame.text("hi")))
        assertEquals("too big", 1009, code(WsFrame.encode(WsFrame.TEXT, ByteArray(WsFrame.MAX_IN + 1), mask)))
        assertEquals("reserved bits", 1002, code(byteArrayOf(0xC1.toByte(), 0x80.toByte(), 0, 0, 0, 0)))
        assertEquals("unknown opcode", 1002, code(WsFrame.encode(0x3, ByteArray(0), mask)))
        assertEquals("long control frame", 1002, code(WsFrame.encode(WsFrame.PING, ByteArray(126), mask)))
        assertEquals("fragmented control frame", 1002, code(WsFrame.encode(WsFrame.PING, ByteArray(1), mask, fin = false)))
        try { WsFrame.read(ByteArrayInputStream(byteArrayOf(0x81.toByte()))); fail() } catch (_: EOFException) {}
    }

    @Test fun fragmentsAreJoinedAndPingsInsideAreAnswered() {
        val bytes = WsFrame.encode(WsFrame.TEXT, "{\"lea".toByteArray(), mask, fin = false) +
            WsFrame.encode(WsFrame.PING, "p".toByteArray(), mask) +
            WsFrame.encode(WsFrame.CONT, "se\":\"p1\"}".toByteArray(), mask)
        val controls = ArrayList<Int>()
        val m = WsFrame.readMessage(ByteArrayInputStream(bytes), onControl = { controls += it.opcode })!!
        assertEquals("{\"lease\":\"p1\"}", m.text)
        assertEquals(listOf(WsFrame.PING), controls)
        assertNull("close ends it", WsFrame.readMessage(ByteArrayInputStream(WsFrame.encode(WsFrame.CLOSE, ByteArray(0), mask)), {}))
        try { WsFrame.readMessage(ByteArrayInputStream(WsFrame.encode(WsFrame.CONT, ByteArray(1), mask)), {}); fail() }
        catch (e: WsFrame.ProtocolError) { assertEquals(1002, e.code) }
    }

    // ---- The stream over a real socket ----

    private class Rig(required: Boolean = false) : AutoCloseable {
        val s = Sim().started()
        val lock = Any()
        val pairing = Pairing(MemoryTokenStore(), required = { required }, now = { synchronized(lock) { s.now } })
        val api = Api({ block -> synchronized(lock) { block(s.agent) } }, { synchronized(lock) { s.now } }, { 0L }, "test", pairing)
        val http = MiniHttp(0, api)
        val port = http.start()
        @Volatile private var going = true
        private val ticker = Thread { while (going) { Thread.sleep(100); synchronized(lock) { s.run(100) } } }.apply { isDaemon = true; start() }
        fun client(token: String? = null) = WsClient("127.0.0.1", port, token)
        fun phoneRun(controller: String = "p1") = synchronized(lock) {
            s.agent.requestLamp(60_000, 15_000, Source.PHONE, controller, "r-$controller", s.now).also { s.boardAnswersSensor() }
        }
        override fun close() { going = false; http.stop() }
    }

    @Test fun streamSendsTheStateAboutFiveTimesASecond() = Rig().use { r ->
        r.client().use { c ->
            assertEquals(101, c.status)
            val first = c.next()!!
            for (k in listOf("\"api\":1", "\"lamp\":{", "\"state\":\"off\"", "\"sensor\":{", "\"robot\":{", "\"faults\":[")) assertTrue(k, first.contains(k))
            val t0 = System.nanoTime()
            var n = 0
            while ((System.nanoTime() - t0) / 1_000_000 < 2_000) if (c.next(500) != null) n++
            assertTrue("about 10 in 2 s, got $n", n in 7..12)
        }
    }

    @Test fun leaseOverTheStreamKeepsAPhoneRunAlive() = Rig().use { r ->
        assertTrue(r.phoneRun().accepted)
        r.client().use { c ->
            repeat(5) {
                c.send("""{"lease":"p1"}""")
                val reply = c.nextReply()!!
                assertTrue(reply, reply.contains("\"ok\":true"))
                Thread.sleep(1_500)
            }
            c.send("""{"lease":"p2"}""")
            assertTrue("another phone's lease is refused", c.nextReply()!!.contains("\"ok\":false"))
            synchronized(r.lock) { assertNotNull("7.5 s on stream leases alone: still going", r.s.agent.lamp.session) }
        }
        Thread.sleep(6_000)
        synchronized(r.lock) { assertEquals("Lost the phone: lamps off", r.s.agent.lamp.lastOffReason) }
    }

    @Test fun aPhoneOnTheStreamSeesItsOwnRoutinesAndKeepsThemWhileItWatches() = Rig().use { r ->
        val list = """{"routines":[{"id":"a","name":"Ward A","stops":[{"point":"Bed 1","minutes":1}]}],"rev":"rev-a","name":"Pixel"}"""
        fun post(path: String, body: String, token: String) = (java.net.URL("http://127.0.0.1:${r.port}$path").openConnection() as java.net.HttpURLConnection).run {
            requestMethod = "POST"; doOutput = true; setRequestProperty("Authorization", "Bearer $token")
            outputStream.use { it.write(body.toByteArray()) }; responseCode
        }
        assertEquals(200, post("/v1/routines/replace", list, "tok-a"))
        assertEquals(200, post("/v1/routines/replace", list.replace("rev-a", "rev-b"), "tok-b"))
        r.client("tok-a").use { c ->
            val first = c.next()!!
            assertTrue("this phone's own rev, not the newest phone's: $first", first.contains("\"rev\":\"rev-a\""))
            assertTrue("marked mine", first.contains("\"mine\":true"))
            // 20 s apart twice, 40 s in all since its last HTTP call: the open stream kept its list.
            repeat(2) { synchronized(r.lock) { r.s.run(20_000) }; Thread.sleep(600) }
            synchronized(r.lock) {
                val keys = r.s.agent.task.phones.lists.map { it.key }
                assertTrue("still held while it watches: $keys", PhoneRoutines.keyOf("tok-a", null) in keys)
                assertFalse("the other phone, silent for 40 s, is gone: $keys", PhoneRoutines.keyOf("tok-b", null) in keys)
            }
        }
    }

    @Test fun plainGetOnTheStreamIsRefusedAndHttpStillWorks() = Rig().use { r ->
        val c = java.net.URL("http://127.0.0.1:${r.port}/v1/stream").openConnection() as java.net.HttpURLConnection
        assertEquals(426, c.responseCode)
        val s = java.net.URL("http://127.0.0.1:${r.port}/v1/state").openConnection() as java.net.HttpURLConnection
        assertEquals(200, s.responseCode)
    }

    @Test fun severalWatchersAndASilentOneIsDropped() {
        val states = AtomicInteger()
        val hub = StreamHub(state = { _, _ -> states.incrementAndGet(); """{"api":1}""" }, onMessage = { _, _ -> null },
            pingMs = 300, silentMs = 1_500)
        val server = ServerSocket(0)
        fun pair(answer: Boolean): WsLike {
            val client = Socket("127.0.0.1", server.localPort)
            val side = server.accept()
            assertTrue(hub.adopt(side, side.getInputStream(), null))
            return WsLike(client, answerPings = answer)
        }
        try {
            val good = List(3) { pair(true) }
            pair(false)
            Thread.sleep(3_000)
            assertEquals("the silent one is gone, the others stay", 3, hub.count)
            assertTrue("every good watcher kept getting state: ${good.map { it.texts }}", good.all { it.texts > 10 })
            assertTrue("one state fetch per round, not per watcher: ${states.get()}", states.get() in 10..18)
        } finally {
            hub.stop(); server.close()
        }
    }

    @Test fun aStuckWatcherIsDroppedWithoutHoldingUpTheOthers() {
        val big = "{\"api\":1,\"pad\":\"" + "x".repeat(200_000) + "\"}"
        val hub = StreamHub(state = { _, _ -> big }, onMessage = { _, _ -> null }, stuckMs = 500, silentMs = 60_000, pingMs = 60_000)
        val server = ServerSocket(0)
        try {
            val goodClient = Socket("127.0.0.1", server.localPort); val goodSide = server.accept()
            val stuckClient = Socket().apply { receiveBufferSize = 4_096; connect(java.net.InetSocketAddress("127.0.0.1", server.localPort)) }
            val stuckSide = server.accept().apply { sendBufferSize = 4_096 }
            hub.adopt(goodSide, goodSide.getInputStream(), null)
            hub.adopt(stuckSide, stuckSide.getInputStream(), null)
            val good = WsLike(goodClient)
            WsLike(stuckClient, read = false)
            Thread.sleep(3_000)
            assertEquals("the one that never reads is dropped", 1, hub.count)
            assertTrue("the reading one got ~15 big states meanwhile: ${good.texts}", good.texts >= 8)
            stuckClient.close()
        } finally {
            hub.stop(); server.close()
        }
    }

    @Test fun eachWatcherGetsTheStateForItsOwnTokenAndAddress() {
        val asked = java.util.concurrent.ConcurrentLinkedQueue<Pair<String?, String?>>()
        val hub = StreamHub(state = { token, from -> asked += token to from; """{"for":"$token"}""" }, onMessage = { _, _ -> null },
            pingMs = 300, silentMs = 5_000)
        val server = ServerSocket(0)
        try {
            val clients = listOf("tok-a", "tok-b", null).map { token ->
                val client = Socket("127.0.0.1", server.localPort)
                val side = server.accept()
                assertTrue(hub.adopt(side, side.getInputStream(), token))
                WsLike(client)
            }
            Thread.sleep(1_000)
            assertTrue("every watcher got state", clients.all { it.texts > 2 })
            val seen = asked.toSet()
            assertEquals("one fetch per token and address", setOf("tok-a", "tok-b", null), seen.map { it.first }.toSet())
            assertTrue("with the watcher's address", seen.all { it.second == "127.0.0.1" })
            assertTrue("each watcher read its own: ${clients.map { it.last }}", clients.map { it.last }.toSet() ==
                setOf("""{"for":"tok-a"}""", """{"for":"tok-b"}""", """{"for":"null"}"""))
        } finally {
            hub.stop(); server.close()
        }
    }

    /** A raw client for [StreamHub] tests (no handshake: the hub takes sockets after it). Reads on its own thread. */
    private class WsLike(val s: Socket, @Volatile var answerPings: Boolean = true, read: Boolean = true) {
        @Volatile var texts = 0
        @Volatile var last: String? = null
        init {
            if (read) Thread {
                val input = java.io.BufferedInputStream(s.getInputStream())
                try {
                    while (true) {
                        val f = WsFrame.read(input, requireMask = false, max = 1 shl 20)
                        if (f.opcode == WsFrame.TEXT) { texts++; last = f.text }
                        if (f.opcode == WsFrame.PING && answerPings) synchronized(this) {
                            s.getOutputStream().write(WsFrame.encode(WsFrame.PONG, f.payload, byteArrayOf(1, 2, 3, 4)))
                        }
                        if (f.opcode == WsFrame.CLOSE) break
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
        }
    }
}
