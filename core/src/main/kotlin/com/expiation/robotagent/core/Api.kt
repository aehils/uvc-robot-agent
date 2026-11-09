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
 * The phone link (section 6): HTTP calls, plus `WS /v1/stream` in [MiniHttp]. Stopping
 * never needs anything. Tokens (from `POST /v1/pair`) are checked only while
 * [Pairing.required]; until the phone supports them, ON is guarded by the lamp lock alone.
 *
 * [onAgent] runs a block on the agent thread and returns its result.
 * [now] is monotonic ms, [wall] is ms since 1970 for the phone.
 */
class Api(
    private val onAgent: (block: (Agent) -> Reply) -> Reply,
    private val now: () -> Long,
    private val wall: () -> Long,
    private val version: String,
    val pairing: Pairing = Pairing.off(now),
) {
    fun handle(method: String, path: String, body: String, token: String? = null): Reply {
        val call = "$method ${path.substringBefore('?')}"
        if (call in NEEDS_TOKEN && !pairing.allows(token)) return Reply(401, Json.obj("ok" to false, "reasons" to listOf(PAIR_FIRST)))
        return route(call, body)
    }

    /** A text message on the stream. Only `{"lease":"<controller>", "token"?}` means anything. */
    fun streamMessage(text: String, upgradeToken: String?): String? {
        val controller = Json.field(text, "lease") ?: return Json.obj("ok" to false, "reasons" to listOf("unknown message"))
        val r = handle("POST", "/v1/lease", Json.obj("controller" to controller), Json.field(text, "token") ?: upgradeToken)
        val reasons = if (r.code == 401) listOf(PAIR_FIRST) else if (r.code != 200) listOf("Not this phone's run, or no run") else emptyList()
        return Json.obj("lease" to controller, "ok" to (r.code == 200), "reasons" to reasons)
    }

    private fun route(call: String, body: String): Reply = when (call) {
        "GET /v1/info" -> onAgent { a ->
            Reply(200, Json.obj("api" to 1, "agent" to version, "host" to a.rosHostname, "lampsUnlocked" to a.lampsUnlocked,
                "pairingRequired" to pairing.required()))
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
        // R14 now; volume and voice later. Unknown fields are ignored.
        "POST /v1/settings" -> onAgent { a ->
            val errors = a.updateSettings(Json.field(body, "lowBattery"), Json.field(body, "chargePoint"))
            Reply(if (errors.isEmpty()) 200 else 400, Json.obj("ok" to errors.isEmpty(), "reasons" to errors,
                "lowBattery" to a.settings.lowBattery, "chargePoint" to a.settings.chargePoint))
        }
        // {} puts a code on the robot's screen; {code} trades it for a token.
        "POST /v1/pair" -> {
            val code = Json.field(body, "code")
            if (code != null) {
                val token = pairing.pair(code)
                if (token != null) Reply(200, Json.obj("ok" to true, "token" to token))
                else Reply(403, Json.obj("ok" to false, "reasons" to listOf("Wrong or expired code")))
            } else {
                val busy = onAgent { a -> Reply(if (a.lamp.session != null) 409 else 200, "{}") }.code != 200
                if (busy) Reply(409, Json.obj("ok" to false, "reasons" to listOf("Pair when the robot isn't running UV")))
                else when (val ask = pairing.ask()) {
                    is Pairing.Ask.Showing -> Reply(200, Json.obj("ok" to true, "showing" to true, "forMs" to ask.leftMs))
                    is Pairing.Ask.LockedOut -> Reply(429, Json.obj("ok" to false,
                        "reasons" to listOf("Too many wrong codes: try again in ${(ask.leftMs + 999) / 1000} s")))
                }
            }
        }
        else -> Reply(404, Json.obj("ok" to false, "reasons" to listOf("no such call")))
    }

    companion object {
        /** Section 6: tokens for these, and never for STOP, OFF, pairing or reading state. */
        val NEEDS_TOKEN = setOf("POST /v1/lamp/on", "POST /v1/lease", "POST /v1/sensor", "POST /v1/settings")
        const val PAIR_FIRST = "Pair this phone with the robot first"
    }
}

data class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String) {
    fun header(name: String) = headers[name.lowercase()]
    /** `Authorization: Bearer <token>`. */
    val token: String? get() = header("authorization")?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()
    val isUpgrade: Boolean get() = header("upgrade")?.equals("websocket", ignoreCase = true) == true
}

/**
 * A small HTTP/1.1 server: one request per connection, JSON in and out, local addresses only.
 * `GET /v1/stream` with a WebSocket upgrade hands the connection to [StreamHub] instead.
 */
class MiniHttp(private val port: Int, private val api: Api) {
    private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(4)
    val stream = StreamHub(
        state = { api.handle("GET", "/v1/state", "").json },
        onMessage = { text, token -> api.streamMessage(text, token) },
    )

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
        stream.stop()
        pool.shutdownNow()
    }

    private fun serve(c: Socket) {
        var adopted = false
        try {
            c.soTimeout = 3_000
            val input = BufferedInputStream(c.getInputStream())
            val reply = try {
                if (!isLocal(c.inetAddress)) Reply(403, Json.obj("ok" to false, "reasons" to listOf("local network only")))
                else {
                    val req = readRequest(input)
                    when {
                        req == null -> Reply(400, Json.obj("ok" to false))
                        req.path.substringBefore('?') == STREAM -> upgrade(c, input, req).also { adopted = it == null } ?: return
                        else -> api.handle(req.method, req.path, req.body, req.token)
                    }
                }
            } catch (e: Exception) {
                Reply(500, Json.obj("ok" to false, "reasons" to listOf(e.javaClass.simpleName)))
            }
            write(c.getOutputStream(), reply)
        } catch (_: Exception) {
        } finally {
            if (!adopted) runCatching { c.close() }
        }
    }

    /** Null when the socket now belongs to the stream; otherwise the refusal to send. */
    private fun upgrade(c: Socket, input: java.io.InputStream, req: Request): Reply? {
        val key = req.header("sec-websocket-key")
        if (req.method != "GET" || !req.isUpgrade || key.isNullOrBlank() || req.header("sec-websocket-version") != "13")
            return Reply(426, Json.obj("ok" to false, "reasons" to listOf("$STREAM is a WebSocket (version 13)")))
        if (stream.count >= stream.maxWatchers) return Reply(503, Json.obj("ok" to false, "reasons" to listOf("too many watchers")))
        val out = c.getOutputStream()
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: ${WsFrame.accept(key)}\r\n\r\n").toByteArray())
        out.flush()
        return if (stream.adopt(c, input, req.token)) null else Reply(503, "{}").also { runCatching { c.close() } }
    }

    companion object {
        const val STREAM = "/v1/stream"

        fun isLocal(a: InetAddress) = a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress

        /** Returns method, path, body; null if malformed or too big. */
        fun read(input: InputStream): Triple<String, String, String>? = readRequest(input)?.let { Triple(it.method, it.path, it.body) }

        /** Null if malformed or too big. Reads exactly the request, nothing after it. */
        fun readRequest(input: InputStream): Request? {
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0 || head.length > 8_192) return null
                head.append(b.toChar())
            }
            val lines = head.split("\r\n")
            val parts = lines[0].split(' ')
            if (parts.size < 2) return null
            val headers = lines.drop(1).filter { ':' in it }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (length !in 0..8_192) return null
            val body = ByteArray(length)
            var got = 0
            while (got < length) {
                val r = input.read(body, got, length - got)
                if (r < 0) return null
                got += r
            }
            return Request(parts[0].uppercase(), parts[1], headers, String(body, Charsets.UTF_8))
        }

        private val STATUS = mapOf(200 to "OK", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found",
            409 to "Conflict", 426 to "Upgrade Required", 429 to "Too Many Requests", 503 to "Service Unavailable")

        fun write(out: OutputStream, r: Reply) {
            val body = r.json.toByteArray(Charsets.UTF_8)
            val status = STATUS.getOrDefault(r.code, "Error")
            out.write(("HTTP/1.1 ${r.code} $status\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
            out.write(body)
            out.flush()
        }
    }
}
