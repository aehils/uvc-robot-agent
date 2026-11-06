package com.expiation.robotagent.core

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

data class Reply(val code: Int, val json: String)

/**
 * The phone link (section 6), HTTP only for now. Stopping never needs anything.
 * Pairing and tokens are Phase 3 (R30); until then ON is guarded by the lamp lock.
 *
 * [onAgent] runs a block on the agent thread and returns its result.
 * [now] is monotonic ms, [wall] is ms since 1970 for the phone.
 */
class Api(
    private val onAgent: (block: (Agent) -> Reply) -> Reply,
    private val now: () -> Long,
    private val wall: () -> Long,
    private val version: String,
) {
    fun handle(method: String, path: String, body: String): Reply = when ("$method ${path.substringBefore('?')}") {
        "GET /v1/info" -> onAgent { a ->
            Reply(200, Json.obj("api" to 1, "agent" to version, "host" to a.rosHostname, "lampsUnlocked" to a.lampsUnlocked))
        }
        "GET /v1/state" -> onAgent { a -> Reply(200, a.snapshot(now(), wall()).toJson()) }
        "POST /v1/stop", "POST /v1/lamp/off" -> onAgent { a ->
            a.stop("Stopped from a phone: " + (Json.field(body, "reason") ?: "no reason given").take(80), now())
            Reply(200, Json.obj("ok" to true))
        }
        "POST /v1/lamp/on" -> {
            val forMs = Json.field(body, "forMs")?.toLongOrNull()
            val countdownMs = Json.field(body, "countdownMs")?.toLongOrNull()
            val requestId = Json.field(body, "requestId")
            val controller = Json.field(body, "controller")
            if (forMs == null || requestId.isNullOrBlank() || controller.isNullOrBlank()) {
                Reply(400, Json.obj("ok" to false, "reasons" to listOf("forMs, requestId and controller are required")))
            } else onAgent { a ->
                val d = a.requestLamp(forMs, countdownMs ?: a.t.defaultCountdownMs, Source.PHONE, controller, requestId, now())
                Reply(if (d.accepted) 200 else 409, Json.obj("ok" to d.accepted, "requestId" to d.requestId, "reasons" to d.reasons))
            }
        }
        "POST /v1/lease" -> {
            val controller = Json.field(body, "controller")
            if (controller.isNullOrBlank()) Reply(400, Json.obj("ok" to false))
            else onAgent { a ->
                val ok = a.renewLease(controller, now())
                Reply(if (ok) 200 else 409, Json.obj("ok" to ok))
            }
        }
        "POST /v1/sensor" -> {
            val on = Json.field(body, "on") == "true"
            onAgent { a -> a.setSensorManual(on, now()); Reply(200, Json.obj("ok" to true, "on" to on)) }
        }
        else -> Reply(404, Json.obj("ok" to false, "reasons" to listOf("no such call")))
    }
}

/** A small HTTP/1.1 server: one request per connection, JSON in and out, local addresses only. */
class MiniHttp(private val port: Int, private val api: Api) {
    private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(4)

    fun start(): Int {
        val s = ServerSocket(port)
        server = s
        Thread({
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: Exception) { break }
                pool.execute { serve(c) }
            }
        }, "agent-http").apply { isDaemon = true }.start()
        return s.localPort
    }

    fun stop() {
        server?.close()
        pool.shutdownNow()
    }

    private fun serve(c: Socket) = c.use {
        it.soTimeout = 3_000
        val reply = try {
            if (!isLocal(it.inetAddress)) Reply(403, Json.obj("ok" to false, "reasons" to listOf("local network only")))
            else {
                val req = read(BufferedInputStream(it.getInputStream()))
                if (req == null) Reply(400, Json.obj("ok" to false)) else api.handle(req.first, req.second, req.third)
            }
        } catch (e: Exception) {
            Reply(500, Json.obj("ok" to false, "reasons" to listOf(e.javaClass.simpleName)))
        }
        write(it.getOutputStream(), reply)
    }

    companion object {
        fun isLocal(a: InetAddress) = a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress

        /** Returns method, path, body; null if malformed or too big. */
        fun read(input: InputStream): Triple<String, String, String>? {
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0 || head.length > 8_192) return null
                head.append(b.toChar())
            }
            val lines = head.split("\r\n")
            val parts = lines[0].split(' ')
            if (parts.size < 2) return null
            val length = lines.drop(1).firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
            if (length !in 0..8_192) return null
            val body = ByteArray(length)
            var got = 0
            while (got < length) {
                val r = input.read(body, got, length - got)
                if (r < 0) return null
                got += r
            }
            return Triple(parts[0].uppercase(), parts[1], String(body, Charsets.UTF_8))
        }

        fun write(out: OutputStream, r: Reply) {
            val body = r.json.toByteArray(Charsets.UTF_8)
            val status = mapOf(200 to "OK", 400 to "Bad Request", 403 to "Forbidden", 404 to "Not Found", 409 to "Conflict").getOrDefault(r.code, "Error")
            out.write(("HTTP/1.1 ${r.code} $status\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
            out.write(body)
            out.flush()
        }
    }
}
