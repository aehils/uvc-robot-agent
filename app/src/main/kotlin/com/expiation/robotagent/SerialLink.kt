package com.expiation.robotagent

import android.os.SystemClock
import android.util.Log
import com.aill.androidserialport.SerialPort
import com.expiation.robotagent.core.Cmd
import com.expiation.robotagent.core.Out
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/**
 * Owns /dev/ttyS5 (R1): opens it, makes sure the line settings are right, reads bytes on
 * its own thread, writes commands 50 ms apart as Reeman's library does, and reopens the
 * port by itself if anything fails. Lamp OFF jumps the queue.
 */
class SerialLink(
    private val path: String,
    private val captureDir: File,
    private val onOpen: () -> Unit,
    private val onBytes: (ByteArray, Int) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    @Volatile private var port: SerialPort? = null
    @Volatile private var running = false
    private val queue = LinkedBlockingDeque<Out>()
    private var capture: Capture? = null

    /** The output stream of the open port, for the crash handler's last-gasp OFF. */
    val rawOut: OutputStream? get() = port?.outputStream

    @Volatile var portCheck: String = "not checked"; private set

    fun start() {
        running = true
        Thread(::readLoop, "serial-read").apply { isDaemon = true }.start()
        Thread(::writeLoop, "serial-write").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        port?.tryClose()
        capture?.close()
    }

    /** Only what the agent built ([Out]): the Wi-Fi frame carries a password, so nothing here logs a command. */
    fun send(cmd: Out) {
        if (Cmd.forbidden(cmd.text)) return
        if (cmd == Cmd.LAMP_OFF) queue.offerFirst(cmd) else queue.offerLast(cmd)
    }

    private fun readLoop() {
        val buf = ByteArray(2048)
        while (running) {
            val p = try {
                SerialPort(File(path), BAUD, 0).also {
                    port = it
                    portCheck = PortCheck.fix(path)
                    onStatus("open: $portCheck")
                    capture = Capture.open(captureDir)
                    onOpen()
                }
            } catch (e: Throwable) {
                onStatus("can't open $path: ${e.message}")
                Log.e(TAG, "open failed", e)
                SystemClock.sleep(1_000)
                continue
            }
            try {
                val input = p.inputStream
                while (running) {
                    if (input.available() <= 0) { SystemClock.sleep(5); continue }
                    val n = input.read(buf)
                    if (n > 0) {
                        capture?.write(buf, n)
                        onBytes(buf, n)
                    }
                }
            } catch (e: Throwable) {
                onStatus("read failed: ${e.message}; reopening")
                Log.e(TAG, "read failed", e)
            } finally {
                port = null
                p.tryClose()
                capture?.close()
                capture = null
            }
            SystemClock.sleep(500)
        }
    }

    private fun writeLoop() {
        while (running) {
            val cmd = queue.pollFirst(200, TimeUnit.MILLISECONDS) ?: continue
            val out = port?.outputStream
            if (out == null) {
                // Port not open: keep OFF for when it is; drop everything else.
                if (cmd == Cmd.LAMP_OFF && queue.none { it == Cmd.LAMP_OFF }) queue.offerFirst(cmd)
                SystemClock.sleep(100)
                continue
            }
            try {
                out.write(cmd.bytes)
                out.flush()
            } catch (e: Throwable) {
                Log.e(TAG, "write failed: ${cmd.name}", e)
                if (cmd == Cmd.LAMP_OFF) queue.offerFirst(cmd)
            }
            SystemClock.sleep(50)
        }
    }

    companion object {
        const val TAG = "SerialLink"
        const val BAUD = 115200

        /** Last-gasp OFF from a dying process: straight to the port, no queue. */
        fun writeOffNow(out: OutputStream?) {
            try { out?.write(Cmd.LAMP_OFF.bytes); out?.flush() } catch (_: Throwable) {}
        }
    }
}

/**
 * Line settings. On day 1 toybox `stty raw` turned ON istrip/ixon/ixoff/inlcr/igncr/icrnl,
 * which corrupted frames. Reeman's native open() runs cfmakeraw, which leaves ixoff alone,
 * so we clear every flag by name and read them back. The result shows on the screen.
 */
object PortCheck {
    private val MUST_BE_OFF = listOf("echo", "istrip", "ixon", "ixoff", "inlcr", "igncr", "icrnl", "icanon", "isig", "opost", "iexten")

    fun fix(path: String): String {
        val args = listOf("-F", path, "115200", "cs8", "-parenb", "-cstopb") + MUST_BE_OFF.map { "-$it" }
        if (run(listOf("/system/bin/stty") + args) == null) {
            // One unsupported flag fails the whole call, so fall back to one at a time.
            for (a in args.drop(2)) run(listOf("/system/bin/stty", "-F", path, a))
        }
        val now = run(listOf("/system/bin/stty", "-F", path, "-a")) ?: return "stty unavailable: settings unchecked"
        val on = MUST_BE_OFF.filter { Regex("(^|\\s)$it(\\s|$)").containsMatchIn(now) }
        val speed = now.contains("115200")
        return when {
            on.isEmpty() && speed -> "ok"
            else -> "BAD: " + (on.map { "$it on" } + (if (speed) emptyList() else listOf("not 115200"))).joinToString(", ")
        }
    }

    private fun run(cmd: List<String>): String? = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        if (p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0) text else null
    } catch (_: Throwable) { null }
}

/**
 * Raw copy of every byte read, so phase0_tools/report.py and frames.py work on the
 * agent's own recordings. One file per port opening, oldest deleted past 200 MB.
 */
class Capture private constructor(private val out: FileOutputStream) {
    fun write(b: ByteArray, n: Int) = try { out.write(b, 0, n) } catch (_: Throwable) {}
    fun close() = try { out.close() } catch (_: Throwable) {}

    companion object {
        fun open(dir: File): Capture? = try {
            dir.mkdirs()
            val files = dir.listFiles { f -> f.name.endsWith(".bin") }?.sortedBy { it.name } ?: emptyList()
            var total = files.sumOf { it.length() }
            for (f in files) { if (total < 200L * 1024 * 1024) break; total -= f.length(); f.delete() }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            File(dir, "cap-$stamp.meta").writeText("mac_start=${System.currentTimeMillis() / 1000.0}\nclock=head unit\n")
            Capture(FileOutputStream(File(dir, "cap-$stamp.bin")))
        } catch (_: Throwable) { null }
    }
}
