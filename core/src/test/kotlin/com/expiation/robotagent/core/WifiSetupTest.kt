package com.expiation.robotagent.core

import org.junit.Assert.*
import org.junit.Test

/** R15, Wi-Fi setup, against the simulated base. The network and password are made up. */
class WifiSetupTest {
    private val ssid = "WardNet"
    private val pwd = "correct-horse-42"
    private val joinedHead = WifiSetup.Head(true, "Joined", ssid = ssid, ip = "192.168.0.148")

    private fun Sim.wifi() = agent.wifi
    private fun Sim.joining(ssid: String = this@WifiSetupTest.ssid): Sim { assertNull(wifi().start(ssid, pwd, now)); return this }
    private fun Sim.report() = (wifi().state as WifiSetup.State.Done).report

    @Test fun headThenNavigationComputerThenSameNetwork() {
        val s = Sim().started().joining()
        assertTrue("nothing to the navigation computer before the head unit joined", s.sent.none { it.second is WifiJoin })
        s.wifi().headDone(joinedHead, s.now)
        val join = s.sent.single { it.second is WifiJoin }.second
        assertEquals("wifi[ssid $ssid;pwd $pwd]", join.text)
        s.run(500)
        s.feed("wifi:connecting")
        s.feed("wifi:connect success")
        assertEquals(Cmd.IP_REQUEST, s.cmds().last())
        s.feed("ip:$ssid:192.168.0.115")
        val r = s.report()
        assertEquals(true, r.head.ok); assertEquals(true, r.navOk); assertEquals(true, r.sameNetwork)
        assertNull(r.note)
        assertEquals("""{"state":"done","headOk":true,"navOk":true,"sameNetwork":true}""", s.wifi().toJson())
    }

    @Test fun headFailureSendsNothingToTheNavigationComputer() {
        val s = Sim().started().joining()
        s.wifi().headDone(WifiSetup.Head(false, "Android refused to add the network"), s.now)
        s.run(1_000)
        assertTrue(s.sent.none { it.second is WifiJoin })
        assertNull(s.report().navOk)
        assertEquals("Not sent: the head unit didn't join", s.report().navDetail)
    }

    @Test fun navigationComputerFailsOrSaysNothing() {
        val a = Sim().started().joining()
        a.wifi().headDone(joinedHead, a.now)
        a.feed("wifi:connect fail")
        assertEquals(false, a.report().navOk)

        val b = Sim().started().joining()
        b.wifi().headDone(joinedHead, b.now)
        b.run(Tuning().wifiNavTimeoutMs + 500)
        assertEquals("No answer from the navigation computer", b.report().navDetail)
    }

    @Test fun differentNetworksAreReported() {
        val s = Sim().started().joining()
        s.wifi().headDone(joinedHead, s.now)
        s.feed("wifi:connect success")
        s.feed("ip:OldNet:10.0.0.7")
        assertEquals(false, s.report().sameNetwork)
        assertEquals("Different networks: the phone can't reach both", s.report().note)
    }

    @Test fun unreadableHeadNetworkIsNotCalledTheSame() {
        val s = Sim().started().joining()
        s.wifi().headDone(WifiSetup.Head(true, "Joined", ssid = null, ip = "192.168.0.148"), s.now)
        s.feed("wifi:connect success")
        s.feed("ip:$ssid:192.168.0.115")
        assertNull(s.report().sameNetwork)
        assertEquals("Couldn't read the head unit's network name", s.report().note)
    }

    @Test fun anAbandonedHeadJoinTimesOutAndSendsNothing() {
        val s = Sim().started().joining()
        s.run(Tuning().wifiHeadTimeoutMs + 500)
        assertEquals(false, s.report().head.ok)
        assertTrue(s.sent.none { it.second is WifiJoin })
        assertNull(s.wifi().start(ssid, pwd, s.now))
    }

    @Test fun readBackIsRetriedThenGivenUp() {
        val s = Sim().started().joining()
        s.wifi().headDone(joinedHead, s.now)
        s.feed("wifi:connect success")
        s.clearSent()
        s.run(Tuning().wifiCheckTimeoutMs + 500)
        assertTrue(s.count(Cmd.IP_REQUEST) >= 3)
        assertNull(s.report().sameNetwork)
    }

    @Test fun thePasswordNeverReachesTheLogOrThePhone() {
        val s = Sim().started().joining()
        s.wifi().headDone(joinedHead, s.now)
        s.feed("wifi:connect success")
        s.feed("ip:$ssid:192.168.0.115")
        s.run(1_000)
        val lines = s.agent.logLines().map { it.text }
        assertTrue("the send is logged", lines.any { it.startsWith("wifi[") })
        for (l in lines) {
            assertFalse(l, pwd in l)
            assertFalse("network names are hidden too: $l", ssid in l)
        }
        val json = s.agent.snapshot(s.now, 0).toJson()
        assertFalse(pwd in json); assertFalse(ssid in json)
        val join = s.sent.single { it.second is WifiJoin }.second
        assertFalse(pwd in join.toString()); assertFalse(pwd in join.shown)
    }

    @Test fun maskCoversTheWifiFrame() {
        val frame = "wifi[ssid $ssid;pwd $pwd]"
        val masked = Messages.mask(frame)
        assertEquals("wifi[…", masked)
        assertFalse(pwd in masked)
        assertEquals("wifi:…", Messages.mask("wifi:connect success"))
        assertEquals("ip:…", Messages.mask("ip:$ssid:192.168.0.115"))
    }

    @Test fun onlyWhatTheFrameCanCarry() {
        assertNull(WifiJoin.problem("Ward Net 2", "abcdefgh"))
        assertNotNull(WifiJoin.problem("", "abcdefgh"))
        assertNotNull(WifiJoin.problem("Ward", "short"))
        assertNotNull(WifiJoin.problem("Ward", "x".repeat(64)))
        assertNotNull(WifiJoin.problem("Ward", "abc;defgh"))
        assertNotNull(WifiJoin.problem("Ward]", "abcdefgh"))
        assertNotNull(WifiJoin.problem("Wärd", "abcdefgh"))
        assertNotNull(WifiJoin.problem("x".repeat(33), "abcdefgh"))
        val s = Sim().started()
        assertNotNull(s.wifi().start("Ward", "abc]defgh", s.now))
        assertEquals(WifiSetup.State.Idle, s.wifi().state)
        s.joining()
        assertEquals("Wi-Fi setup is already running", s.wifi().start(ssid, pwd, s.now))
    }

    @Test fun hotspotNamesGiveActionableValidationBeforeJoining() {
        assertTrue(WifiJoin.problem("Æhils",pwd)!!.contains("plain letters"))
        assertTrue(WifiJoin.problem("Evan’s iPhone",pwd)!!.contains("plain letters"))
        assertNull(WifiJoin.problem("Evan's iPhone",pwd))
        assertNull(WifiJoin.problem("RobotSetup",pwd))
        val s=Sim().started()
        assertNotNull(s.wifi().start("Æhils",pwd,s.now))
        assertEquals(WifiSetup.State.Idle,s.wifi().state)
        assertTrue(s.sent.none {it.second is WifiJoin})
    }

    @Test fun siteGuestNetworkUsesActualPrefixInsteadOfAssuming24() {
        val s=Sim().started().joining()
        s.wifi().headDone(joinedHead.copy(ip="192.168.49.188",prefixLength=22),s.now)
        s.feed("wifi:connect success")
        s.feed("ip:$ssid:192.168.48.26")
        assertEquals(true,s.report().sameNetwork)
        assertNull(s.report().note)
        assertEquals(true,WifiSetup.sameSubnet("192.168.49.188","192.168.48.26",22))
        assertEquals(false,WifiSetup.sameSubnet("192.168.49.188","192.168.52.26",22))
        assertNull(WifiSetup.sameSubnet("192.168.49.188","192.168.48.26",null))
    }

    @Test fun ipRepliesParse() {
        assertEquals("WardNet" to "192.168.0.115", WifiSetup.parseIp("ip:WardNet:192.168.0.115"))
        assertEquals("a:b" to "10.0.0.2", WifiSetup.parseIp("ip:a:b:10.0.0.2"))
        assertEquals(null to "10.0.0.2", WifiSetup.parseIp("ip:10.0.0.2"))
        assertNull(WifiSetup.parseIp("ipx"))
        val s = Sim().started()
        s.feed("ip:WardNet:192.168.0.115")
        assertEquals("WardNet", s.agent.rosSsid)
        assertEquals("192.168.0.115", s.agent.rosIp)
    }

    @Test fun pinGate() {
        var now = 0L
        var hash: String? = null
        val g = PinGate(Tuning(), { hash }, { now })
        assertEquals("no PIN set: setup stays shut", PinGate.Result.NotSet, g.check("0000"))
        // Same as `printf 'robotagent-pin:4821' | shasum -a 256` (tools/agent.sh pin).
        assertEquals("20745f34f9ed24a9c182b3ec7cdf78a016cecf110af467da40bd005403d68dbd", PinGate.hash("4821"))
        hash = PinGate.hash("4821")
        assertEquals(PinGate.Result.Ok, g.check("4821"))
        repeat(4) { assertEquals(PinGate.Result.Wrong(4 - it), g.check("1111")) }
        assertTrue(g.check("1111") is PinGate.Result.LockedOut)
        assertTrue("even the right PIN waits out the lockout", g.check("4821") is PinGate.Result.LockedOut)
        now += Tuning().pinLockoutMs
        assertEquals(PinGate.Result.Ok, g.check("4821"))
        assertTrue(PinGate.validPin("4821")); assertFalse(PinGate.validPin("12")); assertFalse(PinGate.validPin("12a4"))
    }
}
