package com.expiation.robotagent

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceVolumeTest {
    @Test fun percentToStreamSteps() {
        assertEquals(4, Voice.stepFor(60, 7))     // 4.2
        assertEquals(7, Voice.stepFor(100, 7))
        assertEquals(2, Voice.stepFor(30, 7))     // 2.1: the floor
        assertEquals("never mute", 1, Voice.stepFor(0, 7))
        assertEquals(15, Voice.stepFor(250, 15))
        assertEquals(1, Voice.stepFor(50, 0))
    }
}
