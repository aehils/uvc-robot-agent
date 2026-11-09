package com.expiation.robotagent.core

/** A fake robot base at the rates measured on 2026-11-05, robot still and docked. */
class Sim(t: Tuning = Tuning(), unlocked: Boolean = true, chargeUnlocked: Boolean = false, settings: SettingsStore = MemorySettingsStore()) {
    val sent = ArrayList<Pair<Long, Out>>()
    var now = 1_000_000L
    val agent = Agent(t, Wire { sent += now to it }, lampsUnlocked = unlocked, chargeUnlocked = chargeUnlocked, settingsStore = settings)
    var core = "core_data{0 0 1 100 2}"
    var boardAlive = true
    var serialAlive = true
    var x = 1.0

    /** Advance time in 100 ms steps, sending steady streams and ticking the agent. */
    fun run(ms: Long, each: (Long) -> Unit = {}) {
        var left = ms
        while (left > 0) {
            now += 100
            left -= 100
            val step = now / 100
            if (serialAlive) {
                feed("nav:pose[$x,2.0,0.5]")
                feed("nav:time_pose[$x,2.0,0.5,${now / 1000.0}]")
                if (step % 2 == 0L) feed("imu_angle[0.1]")
                if (step % 5 == 0L) feed(core)
                if (boardAlive && step % 3 == 0L) feed("base_data:{ D0 02 26 F5 }")
                if (step % 50 == 0L) feed("check_sensors{1 1 1 1}")
            }
            each(now)
            agent.tick(now)
        }
    }

    fun feed(text: String) {
        val b = Frame.encode(text)
        agent.onBytes(b, b.size, now)
    }

    fun sensor(mask: Int) = feed("base_data:{ D0 02 05 %02X }".format(mask))

    fun cmds() = sent.map { it.second }
    fun count(c: Out) = sent.count { it.second == c }
    fun clearSent() = sent.clear()

    /** Start the agent and let the streams settle, so link faults clear. */
    fun started(): Sim { agent.start(now); run(1_000); return this }

    fun lamp(ms: Long = 60_000, countdown: Long = 10_000, source: Source = Source.SCREEN, id: String = "r1", phone: String? = null) =
        agent.requestLamp(ms, countdown, source, phone, id, now)

    /** The board answers mode 3 the way it did on day 1. */
    fun boardAnswersSensor() = sensor(0)
}
