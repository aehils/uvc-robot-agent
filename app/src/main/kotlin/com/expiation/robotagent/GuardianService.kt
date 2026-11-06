package com.expiation.robotagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.aill.androidserialport.SerialPort
import com.expiation.robotagent.core.Cmd
import java.io.File

/**
 * R7's second process (`:guardian`). Watches the main process's heartbeat. If it goes
 * quiet for 2 s while lamps could be lit, sends OFF itself (write only, it never reads the
 * port) and the HTTP OFF, then restarts the main service. Can't help if the whole head
 * unit freezes: section 8, item 1.
 */
class GuardianService : Service() {
    @Volatile private var running = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("guardian", "Robot Agent guardian", NotificationManager.IMPORTANCE_MIN))
        startForeground(2, Notification.Builder(this, "guardian")
            .setContentTitle("Robot Agent guardian").setSmallIcon(android.R.drawable.ic_lock_lock).setOngoing(true).build())
        Thread(::watch, "guardian").apply { isDaemon = true }.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() { running = false; super.onDestroy() }

    private fun watch() {
        var lastOffAt = 0L
        var lastRestartAt = 0L
        SystemClock.sleep(5_000) // let the main process start and write its first beat
        while (running) {
            SystemClock.sleep(500)
            val beat = Heartbeat.read(this)
            val now = SystemClock.elapsedRealtime()
            val stale = beat == null || !beat.alive || now - beat.at > STALE_MS
            if (!stale) continue
            if ((beat?.maybeLit != false) && now - lastOffAt > 10_000) {
                Log.w(TAG, "main process quiet: sending OFF")
                sendOff()
                beat?.rosIp?.let { ip -> Thread { RosHttp.lampsOff(ip) }.start() }
                lastOffAt = now
            }
            if (now - lastRestartAt > 5_000) {
                runCatching { startForegroundService(Intent(this, AgentService::class.java)) }
                lastRestartAt = now
            }
        }
    }

    private var port: SerialPort? = null

    /** One port kept open for writing only; reopened if a write fails. */
    private fun sendOff() {
        try {
            val p = port ?: SerialPort(File(AgentService.PORT), SerialLink.BAUD, 0).also { port = it }
            repeat(3) {
                p.outputStream.write(Cmd.LAMP_OFF.bytes); p.outputStream.flush()
                SystemClock.sleep(300)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "guardian OFF failed", e)
            port?.tryClose(); port = null
        }
    }

    companion object {
        const val TAG = "Guardian"
        const val STALE_MS = 2_000L
    }
}
