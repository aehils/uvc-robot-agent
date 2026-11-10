package com.expiation.robotagent.core

/**
 * Anything the agent can put on the serial line. Fixed commands are [Cmd]; the only ones
 * that carry text are the few templates below ([NavToPoint], [WifiJoin]), each checking
 * its text so nothing else can be smuggled into the frame. There is no free-text send.
 */
sealed interface Out {
    val name: String
    /** The exact frame text. May hold a Wi-Fi password: never log it, log [shown]. */
    val text: String
    /** Safe for logs, the screen and captures. */
    val shown: String
    val bytes: ByteArray
}

/**
 * The fixed commands. Anything new has to be added here, with what is known about it.
 *
 * Never add `208 2 3 4` (lift IO): on 2026-10-06 it lit the UV lamps at once.
 * Any other IO value stays out until it has been sent to an empty room on camera.
 */
enum class Cmd(override val text: String, val note: String) : Out {
    LAMP_OFF("send_to_base[208 6 2 0 50 52 118 0]", "24 V OFF. TESTED"),
    LAMP_ON("send_to_base[208 6 2 1 50 52 118 0]", "24 V ON. LIGHTS THE LAMPS. TESTED 2026-10-06"),
    IO_CLOSE_ALL("send_to_base[208 2 3 0]", "IO mode 0, Reeman's home-screen state. TESTED"),
    IO_HUMAN_SENSOR("send_to_base[208 2 3 3]", "IO mode 3, human sensor. TESTED 2026-11-05: lamps stay off"),
    IP_REQUEST("ip:request", "Reeman's app sends it on start. Read-only. Answer `ip:<ssid>:<address>` [CODE]"),
    HOSTNAME_GET("hostname:get", "Reeman's app sends it on start. Read-only"),
    /** MOVES THE ROBOT. Behind the charge lock. */
    DOCK_START("dock:start", "The docking routine from near the pile; reverses onto it. CODE (RobotActionController.dockStart)"),
    /** Stops a docking routine, and ends charging if docked [CODE]. Sent only to cancel our own trip. */
    DOCK_STOP("dock:stop", "Cancels docking. CODE (RobotActionController.cancelCharge)"),
    /** Stops a navigation trip. Makes the robot safer, so never locked. */
    NAV_CANCEL("nav_cancel", "Cancels navigation. CODE (RobotActionController.cancelNavigation)"),
    ;

    override val shown: String get() = text
    override val bytes: ByteArray by lazy { Frame.encode(text) }

    companion object {
        private val FORBIDDEN = listOf(Regex("""208\s+2\s+3\s+4\b"""))

        /** True if the text must never go on the wire. Checked again at send time. */
        fun forbidden(text: String) = FORBIDDEN.any { it.containsMatchIn(text) }

        init {
            for (c in entries) check(!forbidden(c.text)) { "forbidden command on the allowlist: ${c.name}" }
        }
    }
}

/**
 * MOVES THE ROBOT. `nav_point[<name>]`: drive to a saved point; to a point of type `charge`
 * the robot docks by itself on arrival [CODE: RobotActionController.navigationByPoint].
 * Behind the charge lock. The name is checked so it can't close the bracket early.
 */
class NavToPoint(val point: String) : Out {
    init { require(validPoint(point)) { "not a usable point name" } }
    override val name get() = "NAV_POINT"
    override val text get() = "nav_point[$point]"
    override val shown get() = text
    override val bytes: ByteArray by lazy { Frame.encode(text) }
    override fun equals(other: Any?) = other is NavToPoint && other.point == point
    override fun hashCode() = point.hashCode()
    override fun toString() = text

    companion object {
        fun validPoint(s: String) = s.length in 1..64 && s.all { it in ' '..'~' && it !in "[];,\\" } && s.isNotBlank()
    }
}

/**
 * R15: `wifi[ssid <name>;pwd <password>]` joins the navigation computer to a network [CODE:
 * RobotActionController.connectROSWifi]. Answers `wifi:connect success|fail`, `wifi:connecting`.
 * The password is in [text] only: [shown] and [toString] hide it and the network name.
 */
class WifiJoin(val ssid: String, password: String) : Out {
    private val pwd = password
    init {
        require(problem(ssid, password) == null) { "bad network or password" }
    }
    override val name get() = "WIFI_JOIN"
    override val text get() = "wifi[ssid $ssid;pwd $pwd]"
    override val shown get() = "wifi[…]"
    override val bytes: ByteArray get() = Frame.encode(text)
    override fun toString() = shown

    companion object {
        /**
         * Null if both can go in the frame, else why not, fit to show. Reeman's parser splits on
         * `;` and `]` [CODE, unverified], so neither may contain those. WPA passwords are 8–63
         * printable characters; open networks aren't offered.
         */
        fun problem(ssid: String, password: String): String? = when {
            ssid.isBlank() -> "Choose a network"
            ssid.toByteArray(Charsets.UTF_8).size > 32 -> "Network name too long"
            !ssid.all { it in ' '..'~' } -> "Rename this hotspot using plain letters and numbers, for example RobotSetup. Names with accents, curly apostrophes or emoji cannot be sent to navigation."
            ssid.any { it in "[];" } -> "Rename this hotspot without [ ] or ;, for example RobotSetup."
            password.length !in 8..63 -> "The password must be 8 to 63 characters"
            !password.all { it in ' '..'~' } -> "Passwords with accents or symbols outside plain ASCII can't be sent"
            password.any { it in "[];" } -> "Passwords with [ ] or ; can't be sent to the robot's navigation computer"
            else -> null
        }
    }
}

/** The commands that move the robot. Only the charge trip sends them, and only while unlocked. */
val Out.moves: Boolean get() = this == Cmd.DOCK_START || this is NavToPoint

/** Where commands go. The app writes them to /dev/ttyS5; tests record them. */
fun interface Wire {
    fun send(cmd: Out)

    /** E4: a STOP. Lamp ONs and trips still waiting to be written must now never be ([WriteQueue.stopped]). */
    fun stopped() {}
}
