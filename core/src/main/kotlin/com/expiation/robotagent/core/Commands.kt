package com.expiation.robotagent.core

/**
 * The only things the agent can ever send on the serial line. There is no way to send
 * free text: anything new has to be added here, with what is known about it.
 *
 * Never add `208 2 3 4` (lift IO): on 2026-10-06 it lit the UV lamps at once.
 * Any other IO value stays out until it has been sent to an empty room on camera.
 */
enum class Cmd(val text: String, val note: String) {
    LAMP_OFF("send_to_base[208 6 2 0 50 52 118 0]", "24 V OFF. TESTED"),
    LAMP_ON("send_to_base[208 6 2 1 50 52 118 0]", "24 V ON. LIGHTS THE LAMPS. TESTED 2026-10-06"),
    IO_CLOSE_ALL("send_to_base[208 2 3 0]", "IO mode 0, Reeman's home-screen state. TESTED"),
    IO_HUMAN_SENSOR("send_to_base[208 2 3 3]", "IO mode 3, human sensor. TESTED 2026-11-05: lamps stay off"),
    IP_REQUEST("ip:request", "Reeman's app sends it on start. Read-only"),
    HOSTNAME_GET("hostname:get", "Reeman's app sends it on start. Read-only"),
    ;

    val bytes: ByteArray by lazy { Frame.encode(text) }

    companion object {
        private val FORBIDDEN = listOf(Regex("""208\s+2\s+3\s+4\b"""))

        /** True if the text must never go on the wire. Checked again at send time. */
        fun forbidden(text: String) = FORBIDDEN.any { it.containsMatchIn(text) }

        init {
            for (c in entries) check(!forbidden(c.text)) { "forbidden command on the allowlist: ${c.name}" }
        }
    }
}

/** Where commands go. The app writes them to /dev/ttyS5; tests record them. */
fun interface Wire {
    fun send(cmd: Cmd)
}
