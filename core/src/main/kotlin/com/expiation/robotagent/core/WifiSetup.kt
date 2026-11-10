package com.expiation.robotagent.core

import java.io.File
import java.security.MessageDigest

/**
 * R15: Wi-Fi setup from the robot's screen. The head unit joins first (Android, in the app),
 * then the same network and password go to the navigation computer over serial, then the
 * navigation computer's network is read back (`ip:request`) and compared with the head unit's.
 *
 * If the head unit can't join, nothing is sent to the navigation computer, so a wrong
 * password never strands it off its current network. The password lives only in the pending
 * [WifiJoin] until that is sent; nothing here logs it or the network name.
 */
class WifiSetup(private val t: Tuning, private val wire: Wire) {
    /** The head unit's side, from Android. [ssid] and [ip] as Android reports them, once joined. */
    data class Head(val ok: Boolean, val detail: String, val ssid: String? = null, val ip: String? = null, val prefixLength: Int? = null)

    data class Report(
        val ssid: String,
        val head: Head,
        /** null: not tried. */
        val navOk: Boolean?,
        val navDetail: String,
        val navSsid: String? = null,
        val navIp: String? = null,
        /** null: couldn't tell. */
        val sameNetwork: Boolean? = null,
        val note: String? = null,
    )

    sealed interface State {
        data object Idle : State
        data class HeadJoining(val ssid: String, val since: Long) : State
        data class NavJoining(val ssid: String, val since: Long, val head: Head) : State
        data class Checking(val ssid: String, val since: Long, val head: Head, val askedAt: Long) : State
        data class Done(val report: Report) : State
    }

    var state: State = State.Idle; private set
    private var pending: WifiJoin? = null

    val busy: Boolean get() = state is State.HeadJoining || state is State.NavJoining || state is State.Checking

    /** Null when started (the app now joins the head unit), else why not, fit to show. */
    fun start(ssid: String, password: String, now: Long): String? {
        if (busy) return "Wi-Fi setup is already running"
        WifiJoin.problem(ssid, password)?.let { return it }
        pending = WifiJoin(ssid, password)
        state = State.HeadJoining(ssid, now)
        return null
    }

    /** The app's answer for the head unit. Only then does the navigation computer get the network. */
    fun headDone(head: Head, now: Long) {
        val st = state as? State.HeadJoining ?: return
        val join = pending
        pending = null
        if (!head.ok || join == null) {
            state = State.Done(Report(st.ssid, head, navOk = null, navDetail = "Not sent: the head unit didn't join"))
            return
        }
        wire.send(join)
        state = State.NavJoining(st.ssid, now, head)
    }

    /** Every inbound frame text. Only `wifi:` and `ip:` replies matter here. */
    fun onText(text: String, now: Long) {
        when (val st = state) {
            is State.NavJoining -> if (text.startsWith("wifi:")) {
                val r = text.substringAfter("wifi:").trim().lowercase()
                when {
                    "success" in r -> {
                        wire.send(Cmd.IP_REQUEST)
                        state = State.Checking(st.ssid, now, st.head, now)
                    }
                    "fail" in r -> state = State.Done(Report(st.ssid, st.head, navOk = false,
                        navDetail = "The navigation computer couldn't join. Check the password"))
                    else -> {} // wifi:connecting
                }
            }
            is State.Checking -> parseIp(text)?.let { (ssid, ip) -> state = State.Done(compare(st, ssid, ip)) }
            else -> {}
        }
    }

    fun tick(now: Long) {
        when (val st = state) {
            // The screen was left mid-join, or Android never answered: give up, nothing sent.
            is State.HeadJoining -> if (now - st.since > t.wifiHeadTimeoutMs) headDone(Head(false, "The head unit didn't finish joining"), now)
            is State.NavJoining -> if (now - st.since > t.wifiNavTimeoutMs)
                state = State.Done(Report(st.ssid, st.head, navOk = false, navDetail = "No answer from the navigation computer"))
            is State.Checking -> when {
                now - st.since > t.wifiCheckTimeoutMs -> state = State.Done(Report(st.ssid, st.head, navOk = true,
                    navDetail = "Joined", note = "Couldn't read back the navigation computer's network"))
                now - st.askedAt >= 3_000 -> { wire.send(Cmd.IP_REQUEST); state = st.copy(askedAt = now) }
            }
            else -> {}
        }
    }

    /** Cancel before the navigation computer has the network; after that, only the report is cleared. */
    fun reset() {
        pending = null
        if (state is State.HeadJoining || state is State.Done) state = State.Idle
    }

    private fun compare(st: State.Checking, navSsid: String?, navIp: String?): Report {
        // Android hides the network name without the location permission: then it can't be compared.
        val headSsid = st.head.ssid
        val same = if (navSsid == null || headSsid == null) null else navSsid == headSsid
        val note = when {
            same == false -> "Different networks: the phone can't reach both"
            headSsid == null -> "Couldn't read the head unit's network name"
            navSsid == null -> "The navigation computer didn't say which network it is on"
            sameSubnet(st.head.ip, navIp, st.head.prefixLength) == false ->
                "Same network name, but the addresses look like different subnets"
            else -> null
        }
        return Report(st.ssid, st.head, navOk = true, navDetail = "Joined", navSsid = navSsid, navIp = navIp,
            sameNetwork = same, note = note)
    }

    /** For the phone: no names, no addresses. */
    fun toJson(): String = Json.obj(*fields().toTypedArray())

    /** The setup's part of `wifi` in the state (E10 adds the head unit's signal next to it). */
    fun fields(): List<Pair<String, Any?>> {
        val r = (state as? State.Done)?.report
        val word = when (state) {
            State.Idle -> "idle"
            is State.HeadJoining -> "joining_head"
            is State.NavJoining -> "joining_nav"
            is State.Checking -> "checking"
            is State.Done -> "done"
        }
        return listOf("state" to word, "headOk" to r?.head?.ok, "navOk" to r?.navOk, "sameNetwork" to r?.sameNetwork)
    }

    companion object {
        /** Only compare ranges when Android supplied the actual prefix; never assume /24. */
        internal fun sameSubnet(head:String?,nav:String?,prefix:Int?):Boolean? {
            if(prefix==null || prefix !in 0..32) return null
            fun address(text:String?):Long? {
                val octets=text?.split('.') ?: return null
                if(octets.size!=4) return null
                var value=0L
                for(octet in octets) {
                    val n=octet.toIntOrNull()?.takeIf {it in 0..255} ?: return null
                    value=(value shl 8) or n.toLong()
                }
                return value
            }
            val a=address(head) ?: return null
            val b=address(nav) ?: return null
            val mask=if(prefix==0) 0L else (0xffffffffL shl (32-prefix)) and 0xffffffffL
            return (a and mask)==(b and mask)
        }

        private val IPV4 = Regex("""\b(\d{1,3}\.){3}\d{1,3}\b""")

        /** `ip:<ssid>:<address>` [CODE: RobotActionController.getHostIp] → (ssid, address). */
        fun parseIp(text: String): Pair<String?, String?>? {
            if (!text.startsWith("ip:")) return null
            val body = text.removePrefix("ip:")
            val ip = IPV4.find(body.substringAfterLast(':'))?.value
            val ssid = if (':' in body) body.substringBeforeLast(':').trim().ifEmpty { null } else null
            return ssid to ip
        }
    }
}

/** Where the setup PIN's hash is kept. Set from the laptop (`tools/agent.sh pin`), never shown. */
fun interface PinStore {
    fun hash(): String?
}

class FilePinStore(private val file: File) : PinStore {
    override fun hash(): String? = runCatching { file.readText().trim().lowercase() }.getOrNull()?.takeIf { it.length == 64 }
}

/**
 * The PIN in front of Wi-Fi setup (R15). [Tuning.pinTries] wrong in a row locks it for
 * [Tuning.pinLockoutMs]. With no PIN set, setup stays shut: there is no default PIN.
 */
class PinGate(private val t: Tuning, private val store: PinStore, private val now: () -> Long) {
    sealed interface Result {
        data object Ok : Result
        data object NotSet : Result
        data class Wrong(val triesLeft: Int) : Result
        data class LockedOut(val leftMs: Long) : Result
    }

    private var wrong = 0
    private var lockedUntil = 0L

    val isSet: Boolean get() = store.hash() != null

    @Synchronized fun check(pin: String): Result {
        val h = store.hash() ?: return Result.NotSet
        val n = now()
        if (n < lockedUntil) return Result.LockedOut(lockedUntil - n)
        if (MessageDigest.isEqual(hash(pin).toByteArray(), h.toByteArray())) { wrong = 0; return Result.Ok }
        wrong++
        if (wrong >= t.pinTries) { wrong = 0; lockedUntil = n + t.pinLockoutMs; return Result.LockedOut(t.pinLockoutMs) }
        return Result.Wrong(t.pinTries - wrong)
    }

    companion object {
        /** Same as `tools/agent.sh pin`: SHA-256 of "robotagent-pin:" + the digits, in hex. */
        fun hash(pin: String): String = MessageDigest.getInstance("SHA-256")
            .digest("robotagent-pin:$pin".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        fun validPin(pin: String) = pin.length in 4..8 && pin.all { it in '0'..'9' }
    }
}
