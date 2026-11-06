package com.expiation.robotagent.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ReplayTest {
    @Test fun replaysASyntheticCapture() {
        val b = ByteArrayOutputStream()
        fun f(s: String) = b.write(Frame.encode(s))
        var t = 1_793_449_020.0
        repeat(100) { i ->
            t += 0.1
            f("nav:pose[1.0,2.0,0.5]"); f("nav:time_pose[1.0,2.0,0.5,%.3f]".format(t))
            if (i % 3 == 0) f("base_data:{ D0 02 26 F5 }")
            if (i % 5 == 0) f("core_data{0 0 1 100 2}")
            if (i == 20) f("base_data:{ D0 02 05 00 }")
            if (i == 40) f("base_data:{ D0 02 05 04 }")
            if (i == 41) f("base_data:{ D0 02 05 00 }")
        }
        val r = Replay.run(b.toByteArray())
        assertTrue(r, r.contains("bad checksum 0"))
        assertTrue(r, r.contains("sensor ON"))
        assertTrue(r, r.contains("person YES"))
        assertTrue(r, r.contains("max 0.000 m"))
    }
}
