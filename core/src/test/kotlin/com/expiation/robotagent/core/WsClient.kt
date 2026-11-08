package com.expiation.robotagent.core

import java.io.BufferedInputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64
import kotlin.random.Random

/**
 * A tiny WebSocket client for tests and the fake agent's check: handshake, masked frames,
 * answers pings. [answerPings] false plays a phone that has gone silent.
 */
class WsClient(host: String, port: Int, token: String? = null, path: String = "/v1/stream", var answerPings: Boolean = true) : AutoCloseable {
    val socket = Socket(host, port)
    private val input = BufferedInputStream(socket.getInputStream())
    private val out = socket.getOutputStream()
    val status: Int

    init {
        val key = Base64.getEncoder().encodeToString(Random.nextBytes(16))
        out.write(("GET $path HTTP/1.1\r\nHost: $host:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n" +
            (token?.let { "Authorization: Bearer $it\r\n" } ?: "") + "\r\n").toByteArray())
        out.flush()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) { val b = input.read(); check(b >= 0) { "closed during handshake: $head" }; head.append(b.toChar()) }
        status = head.lineSequence().first().split(' ')[1].toInt()
        if (status == 101) {
            val accept = head.lineSequence().firstOrNull { it.startsWith("Sec-WebSocket-Accept:", ignoreCase = true) }?.substringAfter(':')?.trim()
            check(accept == WsFrame.accept(key)) { "bad accept: $accept" }
        }
    }

    fun send(text: String) = synchronized(out) { out.write(WsFrame.encode(WsFrame.TEXT, text.toByteArray(), Random.nextBytes(4))); out.flush() }

    /** Next text message, or null on close or timeout. */
    fun next(timeoutMs: Int = 2_000): String? {
        socket.soTimeout = timeoutMs
        return try {
            while (true) {
                val f = WsFrame.read(input, requireMask = false, max = 1 shl 20)
                when (f.opcode) {
                    WsFrame.TEXT -> return f.text
                    WsFrame.PING -> if (answerPings) synchronized(out) { out.write(WsFrame.encode(WsFrame.PONG, f.payload, Random.nextBytes(4))); out.flush() }
                    WsFrame.CLOSE -> return null
                }
            }
            @Suppress("UNREACHABLE_CODE") null
        } catch (_: SocketTimeoutException) { null } catch (_: Exception) { null }
    }

    /** Next message that isn't a state message (a lease reply). */
    fun nextReply(timeoutMs: Int = 3_000): String? {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            val m = next(500) ?: continue
            if (!m.startsWith("{\"api\":")) return m
        }
        return null
    }

    override fun close() { runCatching { socket.close() } }
}
