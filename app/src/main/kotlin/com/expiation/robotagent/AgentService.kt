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
import com.expiation.robotagent.core.FileSettingsStore
import com.expiation.robotagent.core.FileTaskStore
import com.expiation.robotagent.core.FileTokenStore
import com.expiation.robotagent.core.LampState
import com.expiation.robotagent.core.LogLine
import com.expiation.robotagent.core.MiniHttp
import com.expiation.robotagent.core.Out
import com.expiation.robotagent.core.Pairing
import com.expiation.robotagent.core.Reply
import com.expiation.robotagent.core.Say
import com.expiation.robotagent.core.Source
import com.expiation.robotagent.core.Tuning
import com.expiation.robotagent.core.WifiSetup
import com.expiation.robotagent.core.Wire
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
    /** The last code ran out unused: the screen says so, with Refresh. */
    val pairExpired = MutableStateFlow(false)
    /** "required · 2 phones" for the engineering view. */
    val pairingStatus = MutableStateFlow("")
    /** R15: where Wi-Fi setup is, for its screen. Holds no password. */
    val wifi = MutableStateFlow<WifiSetup.State>(WifiSetup.State.Idle)
    internal val wifiConnection = MutableStateFlow(WifiConnection())
    @Volatile internal var service: AgentService? = null
    /** Cancel on the robot's TRIP STOPPED page. */
    fun cancelStoppedTrip() = service?.post { it.cancelStoppedTrip() }
    /** Resume on the TRIP STOPPED page. Blocks: call off the main thread. */
    fun resumeStoppedTrip(): List<String> = service?.call { it.resumeStoppedTrip(SystemClock.elapsedRealtime()) } ?: listOf("The robot is not responding.")

    /** Null when setup started (the screen now joins the head unit), else why not. Call off the main thread. */
    fun wifiBegin(ssid: String, password: String): String? {
        val s = service ?: return "The robot isn't running. Restart it and try again."
        // start() answers null for "started", so wrap it: a bare null from call() means no answer.
        val answer = s.call { a ->
            WifiStart(if (a.lamp.session != null) "Not while a UV run is going" else a.wifi.start(ssid, password, SystemClock.elapsedRealtime()))
        }
        if (answer == null) s.post { it.wifi.reset() } // it may have started late: don't leave it spinning
        return wifiStartProblem(answer)
    }

    fun wifiHeadDone(head: WifiSetup.Head) = service?.post { it.wifi.headDone(head, SystemClock.elapsedRealtime()) }
    fun wifiReset() = service?.post { it.wifi.reset() }

    fun stop(reason: String) = service?.post { it.stop(reason, SystemClock.elapsedRealtime()) }
    fun sensor(on: Boolean) = service?.post { it.setSensorManual(on, SystemClock.elapsedRealtime()) }
    fun speakTest() = service?.voice?.speak(Voice.TEST_LINE, urgent = false)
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
    /** Set on the main thread, or on the agent thread by a retry. */
    @Volatile private var http: MiniHttp? = null
    internal lateinit var pairing: Pairing
    private var nsd: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    internal var voice: Voice? = null
    private var lastLampClass: Class<*>? = null
    private var lastChargeWord = "ok"
    private var lastSpokeOnAt = 0L
    private var lastLogPush = 0L
    private var lastWifiRead = 0L
    private var lastLockRead = Long.MIN_VALUE / 2
    private var lastPublished = Long.MIN_VALUE / 2
    private var lastKey: AgentState? = null
    private val headWifi by lazy { WifiHead(this) }
    @Volatile private var destroyed = false

    /**
     * The guardian's heartbeat, written off the agent thread so a slow flash write never delays a
     * lamp tick. Each beat carries when the agent thread last finished a tick, not when the file was
     * written: a stuck agent thread still goes stale for the guardian.
     */
    @Volatile private var tickAt = SystemClock.elapsedRealtime()
    @Volatile private var tickMaybeLit = true
    @Volatile private var tickRosIp: String? = null
    private val beats: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "heartbeat").apply { isDaemon = true } }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(1, notification())
        installCrashHandler()

        val wire = object : Wire {
            override fun send(cmd: Out) { link.send(cmd); if (cmd == Cmd.LAMP_OFF) httpOffSoon() }
            override fun stopped() = link.stopped()
        }
        agent = Agent(Tuning(), wire = wire,
            chargeUnlocked = ChargeUnlock.isUnlocked(this), settingsStore = FileSettingsStore(File(filesDir, "settings")),
            tasksUnlocked = TasksUnlock.isUnlocked(this), taskStore = FileTaskStore(File(filesDir, "tasks")))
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
        voice = Voice(this, volume = { agent.settings.voiceVolume }) { AgentHub.voiceStatus.value = it }
        handler.post(tick)
        beats.scheduleWithFixedDelay({
            if (!destroyed) runCatching { Heartbeat.write(this, alive = true, maybeLit = tickMaybeLit, rosIp = tickRosIp, at = tickAt) }
        }, 0, BEAT_MS, TimeUnit.MILLISECONDS)
        startHttp()
        startService(Intent(this, GuardianService::class.java))
        AgentHub.service = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        // Leaving for any reason: lamps off first.
        SerialLink.writeOffNow(link.rawOut)
        destroyed = true
        beats.shutdownNow()
        runCatching { beats.awaitTermination(300, TimeUnit.MILLISECONDS) } // a beat in flight lands before the last one below
        AgentHub.service = null
        AgentHub.wifiConnection.value = WifiConnection()
        http?.stop()
        nsdListener?.let { runCatching { nsd?.unregisterService(it) } }
        voice?.shutdown()
        link.stop()
        Heartbeat.write(this, alive = false, maybeLit = true, rosIp = agent.rosIp)
        thread.quitSafely()
        super.onDestroy()
    }

    fun post(block: (Agent) -> Unit) = handler.post { block(agent) }

    /** Runs [block] on the agent thread and waits up to 2 s for its answer. Not from the agent thread. */
    fun <T> call(block: (Agent) -> T): T? {
        var r: T? = null
        val done = CountDownLatch(1)
        handler.post { try { r = block(agent) } finally { done.countDown() } }
        return if (done.await(2, TimeUnit.SECONDS)) r else null
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            try {
                if (now - lastLockRead >= 1_000) { // the engineering lock files, once a second (not every tick)
                    agent.chargeUnlocked = ChargeUnlock.isUnlocked(this@AgentService)
                    agent.tasksUnlocked = TasksUnlock.isUnlocked(this@AgentService)
                    lastLockRead = now
                }
                agent.tick(now)
                if (now - lastWifiRead >= WIFI_READ_MS) {
                    agent.onHeadWifi(headWifi.signal())
                    AgentHub.wifiConnection.value = headWifi.connection()
                    lastWifiRead = now
                }
                agent.hostnameToFetch(now)?.let { ip ->
                    Thread({ val body = RosHttp.hostname(ip); handler.post { agent.onHostnameHttp(body) } }, "http-hostname").start()
                }
                agent.takeNavCancel()?.let { ip -> Thread({ RosHttp.cancelGoal(ip) }, "http-cancel-goal").start() }
                if (agent.takeVoiceTest()) voice?.speak(Voice.TEST_LINE, urgent = false)
                speakOnChange(now)
                speakCharge()
                AgentHub.wifi.value = agent.wifi.state
                tickMaybeLit = agent.lamp.maybeLit(now)
                tickRosIp = agent.rosIp
                tickAt = now
                // The screen redraws on a new state: only when something it shows changed, or once a second.
                val snap = agent.snapshot(now, System.currentTimeMillis())
                val key = snap.screenKey()
                if (key != lastKey || now - lastPublished >= 1_000) { AgentHub.state.value = snap; lastKey = key; lastPublished = now }
                val pairScreen = pairing.screen()
                AgentHub.pairCode.value = (pairScreen as? Pairing.Screen.Code)?.code
                AgentHub.pairExpired.value = pairScreen == Pairing.Screen.Expired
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
            Say.onEnter(st, left, wasRunning = lastLampClass != null,
                offKind = agent.lamp.lastOffKind, offReason = agent.lamp.lastOffReason)?.let { v.speak(it) }
            if (st is LampState.On) lastSpokeOnAt = now
            lastLampClass = st.javaClass
        } else if (st is LampState.On && now - lastSpokeOnAt > 30_000) {
            v.speak(Say.ON); lastSpokeOnAt = now
        }
    }

    /** R14: once as the wait before a charge trip starts (no timeline), once as it sets off. */
    private fun speakCharge() {
        val w = agent.charge.word
        if (w != lastChargeWord) Say.onChargeEnter(w, agent.charge.why)?.let { voice?.speak(it, urgent = false) }
        lastChargeWord = w
    }

    /** "OFF goes every way" (section 6): also over the navigation computer's web API. */
    /** Set on the agent thread, cleared on the HTTP thread. */
    private val httpOffPending = AtomicBoolean(false)
    private fun httpOffSoon() {
        val ip = agent.rosIp ?: return
        if (!httpOffPending.compareAndSet(false, true)) return
        Thread({
            try { RosHttp.lampsOff(ip) } finally { httpOffPending.set(false) }
        }, "http-off").start()
    }

    private val api by lazy {
        Api(
            onAgent = { block -> onAgentThread(block) },
            now = { SystemClock.elapsedRealtime() },
            wall = { System.currentTimeMillis() },
            version = BuildConfig.VERSION_NAME,
            pairing = pairing,
        )
    }

    /**
     * The phone link, port [HTTP_PORT]. The robot boots straight into this app, so a failure here
     * (the port still held by a dying process, the network not up yet) is tried again every
     * [HTTP_RETRY_MS] rather than leaving the robot unreachable until a restart. Agent thread.
     */
    private fun startHttp() {
        if (destroyed || http != null) return
        val h = MiniHttp(HTTP_PORT, api)
        try {
            h.start()
            http = h
            registerNsd()
        } catch (e: Throwable) {
            h.stop() // its stream thread started with it
            Log.e(TAG, "http failed; trying again in ${HTTP_RETRY_MS / 1000} s", e)
            AgentHub.link.value = "phone link failed: ${e.message}; trying again"
            handler.postDelayed(::startHttp, HTTP_RETRY_MS)
        }
    }

    /**
     * Runs [block] on the agent thread for an HTTP call. After 2 s the phone is answered "agent busy",
     * but the block still runs when the thread gets to it: a lamp or routine start may begin after
     * that answer. Safe, because a repeated requestId gets the first decision and the phone adopts
     * a run it sees in the state.
     */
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
        // Wait for the hostname (serial or HTTP), up to NSD_WAIT_MS: without it the TXT has no
        // `host`, and the phone has to ask GET /v1/info for it instead.
        val askedAt = SystemClock.elapsedRealtime()
        lateinit var advertise: Runnable
        advertise = Runnable {
            if (agent.rosHostname == null && SystemClock.elapsedRealtime() - askedAt < NSD_WAIT_MS) {
                handler.postDelayed(advertise, 500); return@Runnable
            }
            agent.rosHostname?.let { info.setAttribute("host", it) }
            advertiseNsd(m, info)
        }
        handler.postDelayed(advertise, 3_000) // give hostname:get a moment to answer
    }

    /** Registers [info], and tries again every [NSD_RETRY_MS] if that fails (phones also scan, but NSD is quicker). */
    private fun advertiseNsd(m: NsdManager, info: NsdServiceInfo) {
        if (destroyed) return
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) {}
            override fun onRegistrationFailed(s: NsdServiceInfo, e: Int) {
                Log.w(TAG, "nsd failed $e; trying again in ${NSD_RETRY_MS / 1000} s")
                handler.postDelayed({ advertiseNsd(m, info) }, NSD_RETRY_MS)
            }
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, e: Int) {}
        }
        nsdListener = l
        runCatching { m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { handler.postDelayed({ advertiseNsd(m, info) }, NSD_RETRY_MS) }
    }

    /** R7: a crash sends OFF straight to the port before the process dies. */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            SerialLink.writeOffNow(if (::link.isInitialized) link.rawOut else null)
            destroyed = true // the heartbeat thread mustn't write "alive" over this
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
        const val NSD_WAIT_MS = 15_000L
        const val NSD_RETRY_MS = 10_000L
        const val HTTP_RETRY_MS = 5_000L
        /** How often the heartbeat file is written; the guardian calls it stale after [GuardianService.STALE_MS]. */
        const val BEAT_MS = 500L
        /** E10: how often the head unit's Wi-Fi signal is read for the state. */
        const val WIFI_READ_MS = 2_000L
    }
}

private object Build {
    fun serialShort(): String = (android.os.Build.MODEL ?: "unit").replace(Regex("[^A-Za-z0-9]"), "").take(12)
}

/** The agent thread's answer to a Wi-Fi start; [problem] null means it started. */
internal class WifiStart(val problem: String?)

/** Null when setup started, else why not. A missing answer is never taken as "started". */
internal fun wifiStartProblem(answer: WifiStart?): String? = if (answer == null) "The robot didn't respond. Try again." else answer.problem

/** Navigation computer's web API: OFF a second way, and its hostname when serial doesn't give it. */
object RosHttp {
    /** POST /cmd/cancel_goal: ends a navigation trip (the e-stop only pauses one). Makes the robot safer. */
    fun cancelGoal(ip: String) {
        try {
            val c = URL("http://$ip/cmd/cancel_goal").openConnection() as HttpURLConnection
            c.connectTimeout = 1_500; c.readTimeout = 1_500
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write("{}".toByteArray()) }
            c.responseCode
            c.disconnect()
        } catch (e: Throwable) {
            Log.w("RosHttp", "http cancel_goal failed: ${e.message}")
        }
    }

    /** GET /reeman/hostname: the body (at most 1 KB), or null. Read-only. */
    fun hostname(ip: String): String? = try {
        val c = URL("http://$ip/reeman/hostname").openConnection() as HttpURLConnection
        c.connectTimeout = 1_500; c.readTimeout = 1_500
        try {
            if (c.responseCode != 200) null
            else c.inputStream.use { s ->
                val buf = ByteArray(1024); var n = 0
                while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                String(buf, 0, n, Charsets.UTF_8)
            }
        } finally { c.disconnect() }
    } catch (e: Throwable) {
        Log.w("RosHttp", "hostname failed: ${e.message}")
        null
    }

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
 * R14: going to charge (idle auto-charge, Go to charger, R27) is on by default (decided 2026-11-10:
 * everything is enabled once installed; the phone pairs). `files/charge_locked` turns it off, for
 * engineering only; it stays across reboots.
 *   off: adb -s <serial> shell run-as com.expiation.robotagent touch files/charge_locked
 */
object ChargeUnlock {
    fun lockFile(c: Context) = File(c.filesDir, "charge_locked")
    fun isUnlocked(c: Context) = !lockFile(c).exists()
}

/**
 * Phase 2: routines (and Resume on the robot's screen) are on by default, as [ChargeUnlock].
 * `files/tasks_locked` turns them off, for engineering only; it stays across reboots.
 *   off: adb -s <serial> shell run-as com.expiation.robotagent touch files/tasks_locked
 */
object TasksUnlock {
    fun lockFile(c: Context) = File(c.filesDir, "tasks_locked")
    fun isUnlocked(c: Context) = !lockFile(c).exists()
}

/**
 * Pairing is required by default (decided 2026-11-10): lamp on, lease, sensor, settings, the
 * voice test and routine starts need a paired phone's token; STOP, OFF and reading state never do.
 * Only a `files/pairing_off` file turns it off, for engineering. It survives a reboot.
 *   off: adb -s <serial> shell run-as com.expiation.robotagent touch files/pairing_off
 *   on:  adb -s <serial> shell run-as com.expiation.robotagent rm files/pairing_off
 */
object RequirePairing {
    fun offFile(c: Context) = File(c.filesDir, "pairing_off")
    fun isOn(c: Context) = !offFile(c).exists()
}

/** Main process → guardian: "I'm alive" every 500 ms, and whether lamps could be lit. */
object Heartbeat {
    fun file(c: Context) = File(c.filesDir, "heartbeat")
    /** [at]: when the agent thread last ticked (the heartbeat thread), or now (the crash handler, shutdown). */
    @Synchronized fun write(c: Context, alive: Boolean, maybeLit: Boolean, rosIp: String?, at: Long = SystemClock.elapsedRealtime()) {
        val f = file(c)
        val tmp = File(f.path + ".tmp")
        tmp.writeText("$at ${if (alive) 1 else 0} ${if (maybeLit) 1 else 0} ${rosIp ?: "-"}")
        tmp.renameTo(f)
    }
    data class Beat(val at: Long, val alive: Boolean, val maybeLit: Boolean, val rosIp: String?) {
        /**
         * The main process may be gone. A beat dated after [now] is from before a reboot (the clock
         * restarts at zero, the file survives): stale too, or a main process that never got going
         * after a power cut would look alive for ever.
         */
        fun stale(now: Long, staleMs: Long): Boolean = !alive || at > now || now - at > staleMs
    }
    fun read(c: Context): Beat? = try {
        val p = file(c).readText().trim().split(' ')
        Beat(p[0].toLong(), p[1] == "1", p[2] == "1", p.getOrNull(3)?.takeIf { it != "-" })
    } catch (_: Throwable) { null }
}
