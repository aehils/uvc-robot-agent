package com.expiation.robotagent.core

/** A fake robot base at the rates measured on 2026-11-05, robot still and docked. */
class Sim(
    t: Tuning = Tuning(), unlocked: Boolean = true, chargeUnlocked: Boolean = false, settings: SettingsStore = MemorySettingsStore(),
    /** A robot that drives (Phase 2). Without one it never moves, whatever it is sent. */
    val nav: SimNav? = null, tasksUnlocked: Boolean = false, taskStore: TaskStore = MemoryTaskStore(),
    /** Also gets every command and STOP, as the app's serial queue would ([WriteQueue]). */
    tap: Wire? = null,
) {
    val sent = ArrayList<Pair<Long, Out>>()
    var now = 1_000_000L
    val agent = Agent(t, object : Wire {
        override fun send(cmd: Out) { sent += now to cmd; nav?.onSent(cmd); tap?.send(cmd) }
        override fun stopped() { tap?.stopped() }
    }, lampsUnlocked = unlocked, chargeUnlocked = chargeUnlocked,
        settingsStore = settings, tasksUnlocked = tasksUnlocked, taskStore = taskStore, wall = { 1_793_000_000_000L + now })
    var core = "core_data{0 0 1 100 2}"
    var boardAlive = true
    var serialAlive = true
    /** False: no `nav:pose` / `nav:time_pose`, everything else still comes (E3). */
    var poseAlive = true
    var x = 1.0
    var y = 2.0

    init { nav?.sim = this }

    /** Rewrites core_data{bumper cliff button battery charger}: any field left null stays as it is. */
    fun setCore(battery: Int? = null, charger: Int? = null, button: Int? = null) {
        val f = core.substringAfter('{').substringBefore('}').trim().split(' ').toMutableList()
        button?.let { f[2] = "$it" }; battery?.let { f[3] = "$it" }; charger?.let { f[4] = "$it" }
        core = "core_data{${f.joinToString(" ")}}"
    }
    val battery: Int get() = core.substringAfter('{').substringBefore('}').trim().split(' ')[3].toInt()
    val charging: Boolean get() = core.substringAfter('{').substringBefore('}').trim().split(' ')[4] == "2"

    /** Advance time in 100 ms steps, sending steady streams and ticking the agent. */
    fun run(ms: Long, each: (Long) -> Unit = {}) {
        var left = ms
        while (left > 0) {
            now += 100
            left -= 100
            val step = now / 100
            nav?.step()
            if (serialAlive) {
                if (poseAlive) {
                    feed("nav:pose[$x,$y,0.5]")
                    feed("nav:time_pose[$x,$y,0.5,${now / 1000.0}]")
                }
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

/**
 * The Sim's base, made to drive: `nav_point[..]` moves the pose toward the point at [speed] and
 * answers `nav_result` as Reeman's SDK documents it (6 taken, 1 set off, 3 at the goal, 4
 * cancelled) [CODE, never yet seen from our robot]. Arriving on [pile] docks it. It answers the
 * person sensor too. Nothing here is a model of the real robot's navigation.
 */
class SimNav(
    val points: Map<String, Pair<Double, Double>> = POINTS,
    val pile: String = "charging_pile",
    var speed: Double = 0.5,
) {
    lateinit var sim: Sim
    /** Trips to these fail, the robot never leaving. */
    val blocked = HashSet<String>()
    /** Trips to these fail once, then go. */
    val blockedOnce = HashSet<String>()
    /** False: no `nav_result` at all, so arrival is known from the pose alone. */
    var navResults = true
    /** True: a nav command does nothing at all, as with a Confirm dialog on the screen. */
    var ignoresTrips = false
    var goal: String? = null; private set
    private val later = ArrayList<Pair<Long, () -> Unit>>()
    private var mileage = 0.0

    fun onSent(cmd: Out) {
        when {
            cmd is NavToPoint -> trip(cmd.point)
            cmd == Cmd.NAV_CANCEL -> goal?.let { g -> goal = null; result(200, "4 0 $g 0 0") }
            cmd == Cmd.DOCK_STOP -> sim.setCore(charger = 0)
            cmd == Cmd.DOCK_START -> {
                val p = points[pile]
                if (p != null && Math.hypot(sim.x - p.first, sim.y - p.second) < 0.5) at(2_000) { sim.setCore(charger = 2) }
            }
            cmd == Cmd.IO_HUMAN_SENSOR -> at(300) { sim.boardAnswersSensor() }
        }
    }

    private fun trip(name: String) {
        if (ignoresTrips) return
        val p = points[name] ?: return result(300, "6 -3 $name 0 0")
        if (name in blocked || blockedOnce.remove(name)) {
            result(300, "6 0 $name 0 0")
            result(3_000, "3 -2 $name 0 0")
            return
        }
        goal = name
        sim.setCore(charger = 0)
        val d = Math.hypot(sim.x - p.first, sim.y - p.second)
        result(300, "6 0 $name %.2f 0".format(d))
        result(500, "1 0 $name %.2f 0".format(d))
    }

    private fun result(ms: Long, body: String) { if (navResults) at(ms) { sim.feed("nav_result{$body}") } }
    private fun at(ms: Long, f: () -> Unit) { later += (sim.now + ms) to f }

    /** Every 100 ms of Sim time. */
    fun step() {
        val due = later.filter { it.first <= sim.now }
        later.removeAll(due)
        due.forEach { it.second() }
        val g = goal ?: return
        val p = points[g]!!
        val dx = p.first - sim.x; val dy = p.second - sim.y
        val d = Math.hypot(dx, dy)
        val stepM = speed * 0.1
        if (d <= stepM) {
            sim.x = p.first; sim.y = p.second
            mileage += d
            goal = null
            result(300, "3 0 $g 0 %.2f".format(mileage))
            if (g == pile) at(1_000) { sim.setCore(charger = 2) }
        } else {
            sim.x += dx / d * stepM; sim.y += dy / d * stepM
            mileage += stepM
        }
    }

    companion object {
        /** The Sim starts docked at (1, 2). */
        val POINTS = mapOf("charging_pile" to (1.0 to 2.0), "Bed 1" to (3.0 to 2.0), "Bed 2" to (3.0 to 4.0), "Bed 3" to (5.0 to 4.0))
        val TASK_POINTS = POINTS.filterKeys { it != "charging_pile" }.map { (n, p) -> TaskPoint(n, p.first, p.second) }
    }
}
