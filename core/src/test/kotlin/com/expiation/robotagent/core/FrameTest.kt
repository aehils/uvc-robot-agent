package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

class FrameTest {
    @Test fun encodeMatchesTheLaptopTool() {
        // Same as p0.sh's python: AA 54 n text (n ^ every byte)
        val b = Frame.encode("send_to_base[208 2 3 0]")
        assertEquals(0xAA, b[0].toInt() and 0xFF)
        assertEquals(0x54, b[1].toInt() and 0xFF)
        assertEquals(23, b[2].toInt())
        var ck = 23
        for (c in "send_to_base[208 2 3 0]") ck = ck xor c.code
        assertEquals(ck, b.last().toInt() and 0xFF)
    }

    @Test fun decodesAcrossChunksAndJunk() {
        val stream = byteArrayOf(0x00, 0x13, 0xAA.toByte()) + Frame.encode("nav:pose[1,2,3]") +
            byteArrayOf(0x55) + Frame.encode("core_data{0 0 1 100 2}")
        val d = FrameDecoder()
        val got = ArrayList<String>()
        for (b in stream) got += d.feed(byteArrayOf(b))   // one byte at a time
        assertEquals(listOf("nav:pose[1,2,3]", "core_data{0 0 1 100 2}"), got)
        assertEquals(0, d.badChecksum)
        assertEquals(4, d.junkBytes)
    }

    @Test fun badChecksumIsCountedAndSkipped() {
        val bad = Frame.encode("misspose").also { it[it.size - 1] = (it.last() + 1).toByte() }
        val d = FrameDecoder()
        val got = d.feed(bad + Frame.encode("power_off"))
        assertEquals(listOf("power_off"), got)
        assertEquals(1, d.badChecksum)
    }

    @Test fun strippedTopBitShowsAsJunkNotFrames() {
        // Day 1's istrip bug: AA arrived as 2A. Nothing must decode, and it must show in the counts.
        val stripped = Frame.encode("nav:pose[1,2,3]").map { (it.toInt() and 0x7F).toByte() }.toByteArray()
        val d = FrameDecoder()
        assertTrue(d.feed(stripped + stripped).isEmpty())
        assertTrue(d.junkBytes > 20)
    }

    @Test fun type56FramesAreDropped() {
        val f = Frame.encode("x").also { it[1] = 0x56 }
        assertEquals(listOf("y"), FrameDecoder().feed(f + Frame.encode("y")))
    }
}
