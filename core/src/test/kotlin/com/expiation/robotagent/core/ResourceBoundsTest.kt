package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.net.Socket
import java.net.SocketException

class ResourceBoundsTest {
    @Test fun logSnapshotsStayStableWhileNewMessagesArrive() {
        val sim = Sim().started()
        val before = sim.agent.logLines()
        val saved = before.toList()
        sim.feed("new_event:test")
        assertEquals(saved, before)
        assertTrue(sim.agent.logLines().any { it.text == "new_event:test" })
    }

    @Test fun slowHttpClientsAreBoundedAndAllCloseOnStop() {
        val sim = Sim().started()
        val lock = Any()
        val api = Api({ block -> synchronized(lock) { block(sim.agent) } }, { sim.now }, { 0 }, "test")
        val http = MiniHttp(0, api)
        val port = http.start()
        val sockets = ArrayList<Socket>()
        try {
            // Four workers and sixteen queued sockets: the next connection must be shed,
            // rather than waiting for a slow client's three-second read timeout.
            repeat(21) {
                sockets += Socket("127.0.0.1", port).apply {
                    soTimeout = 1_500
                    getOutputStream().write("GET /v1/state HTTP/1.1\r\n".toByteArray())
                }
            }
            fun closed(s: Socket): Boolean = try { s.getInputStream().read() == -1 } catch (_: SocketException) { true }
            assertTrue("Overloaded server should close excess clients promptly", closed(sockets.last()))
            http.stop()
            for (s in sockets) assertTrue("Stop must release active and queued clients", closed(s))
        } finally {
            http.stop()
            sockets.forEach { runCatching { it.close() } }
        }
    }
}
