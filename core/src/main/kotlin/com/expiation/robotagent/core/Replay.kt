package com.expiation.robotagent.core

import java.io.File

/**
 * Runs the agent's own logic over a raw capture (p0 rec, or the agent's capture folder)
 * on the laptop. Time comes from nav:time_pose, the only clock in the stream.
 *
 *   ./gradlew -q :core:replay -Pcap=/path/to/cap.bin
 *
 * Prints link health, what the agent would have believed (sensor, faults) and when it
 * changed, and pose jitter while still, to tune [Tuning.motionMetres].
 */
object Replay {
    private val TIME_POSE = Regex("""nav:time_pose\[([-0-9.e]+),([-0-9.e]+),([-0-9.e]+),([0-9.eE+]+)\]""")

    fun run(bytes: ByteArray, t: Tuning = Tuning()): String {
        val out = StringBuilder()
        val agent = Agent(t, Wire { }, lampsUnlocked = true)
        val texts = agent.decoder.feed(bytes)
        out.appendLine("${bytes.size} bytes, ${agent.decoder.good} frames, bad checksum ${agent.decoder.badChecksum}, junk bytes ${agent.decoder.junkBytes}")
        var now: Long? = null
        var t0: Long? = null
        var nextTick = 0L
        var lastFaults = emptySet<String>()
        var lastPerson = false
        var lastMode = SensorTracker.Mode.OFF
        val coreValues = LinkedHashMap<String, Int>()
        val poses = ArrayList<Pair<Long, Msg.Pose>>()
        val kinds = LinkedHashMap<String, Int>()
        fun stamp(ms: Long) = "+%7.1fs".format((ms - (t0 ?: ms)) / 1000.0)
        for (text in texts) {
            TIME_POSE.find(text)?.let { m ->
                val ms = (m.groupValues[4].toDouble() * 1000).toLong()
                if (t0 == null) {
                    t0 = ms; nextTick = ms
                    agent.setSensorManual(true, ms) // so `05` frames count, as if the agent had armed it
                }
                now = maxOf(now ?: ms, ms)
            }
            val n = now ?: continue
            while (nextTick <= n) {
                agent.tick(nextTick)
                val f = agent.faults(nextTick).map { it.name }.toSet() - Fault.LOCKED.name
                if (f != lastFaults) { out.appendLine("${stamp(nextTick)} faults: ${f.sorted().ifEmpty { listOf("none") }.joinToString(" ")}"); lastFaults = f }
                val p = agent.personNow(nextTick)
                if (p != lastPerson) { out.appendLine("${stamp(nextTick)} person ${if (p) "YES" else "no"} (mask %02X)".format(agent.sensor.mask)); lastPerson = p }
                if (agent.sensor.mode != lastMode) { out.appendLine("${stamp(nextTick)} sensor ${agent.sensor.mode}"); lastMode = agent.sensor.mode }
                nextTick += 100
            }
            agent.onText(text, n)
            val k = Messages.kind(text)
            kinds[k] = (kinds[k] ?: 0) + 1
            when (val msg = Messages.parse(text)) {
                is Msg.Core -> coreValues[text] = (coreValues[text] ?: 0) + 1
                is Msg.Pose -> poses += n to msg
                is Msg.Sensor -> out.appendLine("${stamp(n)} sensor frame %02X".format(msg.mask))
                else -> {}
            }
        }
        val span = ((now ?: 0) - (t0 ?: 0)) / 1000.0
        out.appendLine("span %.1f s (navigation clock)".format(span))
        if (span > 0) out.appendLine("rates: " + kinds.entries.sortedByDescending { it.value }.joinToString("  ") { "${it.key} %.1f/s".format(it.value / span) })
        out.appendLine("core_data values: $coreValues")
        // Largest pose change inside any motion window: the jitter floor while still.
        var maxD = 0.0; var maxR = 0.0; var j = 0
        for (i in poses.indices) {
            while (poses[i].first - poses[j].first > t.motionWindowMs) j++
            for (k in j until i) {
                val a = poses[k].second; val b = poses[i].second
                maxD = maxOf(maxD, Math.hypot(a.x - b.x, a.y - b.y))
                var r = Math.abs(a.theta - b.theta) % (2 * Math.PI); if (r > Math.PI) r = 2 * Math.PI - r
                maxR = maxOf(maxR, r)
            }
        }
        out.appendLine("pose change within %d ms: max %.3f m, %.3f rad (moving above %.3f m / %.3f rad)".format(t.motionWindowMs, maxD, maxR, t.motionMetres, t.motionRadians))
        return out.toString()
    }
}

fun main(args: Array<String>) {
    if (args.isEmpty()) { System.err.println("usage: replay <capture.bin.gz | capture.bin>..."); return }
    for (a in args) { println("== $a"); print(Replay.run(Capture.read(File(a)))) }
}
