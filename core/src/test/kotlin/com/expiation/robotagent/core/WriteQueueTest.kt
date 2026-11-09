package com.expiation.robotagent.core

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** E4: an ON or a trip queued before an OFF or STOP is never written after it. */
class WriteQueueTest {
    /**
     * A slow port: every write takes [writeMs], and the first one also waits for [gate], so the
     * test decides exactly what is queued behind it. Records each frame's text.
     */
    private class SlowPort(private val writeMs: Long = 20) : OutputStream() {
        val gate = CountDownLatch(1)
        val firstStarted = CountDownLatch(1)
        val written: MutableList<String> = Collections.synchronizedList(ArrayList())
        private val decoder = FrameDecoder()
        private var first = true
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (first) { first = false; firstStarted.countDown(); gate.await(5, TimeUnit.SECONDS) }
            Thread.sleep(writeMs)
            written += decoder.feed(b, off, len)
        }
    }

    private class Writer(val q: WriteQueue, val port: SlowPort) {
        @Volatile var going = true
        val thread = Thread { while (going) q.writeNext(port, 20) }.apply { isDaemon = true; start() }

        /** Opens the gate and waits for the queue to drain. */
        fun finish(): List<String> {
            port.gate.countDown()
            val until = System.currentTimeMillis() + 10_000
            while (q.size > 0 && System.currentTimeMillis() < until) Thread.sleep(10)
            Thread.sleep(100) // the last write
            going = false
            thread.join(2_000)
            return port.written.toList()
        }
    }

    private val writers = ArrayList<Writer>()
    private fun writer(q: WriteQueue, port: SlowPort = SlowPort()) = Writer(q, port).also { writers += it }
    @After fun tearDown() { writers.forEach { it.going = false; it.port.gate.countDown() } }

    @Test fun anOnAndATripQueuedBeforeAStopAreNeverWritten() {
        val q = WriteQueue()
        val w = writer(q)
        q.offer(Cmd.IO_HUMAN_SENSOR)
        assertTrue(w.port.firstStarted.await(2, TimeUnit.SECONDS)) // the port is busy with it
        q.offer(Cmd.LAMP_ON)
        q.offer(NavToPoint("Bed 1"))
        q.offer(Cmd.DOCK_START)
        // What Agent.stop does: STOP, then OFF (which jumps the queue), then the trip cancels.
        q.stopped()
        q.offer(Cmd.LAMP_OFF)
        q.offer(Cmd.NAV_CANCEL)
        val out = w.finish()
        assertEquals(listOf(Cmd.IO_HUMAN_SENSOR.text, Cmd.LAMP_OFF.text, Cmd.NAV_CANCEL.text), out)
        assertEquals(3, q.dropped)
    }

    @Test fun aLampOffAloneOvertakesAnOnButNotATrip() {
        val q = WriteQueue()
        val w = writer(q)
        q.offer(Cmd.IO_CLOSE_ALL)
        assertTrue(w.port.firstStarted.await(2, TimeUnit.SECONDS))
        q.offer(Cmd.LAMP_ON)
        q.offer(NavToPoint("charging_pile")) // the charge trip: OFF just before, and OFF repeats after
        q.offer(Cmd.LAMP_OFF)
        q.offer(Cmd.LAMP_OFF)
        val out = w.finish()
        assertFalse("the ON never goes out: $out", Cmd.LAMP_ON.text in out)
        assertEquals("the trip still goes, after the OFFs",
            listOf(Cmd.IO_CLOSE_ALL.text, Cmd.LAMP_OFF.text, Cmd.LAMP_OFF.text, "nav_point[charging_pile]"), out)
        assertEquals(1, q.dropped)
    }

    @Test fun commandsQueuedAfterTheStopStillGo() {
        val q = WriteQueue()
        val w = writer(q)
        q.offer(Cmd.IO_CLOSE_ALL)
        assertTrue(w.port.firstStarted.await(2, TimeUnit.SECONDS))
        q.stopped(); q.offer(Cmd.LAMP_OFF)
        q.offer(Cmd.LAMP_ON)              // a new run, after the OFF
        q.offer(NavToPoint("Bed 2"))      // a new trip, after the STOP
        assertEquals(listOf(Cmd.IO_CLOSE_ALL.text, Cmd.LAMP_OFF.text, Cmd.LAMP_ON.text, "nav_point[Bed 2]"), w.finish())
        assertEquals(0, q.dropped)
    }

    @Test fun withNoPortOffIsKeptAndTheRestDropped() {
        val q = WriteQueue()
        q.offer(Cmd.IO_CLOSE_ALL)
        assertEquals(WriteQueue.Result.NO_PORT, q.writeNext(null, 0))
        assertEquals("dropped", 0, q.size)
        q.offer(Cmd.LAMP_OFF)
        assertEquals(WriteQueue.Result.NO_PORT, q.writeNext(null, 0))
        assertEquals("OFF kept for when the port opens", 1, q.size)
        val port = SlowPort(writeMs = 0).apply { gate.countDown() }
        assertEquals(WriteQueue.Result.WRITTEN, q.writeNext(port, 0))
        assertEquals(listOf(Cmd.LAMP_OFF.text), port.written)
    }

    /** The real agent: a STOP during the countdown's end, with the port behind. */
    @Test fun theAgentsStopOvertakesAnOnStillWaitingForTheSlowPort() {
        val q = WriteQueue()
        val w = writer(q, SlowPort(writeMs = 5))
        val s = Sim(tap = object : Wire {
            override fun send(cmd: Out) = q.offer(cmd)
            override fun stopped() = q.stopped()
        }).started()
        assertTrue(w.port.firstStarted.await(2, TimeUnit.SECONDS)) // stuck on the start's OFF
        assertTrue(s.lamp(ms = 60_000, countdown = 5_000).accepted)
        s.boardAnswersSensor()
        s.run(5_200)
        assertTrue("the agent sent ON", s.agent.lamp.state is LampState.On && s.count(Cmd.LAMP_ON) == 1)
        s.agent.stop("Stopped from a phone: test", s.now)
        s.run(2_000) // OFF repeats
        val out = w.finish()
        assertFalse("ON was overtaken by the STOP: $out", Cmd.LAMP_ON.text in out)
        assertTrue(Cmd.LAMP_OFF.text in out)
    }

    @Test fun withoutAStopTheAgentsOnGoesOut() {
        val q = WriteQueue()
        val w = writer(q, SlowPort(writeMs = 5))
        val s = Sim(tap = object : Wire {
            override fun send(cmd: Out) = q.offer(cmd)
            override fun stopped() = q.stopped()
        }).started()
        assertTrue(w.port.firstStarted.await(2, TimeUnit.SECONDS))
        s.lamp(ms = 60_000, countdown = 5_000); s.boardAnswersSensor(); s.run(5_200)
        val out = w.finish()
        assertEquals("the check drops nothing it shouldn't", Cmd.LAMP_ON.text, out.last())
        assertEquals(0, q.dropped)
    }
}
