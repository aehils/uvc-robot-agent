package com.expiation.robotagent.core

/** One inbound frame text, parsed as far as we understand it. */
sealed interface Msg {
    data class Pose(val x: Double, val y: Double, val theta: Double) : Msg
    data class TimePose(val x: Double, val y: Double, val theta: Double, val unixS: Double) : Msg
    /** core_data{bumper cliff button battery charger} [CODE: SDK example]. */
    data class Core(val bumper: Int, val cliff: Int, val button: Int, val battery: Int, val charger: Int) : Msg
    /** Human sensor: `base_data:{ D0 02 05 XX }`, XX a bitmask, sent only on change [TESTED]. */
    data class Sensor(val mask: Int) : Msg
    /** `base_data:{ D0 02 26 F5 }`, about 3/s in every IO mode: the board is alive [TESTED]. */
    data object BoardAlive : Msg
    data class Base(val bytes: List<Int>) : Msg
    data class CheckSensors(val values: List<Int>) : Msg
    data object Misspose : Msg
    data object PowerOff : Msg
    data class Other(val kind: String, val text: String) : Msg
}

object Messages {
    private val KIND = Regex("""[A-Za-z_]+(:[A-Za-z_]+)?""")
    private val NUM = Regex("""-?\d+(\.\d+)?([eE]-?\d+)?""")

    /** Same rule as phase0_tools/frames.py, so counts line up with the laptop tools. */
    fun kind(text: String): String = KIND.find(text)?.takeIf { it.range.first == 0 }?.value ?: text.take(12)

    fun parse(text: String): Msg {
        val k = kind(text)
        return try {
            when (k) {
                "nav:pose" -> nums(text).let { Msg.Pose(it[0], it[1], it[2]) }
                "nav:time_pose" -> nums(text).let { Msg.TimePose(it[0], it[1], it[2], it[3]) }
                "core_data" -> ints(text).let {
                    if (it.size == 5) Msg.Core(it[0], it[1], it[2], it[3], it[4]) else Msg.Other(k, text)
                }
                "base_data" -> base(text)
                "check_sensors" -> Msg.CheckSensors(ints(text))
                "misspose" -> Msg.Misspose
                "power_off" -> Msg.PowerOff
                else -> Msg.Other(k, text)
            }
        } catch (e: RuntimeException) {
            Msg.Other(k, text)
        }
    }

    private fun base(text: String): Msg {
        val inner = text.substringAfter('{', "").substringBefore('}')
        val bytes = inner.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.toInt(16) }
        if (bytes.size == 4 && bytes[0] == 0xD0 && bytes[1] == 0x02) {
            if (bytes[2] == 0x05) return Msg.Sensor(bytes[3])
            if (bytes[2] == 0x26 && bytes[3] == 0xF5) return Msg.BoardAlive
        }
        return Msg.Base(bytes)
    }

    private fun body(text: String): String {
        val open = text.indexOfFirst { it == '[' || it == '{' }
        return if (open < 0) text.substringAfter(':', "") else text.substring(open + 1).trimEnd(']', '}')
    }

    private fun nums(text: String) = NUM.findAll(body(text)).map { it.value.toDouble() }.toList()
    private fun ints(text: String) = body(text).trim().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }.map { it.toInt() }

    /** Hide Wi-Fi names and addresses, as frames.py does, so logs can be shared. */
    fun mask(text: String): String =
        if (text.startsWith("wlan") || text.startsWith("wifi") || text.startsWith("ip")) {
            val i = text.indexOfFirst { it == '[' || it == '{' || it == ':' }
            if (i < 0) text else text.substring(0, i + 1) + "…"
        } else text
}
