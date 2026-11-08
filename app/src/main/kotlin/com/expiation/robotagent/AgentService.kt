package com.expiation.robotagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.expiation.robotagent.core.Agent
import com.expiation.robotagent.core.AgentState
import com.expiation.robotagent.core.Api
import com.expiation.robotagent.core.Cmd
import com.expiation.robotagent.core.FileTokenStore
import com.expiation.robotagent.core.LampState
import com.expiation.robotagent.core.LogLine
import com.expiation.robotagent.core.MiniHttp
import com.expiation.robotagent.core.Pairing
import com.expiation.robotagent.core.Reply
import com.expiation.robotagent.core.Say
import com.expiation.robotagent.core.Source
import com.expiation.robotagent.core.Tuning
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the screen reads, and how it asks the agent to do things. Same process only. */
object AgentHub {
    val state = MutableStateFlow<AgentState?>(null)
    val log = MutableStateFlow<List<LogLine>>(emptyList())
    val link = MutableStateFlow("starting")
    val portCheck = MutableStateFlow("not checked")
    val voiceStatus = MutableStateFlow("starting")
    /** The pairing code to draw on the robot's screen, or null. Never sent to phones. */
    val pairCode = MutableStateFlow<String?>(null)
    /** "required · 2 phones" for the engineering view. */
    val pairingStatus = MutableStateFlow("")
    @Volatile internal var service: AgentService? = null

    fun stop(reason: String) = service?.post { it.stop(reason, SystemClock.elapsedRealtime()) }
    fun sensor(on: Boolean) = service?.post { it.setSensorManual(on, SystemClock.elapsedRealtime()) }
    fun speakTest() = service?.voice?.speak("This is the robot agent speaking. Voice test.")
    /** Engineering view: show a code on the screen for a phone to pair with. */
    fun showPairCode() = service?.pairing?.let { p -> Thread { p.ask() }.start() }
    fun forgetPhones() = service?.pairing?.clear()
    fun screenLamp(seconds: Int) = service?.post {
        it.requestLamp(seconds * 1000L, 15_000, Source.SCREEN, null, UUID.randomUUID().toString(), SystemClock.elapsedRealtime())
    }
}

/**
 * The agent's home: a foreground service that owns the serial line and runs the
 * agent on one thread, ticking every 100 ms (R1, R7).
 */
class AgentService : Service() {
    private val thread = HandlerThread("agent").apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var agent: Agent
    private lateinit var link: SerialLink
    private var http: MiniHttp? = null
    internal lateinit var pairing: Pairing
    private var nsd: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    internal var voice: Voice? = null
    private var lastLampClass: Class<*>? = null
    private var lastSpokeOnAt = 0L
    private var lastLogPush = 0L
    private var lastBeat = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(1, notification())
        installCrashHandler()

        agent = Agent(Tuning(), wire = { cmd -> link.send(cmd); if (cmd == Cmd.LAMP_OFF) httpOffSoon() }, lampsUnlocked = Unlock.isUnlocked(this))
        link = SerialLink(
            path = PORT,
            captureDir = File(getExternalFilesDir(null), "capture"),
            onOpen = { handler.post { agent.start(SystemClock.elapsedRealtime()); AgentHub.portCheck.value = link.portCheck } },
            onBytes = { b, n -> val copy = b.copyOf(n); handler.post { agent.onBytes(copy, n, SystemClock.elapsedRealtime()) } },
            onStatus = { AgentHub.link.value = it },
        )
        link.start()
        pairing = Pairing(FileTokenStore(File(filesDir, "paired_tokens")), required = { RequirePairing.isOn(this) },
            now = { SystemClock.elapsedRealtime() })
        voice = Voice(this) { AgentHub.voiceStatus.value = it }
        handler.post(tick)
        startHttp()
        startService(Intent(this, GuardianService::class.java))
        AgentHub.service = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        // Leaving for any reason: lamps off first.
        SerialLink.writeOffNow(link.rawOut)
        AgentHub.service = null
        http?.stop()
        nsdListener?.let { runCatching { nsd?.unregisterService(it) } }
        voice?.shutdown()
        link.stop()
        Heartbeat.write(this, alive = false, maybeLit = true, rosIp = agent.rosIp)
        thread.quitSafely()
        super.onDestroy()
    }

    fun post(block: (Agent) -> Unit) = handler.post { block(agent) }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            try {
                agent.lampsUnlocked = Unlock.isUnlocked(this@AgentService)
                agent.tick(now)
                speakOnChange(now)
                if (now - lastBeat >= 500) {
                    Heartbeat.write(this@AgentService, alive = true, maybeLit = agent.lamp.maybeLit(now), rosIp = agent.rosIp)
                    lastBeat = now
                }
                AgentHub.state.value = agent.snapshot(now, System.currentTimeMillis())
                AgentHub.pairCode.value = pairing.shownCode()
                if (now - lastLogPush > 500) AgentHub.pairingStatus.value =
                    (if (pairing.required()) "required" else "not required") + " · ${pairing.paired()} phone" + (if (pairing.paired() == 1) "" else "s")
                if (now - lastLogPush > 500) { AgentHub.log.value = agent.logLines(); lastLogPush = now }
            } catch (e: Throwable) {
                Log.e(TAG, "tick failed", e)
                SerialLink.writeOffNow(link.rawOut)
            }
            handler.postDelayed(this, 100)
        }
    }

    /** R13: warnings follow the lamp state. Wording kept in one place, `Say` in core. */
    private fun speakOnChange(now: Long) {
        val st = agent.lamp.state
        val v = voice ?: return
        if (st.javaClass != lastLampClass) {
            val left = (st as? LampState.Countdown)?.let { it.endsAt - now }
            Say.onEnter(st, left, wasRunning = lastLampClass != null)?.let { v.speak(it) }
            if (st is LampState.On) lastSpokeOnAt = now
            lastLampClass = st.javaClass
        } else if (st is LampState.On && now - lastSpokeOnAt > 30_000) {
            v.speak(Say.ON); lastSpokeOnAt = now
        }
    }

    /** "OFF goes every way" (section 6): also over the navigation computer's web API. */
    private var httpOffPending = false
    private fun httpOffSoon() {
        val ip = agent.rosIp ?: return
        if (httpOffPending) return
        httpOffPending = true
        Thread({
            try { RosHttp.lampsOff(ip) } finally { httpOffPending = false }
        }, "http-off").start()
    }

    private fun startHttp() {
        val api = Api(
            onAgent = { block -> onAgentThread(block) },
            now = { SystemClock.elapsedRealtime() },
            wall = { System.currentTimeMillis() },
            version = BuildConfig.VERSION_NAME,
            pairing = pairing,
        )
        try {
            http = MiniHttp(HTTP_PORT, api).also { it.start() }
            registerNsd()
        } catch (e: Throwable) {
            Log.e(TAG, "http failed", e)
            AgentHub.link.value = "phone link failed: ${e.message}"
        }
    }

    private fun onAgentThread(block: (Agent) -> Reply): Reply {
        var r: Reply? = null
        val done = CountDownLatch(1)
        handler.post { try { r = block(agent) } finally { done.countDown() } }
        return if (done.await(2, TimeUnit.SECONDS)) r ?: Reply(500, "{}") else Reply(500, """{"ok":false,"reasons":["agent busy"]}""")
    }

    /** Section 6: `_robotagent._tcp`, with the navigation computer's hostname to match on. */
    private fun registerNsd() {
        val m = getSystemService(Context.NSD_SERVICE) as NsdManager
        nsd = m
        val info = NsdServiceInfo().apply {
            serviceName = "robotagent-" + Build.serialShort()
            serviceType = "_robotagent._tcp"
            port = HTTP_PORT
            setAttribute("api", "1")
        }
        handler.postDelayed({
            agent.rosHostname?.let { info.setAttribute("host", it) }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(s: NsdServiceInfo) {}
                override fun onRegistrationFailed(s: NsdServiceInfo, e: Int) { Log.w(TAG, "nsd failed $e") }
                override fun onServiceUnregistered(s: NsdServiceInfo) {}
                override fun onUnregistrationFailed(s: NsdServiceInfo, e: Int) {}
            }
            nsdListener = l
            runCatching { m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
        }, 3_000) // give hostname:get a moment to answer
    }

    /** R7: a crash sends OFF straight to the port before the process dies. */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            SerialLink.writeOffNow(if (::link.isInitialized) link.rawOut else null)
            runCatching { Heartbeat.write(this, alive = false, maybeLit = true, rosIp = if (::agent.isInitialized) agent.rosIp else null) }
            previous?.uncaughtException(t, e)
        }
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("agent", "Robot Agent", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "agent")
            .setContentTitle("Robot Agent")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val TAG = "AgentService"
        const val PORT = "/dev/ttyS5"
        const val HTTP_PORT = 8765
    }
}

private object Build {
    fun serialShort(): String = (android.os.Build.MODEL ?: "unit").replace(Regex("[^A-Za-z0-9]"), "").take(12)
}

/** Navigation computer's web API, used only to send OFF a second way. */
object RosHttp {
    fun lampsOff(ip: String) {
        try {
            val c = URL("http://$ip/cmd/external_power_supply").openConnection() as HttpURLConnection
            c.connectTimeout = 1_500; c.readTimeout = 1_500
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write("""{"type":"24v","operation":"0"}""".toByteArray()) }
            c.responseCode
            c.disconnect()
        } catch (e: Throwable) {
            Log.w("RosHttp", "http OFF failed: ${e.message}")
        }
    }
}

/**
 * Lamps are locked unless a file exists in the app's files folder. It's deleted on every
 * boot, so an unlock never survives a restart. To unlock for a test (debug build):
 *   adb -s <serial> shell run-as com.expiation.robotagent touch files/lamps_unlocked
 */
object Unlock {
    fun file(c: Context) = File(c.filesDir, "lamps_unlocked")
    fun isUnlocked(c: Context) = file(c).exists()
    fun clear(c: Context) { file(c).delete() }
}

/**
 * Tokens are checked only while this file exists, until the phone supports them (brief B).
 * Unlike the lamp unlock it survives a reboot: it's the safer setting.
 *   on:  adb -s <serial> shell run-as com.expiation.robotagent touch files/require_pairing
 *   off: adb -s <serial> shell run-as com.expiation.robotagent rm files/require_pairing
 */
object RequirePairing {
    fun file(c: Context) = File(c.filesDir, "require_pairing")
    fun isOn(c: Context) = file(c).exists()
}

/** Main process → guardian: "I'm alive" every 500 ms, and whether lamps could be lit. */
object Heartbeat {
    fun file(c: Context) = File(c.filesDir, "heartbeat")
    fun write(c: Context, alive: Boolean, maybeLit: Boolean, rosIp: String?) {
        val f = file(c)
        val tmp = File(f.path + ".tmp")
        tmp.writeText("${SystemClock.elapsedRealtime()} ${if (alive) 1 else 0} ${if (maybeLit) 1 else 0} ${rosIp ?: "-"}")
        tmp.renameTo(f)
    }
    data class Beat(val at: Long, val alive: Boolean, val maybeLit: Boolean, val rosIp: String?)
    fun read(c: Context): Beat? = try {
        val p = file(c).readText().trim().split(' ')
        Beat(p[0].toLong(), p[1] == "1", p[2] == "1", p.getOrNull(3)?.takeIf { it != "-" })
    } catch (_: Throwable) { null }
}
