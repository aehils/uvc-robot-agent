package com.expiation.robotagent.core

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Just enough RFC 6455 for `WS /v1/stream` (section 6): text messages, ping/pong, close.
 * No extensions, no compression. Client frames must be masked; ours never are.
 */
object WsFrame {
    const val CONT = 0x0
    const val TEXT = 0x1
    const val BINARY = 0x2
    const val CLOSE = 0x8
    const val PING = 0x9
    const val PONG = 0xA
    /** Biggest message we take from a phone. A lease message is about 40 bytes. */
    const val MAX_IN = 4_096

    private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    fun accept(key: String): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key.trim() + GUID).toByteArray()))

    data class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray, val masked: Boolean) {
        val text: String get() = String(payload, Charsets.UTF_8)
    }

    class ProtocolError(val code: Int, msg: String) : IOException(msg)

    /** One frame, unmasked if [mask] is null (server to client). */
    fun encode(opcode: Int, payload: ByteArray, mask: ByteArray? = null, fin: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 14)
        out.write((if (fin) 0x80 else 0) or opcode)
        val m = if (mask != null) 0x80 else 0
        when {
            payload.size < 126 -> out.write(m or payload.size)
            payload.size <= 0xFFFF -> { out.write(m or 126); out.write(payload.size shr 8); out.write(payload.size and 0xFF) }
            else -> { out.write(m or 127); for (i in 7 downTo 0) out.write(((payload.size.toLong() shr (8 * i)) and 0xFF).toInt()) }
        }
        if (mask != null) {
            out.write(mask)
            for (i in payload.indices) out.write(payload[i].toInt() xor mask[i % 4].toInt())
        } else out.write(payload)
        return out.toByteArray()
    }

    fun text(s: String) = encode(TEXT, s.toByteArray(Charsets.UTF_8))

    fun close(code: Int, reason: String = ""): ByteArray {
        val r = reason.toByteArray(Charsets.UTF_8).take(120).toByteArray()
        return encode(CLOSE, byteArrayOf((code shr 8).toByte(), code.toByte()) + r)
    }

    /** Reads one frame. Throws [EOFException] at end of stream, [ProtocolError] on a bad frame. */
    fun read(input: InputStream, requireMask: Boolean = true, max: Int = MAX_IN): Frame {
        val b0 = byte(input); val b1 = byte(input)
        if (b0 and 0x70 != 0) throw ProtocolError(1002, "reserved bits set")
        val opcode = b0 and 0x0F
        val fin = b0 and 0x80 != 0
        val masked = b1 and 0x80 != 0
        var len = (b1 and 0x7F).toLong()
        if (len == 126L) len = ((byte(input) shl 8) or byte(input)).toLong()
        else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or byte(input).toLong() } }
        if (opcode >= 0x8 && (len > 125 || !fin)) throw ProtocolError(1002, "bad control frame")
        if (opcode !in setOf(CONT, TEXT, BINARY, CLOSE, PING, PONG)) throw ProtocolError(1002, "unknown opcode")
        if (requireMask && !masked) throw ProtocolError(1002, "client frames must be masked")
        if (len < 0 || len > max) throw ProtocolError(1009, "too big")
        val mask = if (masked) ByteArray(4).also { fully(input, it) } else null
        val p = ByteArray(len.toInt())
        fully(input, p)
        if (mask != null) for (i in p.indices) p[i] = (p[i].toInt() xor mask[i % 4].toInt()).toByte()
        return Frame(fin, opcode, p, masked)
    }

    /**
     * Reads frames until a whole message arrives, answering control frames on the way with
     * [onControl]. Returns the message, or null when the peer closed.
     */
    fun readMessage(input: InputStream, onControl: (Frame) -> Unit, max: Int = MAX_IN): Frame? {
        var first: Frame? = null
        val buf = ByteArrayOutputStream()
        while (true) {
            val f = read(input, max = max)
            when (f.opcode) {
                CLOSE -> { onControl(f); return null }
                PING, PONG -> onControl(f)
                CONT -> {
                    val start = first ?: throw ProtocolError(1002, "continuation with nothing to continue")
                    buf.write(f.payload)
                    if (buf.size() > max) throw ProtocolError(1009, "too big")
                    if (f.fin) return start.copy(fin = true, payload = buf.toByteArray())
                }
                else -> {
                    if (first != null) throw ProtocolError(1002, "new message inside a fragmented one")
                    if (f.fin) return f
                    first = f; buf.write(f.payload)
                }
            }
        }
    }

    private fun byte(input: InputStream): Int { val b = input.read(); if (b < 0) throw EOFException(); return b }
    private fun fully(input: InputStream, into: ByteArray) {
        var got = 0
        while (got < into.size) { val r = input.read(into, got, into.size - got); if (r < 0) throw EOFException(); got += r }
    }
}

/**
 * The watchers of `WS /v1/stream`. One broadcaster thread fetches the state about 5 times a
 * second and hands the newest copy to each watcher; each watcher has its own writer thread,
 * so a slow phone only ever holds up itself. A watcher is dropped when:
 * - a write has been stuck for [stuckMs] (a full send buffer: Wi-Fi gone, phone asleep),
 * - nothing at all came from it for [silentMs] (we ping every [pingMs]; any client answers),
 * - it closes, errors, or breaks the protocol.
 *
 * [state] gives the state JSON for one watcher: its pairing token and address, so each phone sees
 * its own parts (its routine list's `rev`) and counts as there while it watches, as a phone that
 * reads `GET /v1/state` does. Watchers with the same token and address share one fetch a round.
 * [onMessage] answers a text message from a watcher (a lease)
 * and returns the reply to send it, or null. Neither runs on a watcher's writer thread.
 */
class StreamHub(
    private val state: (token: String?, from: String?) -> String,
    private val onMessage: (text: String, upgradeToken: String?) -> String?,
    private val periodMs: Long = 200,
    private val pingMs: Long = 2_000,
    private val silentMs: Long = 10_000,
    private val stuckMs: Long = 2_000,
    val maxWatchers: Int = 8,
) {
    private val watchers = CopyOnWriteArrayList<Watcher>()
    @Volatile private var running = true
    private val clock = { System.nanoTime() / 1_000_000 }
    /** Closes dropped watchers' sockets a second after the drop, whatever their writers are doing. */
    private val reaper = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "stream-reaper").apply { isDaemon = true } }

    val count: Int get() = watchers.size

    private val broadcaster = Thread({
        var lastPing = 0L
        while (running) {
            try {
                Thread.sleep(periodMs)
                if (watchers.isEmpty()) continue
                val now = clock()
                val ping = now - lastPing >= pingMs
                if (ping) lastPing = now
                val round = HashMap<Pair<String?, String?>, String>()
                for (w in watchers) {
                    if (w.stale(now)) { w.drop(1001, "too slow"); continue }
                    w.offer(round.getOrPut(w.token to w.from) { state(w.token, w.from) }, ping)
                }
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                // The agent was busy or the state failed: skip this round, never stop streaming.
            }
        }
    }, "agent-stream").apply { isDaemon = true }

    init { broadcaster.start() }

    /** Takes over [socket] after a 101 reply. Returns false (and closes it) when full. */
    fun adopt(socket: Socket, input: InputStream, token: String?): Boolean {
        if (!running || watchers.size >= maxWatchers) {
            runCatching { socket.getOutputStream().write(WsFrame.close(1013, "too many watchers")); socket.close() }
            return false
        }
        val w = Watcher(socket, input, token)
        watchers += w
        w.start()
        return true
    }

    fun stop() {
        running = false
        broadcaster.interrupt()
        for (w in watchers) w.drop(1001, "agent stopping")
        reaper.schedule({ reaper.shutdown() }, 2, TimeUnit.SECONDS)
    }

    private inner class Watcher(private val socket: Socket, private val input: InputStream, val token: String?) {
        /** The phone's address, as an HTTP call gives it. */
        val from: String? = socket.inetAddress?.hostAddress
        private val out: OutputStream = socket.getOutputStream()
        private val lock = Object()
        private var pending: String? = null
        private var pingDue = false
        @Volatile private var writingSince = 0L
        @Volatile private var lastHeard = clock()
        @Volatile private var closed = false

        fun start() {
            socket.soTimeout = silentMs.toInt()
            Thread(::writeLoop, "stream-out").apply { isDaemon = true }.start()
            Thread(::readLoop, "stream-in").apply { isDaemon = true }.start()
        }

        fun stale(now: Long): Boolean {
            val w = writingSince
            return (w != 0L && now - w > stuckMs) || now - lastHeard > silentMs
        }

        /** Newest state replaces any not yet sent: a watcher never builds a backlog. */
        fun offer(json: String, ping: Boolean) = synchronized(lock) {
            pending = json
            if (ping) pingDue = true
            lock.notifyAll()
        }

        private fun writeLoop() {
            try {
                while (!closed) {
                    val (json, ping) = synchronized(lock) {
                        while (!closed && pending == null && !pingDue) lock.wait()
                        val r = pending to pingDue
                        pending = null; pingDue = false
                        r
                    }
                    if (closed) break
                    json?.let { send(WsFrame.text(it)) }
                    if (ping) send(WsFrame.encode(WsFrame.PING, ByteArray(0)))
                }
            } catch (_: Throwable) {
                drop(1011, "write failed")
            }
        }

        private fun readLoop() {
            try {
                while (!closed) {
                    val msg = WsFrame.readMessage(input, onControl = { f ->
                        lastHeard = clock()
                        when (f.opcode) {
                            WsFrame.PING -> send(WsFrame.encode(WsFrame.PONG, f.payload))
                            WsFrame.CLOSE -> { runCatching { send(WsFrame.close(1000)) }; drop(null, null) }
                        }
                    }) ?: break
                    lastHeard = clock()
                    if (msg.opcode == WsFrame.TEXT) onMessage(msg.text, token)?.let { send(WsFrame.text(it)) }
                }
            } catch (e: WsFrame.ProtocolError) {
                drop(e.code, e.message)
            } catch (_: SocketTimeoutException) {
                drop(1001, "silent")
            } catch (_: Throwable) {
            }
            drop(null, null)
        }

        /** Writes from both threads go one at a time; [writingSince] lets the broadcaster see a stuck one. */
        private fun send(bytes: ByteArray) = synchronized(out) {
            writingSince = clock()
            try { out.write(bytes); out.flush() } finally { writingSince = 0L }
        }

        fun drop(code: Int?, reason: String?) {
            if (closed) return
            closed = true
            watchers -= this
            synchronized(lock) { lock.notifyAll() }
            // Say goodbye if the line isn't stuck, and close within a second either way:
            // closing is what frees a writer stuck on a full send buffer.
            runCatching {
                if (code != null && writingSince == 0L) Thread({ runCatching { send(WsFrame.close(code, reason ?: "")) }; runCatching { socket.close() } }, "stream-bye")
                    .apply { isDaemon = true }.start()
                reaper.schedule({ runCatching { socket.close() } }, 1, TimeUnit.SECONDS)
            }.onFailure { runCatching { socket.close() } }
        }
    }
}
