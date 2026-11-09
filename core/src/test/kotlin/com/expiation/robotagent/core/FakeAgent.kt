package com.expiation.robotagent.core

/**
 * Dry runs of tools/agent.sh and the phone without the robot: the real core logic, HTTP
 * server and stream, fed by [Sim] in real time. Not a robot simulation; enough to exercise
 * the script and the phone's link.
 *
 *   ./gradlew -q :core:fakeAgent                                then   AGENT_NO_ADB=1 tools/agent.sh watch
 *   AGENT_REQUIRE_PAIRING=1 ./gradlew -q :core:fakeAgent        tokens needed, as with files/require_pairing
 *   AGENT_BATTERY=18 AGENT_CHARGE_UNLOCKED=1 ./gradlew -q :core:fakeAgent
 *       off its pile at 18%: idle auto-charge warns, sends the trip, and (the Sim never moves) fails
 *       with "didn't move", as it would on a robot showing a Confirm dialog
 *   AGENT_NAV=1 ./gradlew -q :core:fakeAgent                    Phase 2: a robot that drives, on a small map
 *       (Bed 1, Bed 2, Bed 3, charging_pile), routines and charging unlocked. AGENT_SPEED=10 runs it 10× faster;
 *       AGENT_PHONE_AWAY=0 turns off R28's switch (on by default: a lost phone doesn't stop a routine)
 *
 * The pairing code, which the real robot shows on its screen, is printed here instead.
 */
class FakeAgent(
    port: Int = 8765, requirePairing: Boolean = false, battery: Int? = null, chargeUnlocked: Boolean = false,
    private val say: (String) -> Unit = ::println,
    /** Phase 2: the Sim drives ([SimNav]), routines unlocked. */
    nav: Boolean = false,
    /** Sim ms per real ms. */
    private val speed: Int = 1,
    t: Tuning = Tuning(),
) : AutoCloseable {
    val sim = Sim(t, chargeUnlocked = chargeUnlocked || nav, nav = if (nav) SimNav() else null, tasksUnlocked = nav).started().apply {
        if (battery != null) { core = "core_data{0 0 1 $battery 0}"; x += 4.0; run(1_500) } // off its pile, settled
    }
    val lock = Any()
    val pairing = Pairing(MemoryTokenStore(), required = { requirePairing }, now = { synchronized(lock) { sim.now } })
    val http = MiniHttp(port, Api({ block -> synchronized(lock) { block(sim.agent) } }, { synchronized(lock) { sim.now } },
        { System.currentTimeMillis() }, "fake", pairing))
    val port: Int
    @Volatile private var going = true
    private var lastCode: String? = null

    init {
        // A routine's runs switch the sensor on and off themselves; without one it stays on to watch.
        if (!nav) { sim.agent.setSensorManual(true, sim.now); sim.boardAnswersSensor() }
        this.port = http.start()
        Thread({
            while (going) {
                Thread.sleep(100)
                synchronized(lock) { sim.run(100L * speed) }
                val code = pairing.shownCode()
                if (code != null && code != lastCode) say("robot screen: PAIRING CODE $code")
                lastCode = code
            }
        }, "fake-agent").apply { isDaemon = true }.start()
    }

    override fun close() { going = false; http.stop() }
}

fun main() {
    val required = System.getenv("AGENT_REQUIRE_PAIRING") == "1"
    val battery = System.getenv("AGENT_BATTERY")?.toIntOrNull()
    val nav = System.getenv("AGENT_NAV") == "1"
    FakeAgent(requirePairing = required, battery = battery, chargeUnlocked = System.getenv("AGENT_CHARGE_UNLOCKED") == "1", nav = nav,
        speed = System.getenv("AGENT_SPEED")?.toIntOrNull()?.coerceIn(1, 50) ?: 1,
        t = Tuning(phoneAwayCarriesOn = System.getenv("AGENT_PHONE_AWAY") != "0")) // the default (on); AGENT_PHONE_AWAY=0 for off
    println("fake agent on :8765, pairing ${if (required) "required" else "not required"}, stream at ws://<this Mac>:8765/v1/stream")
    if (nav) println("map points: " + SimNav.TASK_POINTS.joinToString { it.name } + ", pile charging_pile")
    while (true) Thread.sleep(60_000)
}
