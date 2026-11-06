package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

class MessagesTest {
    @Test fun dayOneMessages() {
        assertEquals(Msg.Pose(1.5, -2.0, 0.25), Messages.parse("nav:pose[1.5,-2.0,0.25]"))
        assertEquals(1793449020.5, (Messages.parse("nav:time_pose[1,2,3,1793449020.5]") as Msg.TimePose).unixS, 0.0)
        assertEquals(Msg.Core(0, 0, 1, 100, 2), Messages.parse("core_data{0 0 1 100 2}"))
        assertEquals(Msg.Sensor(0x06), Messages.parse("base_data:{ D0 02 05 06 }"))
        assertEquals(Msg.Sensor(0x00), Messages.parse("base_data:{ D0 02 05 00 }"))
        assertEquals(Msg.BoardAlive, Messages.parse("base_data:{ D0 02 26 F5 }"))
        assertEquals(Msg.CheckSensors(listOf(1, 1, 1, 1)), Messages.parse("check_sensors{1 1 1 1}"))
        assertEquals(Msg.Misspose, Messages.parse("misspose"))
        assertEquals(Msg.PowerOff, Messages.parse("power_off"))
        assertTrue(Messages.parse("wheel_status{1 10 0 0 0 31 34 0 0 amps_5.5_3.5N 20221202}") is Msg.Other)
    }

    @Test fun garbageNeverThrows() {
        for (s in listOf("core_data{x}", "nav:pose[]", "base_data:{ ZZ }", "", "{", "nav:time_pose[1,2]"))
            Messages.parse(s)
    }

    @Test fun kindsMatchTheLaptopTool() {
        assertEquals("nav:pose", Messages.kind("nav:pose[1,2,3]"))
        assertEquals("core_data", Messages.kind("core_data{0 0 1 100 2}"))
        assertEquals("base_data", Messages.kind("base_data:{ D0 02 05 00 }"))
    }

    @Test fun wifiIsMasked() {
        assertEquals("wifi:…", Messages.mask("wifi:SiteNet secret"))
        assertEquals("ip:…", Messages.mask("ip:192.168.0.115"))
    }
}
