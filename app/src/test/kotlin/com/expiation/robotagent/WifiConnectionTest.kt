package com.expiation.robotagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The head unit's Wi-Fi as the robot's menu and settings word it. */
class WifiConnectionTest {
    private val connected = WifiConnection(enabled = true, connected = true, ssid = "Robot network", ip = "192.168.50.10")

    @Test fun unavailableNamesDoNotHideAnEstablishedConnection() {
        val hidden = connected.copy(ssid = null)
        assertEquals("Connected", hidden.status)
        assertEquals("Network name unavailable", hidden.network)
        assertTrue(hidden.hint!!.contains("Manage Wi-Fi"))
        assertEquals("Wi-Fi off", WifiConnection(enabled = false).status)
        assertEquals("Not connected", WifiConnection(enabled = true).status)
        assertEquals("Checking Wi-Fi…", WifiConnection().status)
    }
}
