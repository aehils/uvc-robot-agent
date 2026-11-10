package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/** E10: the head unit's Wi-Fi in `GET /v1/state` and the stream, under the names the phone reads. */
class HeadWifiTest {
    private fun wifiOf(json: String) = (Json.parse(json) as Map<*, *>)["wifi"] as Map<*, *>

    @Test fun theStateCarriesSignalBandAndWeakNextToTheSetupFields() {
        val s = Sim().started()
        s.agent.onHeadWifi(HeadWifi(rssi = -77, mhz = 5180))
        val w = wifiOf(s.agent.snapshot(s.now, 0).toJson())
        assertEquals(-77L, w["rssi"])
        assertEquals(5180L, w["mhz"])
        assertEquals(true, w["weak"])
        assertEquals("brief C's fields are still there", "idle", w["state"])
        assertTrue(w.containsKey("headOk") && w.containsKey("navOk") && w.containsKey("sameNetwork"))
        assertEquals("nothing else: no network name, no address",
            setOf("state", "headOk", "navOk", "sameNetwork", "rssi", "mhz", "weak"), w.keys)
    }

    @Test fun weakIsAtOrUnderTheTuningLevel() {
        val t = Tuning(wifiWeakRssi = -70)
        assertTrue(HeadWifi(-70, 5180).weak(t))
        assertFalse(HeadWifi(-69, 5180).weak(t))
        assertFalse("unknown isn't weak", HeadWifi(null, null).weak(t))
        val s = Sim(Tuning(wifiWeakRssi = -80)).started()
        s.agent.onHeadWifi(HeadWifi(-77, 5180))
        assertEquals("the agent's own Tuning decides", false, wifiOf(s.agent.snapshot(s.now, 0).toJson())["weak"])
    }

    @Test fun notConnectedIsNullsAndNotWeak() {
        val s = Sim().started()
        val w = wifiOf(s.agent.snapshot(s.now, 0).toJson())
        assertTrue(w.containsKey("rssi") && w["rssi"] == null && w.containsKey("mhz") && w["mhz"] == null)
        assertEquals(false, w["weak"])
    }

    @Test fun androidsPlaceholdersBecomeNull() {
        assertEquals(HeadWifi(), HeadWifi.of(connected = false, rssi = -60, mhz = 5180))
        assertEquals("INVALID_RSSI", HeadWifi(null, 5180), HeadWifi.of(connected = true, rssi = -127, mhz = 5180))
        assertEquals(HeadWifi(-60, null), HeadWifi.of(connected = true, rssi = -60, mhz = -1))
        assertEquals(HeadWifi(-76, 2437), HeadWifi.of(connected = true, rssi = -76, mhz = 2437))
    }

    @Test fun theEngineeringViewLine() {
        assertEquals("-76 dBm · 5 GHz · WEAK", HeadWifi(-76, 5180).shown(weak = true))
        assertEquals("-55 dBm · 2.4 GHz", HeadWifi(-55, 2437).shown(weak = false))
        assertEquals("not connected", HeadWifi().shown(weak = false))
    }

    @Test fun theFakeAgentServesItOverHttpAndTheStream() {
        FakeAgent(port = 0, say = {}, wifi = HeadWifi(-77, 5180)).use { f ->
            val c = URL("http://127.0.0.1:${f.port}/v1/state").openConnection() as HttpURLConnection
            val w = wifiOf(c.inputStream.bufferedReader().readText())
            assertEquals(-77L, w["rssi"]); assertEquals(5180L, w["mhz"]); assertEquals(true, w["weak"])
            WsClient("127.0.0.1", f.port).use { ws ->
                val sw = wifiOf(ws.next()!!)
                assertEquals(-77L, sw["rssi"]); assertEquals(5180L, sw["mhz"]); assertEquals(true, sw["weak"])
            }
        }
        FakeAgent(port = 0, say = {}).use { f ->
            val c = URL("http://127.0.0.1:${f.port}/v1/state").openConnection() as HttpURLConnection
            val w = wifiOf(c.inputStream.bufferedReader().readText())
            assertEquals("the default: a good 5 GHz link", -58L, w["rssi"]); assertEquals(false, w["weak"])
        }
    }
}
