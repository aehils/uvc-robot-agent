package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

class CommandsTest {
    @Test fun liftIoCanNeverBeSent() {
        assertTrue(Cmd.forbidden("send_to_base[208 2 3 4]"))
        assertTrue(Cmd.forbidden("send_to_base[208  2 3 4 ]"))
        assertFalse(Cmd.forbidden("send_to_base[208 2 3 3]"))
        for (c in Cmd.entries) assertFalse(c.name, Cmd.forbidden(c.text))
    }

    @Test fun onlyKnownIoModesAreOnTheList() {
        val io = Cmd.entries.map { it.text }.filter { it.startsWith("send_to_base[208 2 3 ") }
        assertEquals(setOf("send_to_base[208 2 3 0]", "send_to_base[208 2 3 3]"), io.toSet())
    }

    @Test fun lampFramesAreExactlyTheTestedOnes() {
        assertEquals("send_to_base[208 6 2 0 50 52 118 0]", Cmd.LAMP_OFF.text)
        assertEquals("send_to_base[208 6 2 1 50 52 118 0]", Cmd.LAMP_ON.text)
    }
}
