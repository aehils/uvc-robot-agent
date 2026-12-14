package com.expiation.robotagent.core

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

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
    /** [from]: the caller's address, so pairing's try gap is each caller's own. */
    fun handle(method: String, path: String, body: String, token: String? = null, from: String? = null): Reply {
        val call = "$method ${path.substringBefore('?')}"
        if (call in NEEDS_TOKEN && !pairing.allows(token)) return Reply(401, Json.obj("ok" to false, "reasons" to listOf(PAIR_FIRST)))
        // R27: any call means someone is there. One that names its phone also ends R25's wait.
        val who = Json.field(body, "controller")?.takeIf { it.isNotBlank() && call in NEEDS_TOKEN }
        // Which phone this is, so its routines stay while it's here ([PhoneRoutines]).
        val caller = PhoneRoutines.keyOf(token, from)
        onAgent { a -> a.phoneSeen(now(), who, caller); OK }
        return route(call, body, from, caller)
    }

    /** A text message on the stream. Only `{"lease":"<controller>", "token"?}` means anything. */
    fun streamMessage(text: String, upgradeToken: String?): String? {
        val controller = Json.field(text, "lease") ?: return Json.obj("ok" to false, "reasons" to listOf("unknown message"))
        val r = handle("POST", "/v1/lease", Json.obj("controller" to controller), Json.field(text, "token") ?: upgradeToken)
        val reasons = if (r.code == 401) listOf(PAIR_FIRST) else if (r.code != 200) listOf("Not this phone's run, or no run") else emptyList()
        return Json.obj("lease" to controller, "ok" to (r.code == 200), "reasons" to reasons)
    }

    private fun route(call: String, body: String, from: String?, caller: String?): Reply = when (call) {
        "GET /v1/info" -> onAgent { a ->
            Reply(200, Json.obj("api" to 1, "agent" to version, "host" to a.rosHostname, "lampsUnlocked" to a.lampsUnlocked,
                "pairingRequired" to pairing.required()))
        }
        "GET /v1/state" -> onAgent { a -> Reply(200, a.snapshot(now(), wall(), caller).toJson()) }
        "POST /v1/stop", "POST /v1/lamp/off" -> onAgent { a ->
            a.stop("Stopped from a phone: " + (Json.field(body, "reason") ?: "no reason given").take(80), now(), fromPhone = call == "POST /v1/stop")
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
        // R14 and the voice's volume (R13). Unknown fields are ignored.
        "POST /v1/settings" -> onAgent { a ->
            val errors = a.updateSettings(Json.field(body, "lowBattery"), Json.field(body, "chargePoint"), Json.field(body, "controller"),
                Json.field(body, "voiceVolume"))
            Reply(if (errors.isEmpty()) 200 else 400, Json.obj("ok" to errors.isEmpty(), "reasons" to errors,
                "lowBattery" to a.settings.lowBattery, "chargePoint" to a.settings.chargePoint, "voiceVolume" to a.settings.voiceVolume))
        }
        // The robot says its test line at the set volume. Never while lamps or a routine run.
        "POST /v1/voice/test" -> onAgent { a ->
            val errors = a.askVoiceTest()
            Reply(if (errors.isEmpty()) 200 else 409, Json.obj("ok" to errors.isEmpty(), "reasons" to errors))
        }
        // {} puts a code on the robot's screen; {code} trades it for a token.
        "POST /v1/pair" -> {
            val code = Json.field(body, "code")
            if (code != null) when (val r = pairing.pair(code, from)) {
                is Pairing.Result.Paired -> Reply(200, Json.obj("ok" to true, "token" to r.token))
                Pairing.Result.Wrong -> Reply(403, Json.obj("ok" to false, "expired" to false, "reasons" to listOf(WRONG_CODE)))
                Pairing.Result.Expired -> Reply(403, Json.obj("ok" to false, "expired" to true, "reasons" to listOf(CODE_EXPIRED)))
                Pairing.Result.TooFast -> Reply(429, Json.obj("ok" to false, "expired" to false, "reasons" to listOf("Too fast: try again in a moment")))
            } else {
                val busy = onAgent { a -> Reply(if (a.lamp.session != null) 409 else 200, "{}") }.code != 200
                if (busy) Reply(409, Json.obj("ok" to false, "reasons" to listOf("Pair when the robot isn't running UV")))
                else Reply(200, Json.obj("ok" to true, "showing" to true, "forMs" to pairing.ask()))
            }
        }
        // ---- Phase 2: routines and reports kept on the robot (R22), run on it (R20, R21)
        // `routines`: saved on the robot. `phones` (added 2026-11-10): each connected phone's, newest first, `mine` for the caller's.
        "GET /v1/routines" -> onAgent { a ->
            Reply(200, Json.obj("routines" to Json.Raw(DisinfectionTask.listToJson(a.task.routines)),
                "phones" to Json.Raw(a.task.phones.lists.joinToString(",", "[", "]") { p ->
                    Json.obj("name" to p.name, "label" to p.label, "rev" to p.rev, "mine" to (p.key == caller),
                        "count" to p.routines.size, "routines" to Json.Raw(DisinfectionTask.listToJson(p.routines)))
                })))
        }
        "GET /v1/reports" -> onAgent { a -> Reply(200, Json.obj("reports" to Json.Raw(TaskReport.listToJson(a.task.reports)))) }
        "POST /v1/routines/save" -> {
            val task = (Json.parseOrNull(body) as? Map<*, *>)?.get("task") as? Map<*, *>
            val parsed = task?.let { runCatching { DisinfectionTask.fromJson(it) }.getOrNull() }
            if (parsed == null) Reply(400, Json.obj("ok" to false, "reasons" to listOf("task is missing or can't be read")))
            else onAgent { a ->
                val saved = a.task.saveRoutine(parsed)
                if (saved == null) Reply(400, Json.obj("ok" to false, "reasons" to listOf("A routine needs a name and a point")))
                else Reply(200, Json.obj("ok" to true, "task" to Json.Raw(DisinfectionTask.toJson(saved))))
            }
        }
        // {routines:[...], rev, name?, controller?}: a phone hands over its whole list, in place of its own last one
        // only. Held while it's connected, apart from the routines saved on the robot, never saved ([PhoneRoutines]).
        "POST /v1/routines/replace" -> {
            val o = Json.parseOrNull(body) as? Map<*, *>
            val list = o?.get("routines") as? List<*>
            if (list == null) Reply(400, Json.obj("ok" to false, "reasons" to listOf("routines is missing or can't be read")))
            else {
                val parsed = list.mapNotNull { (it as? Map<*, *>)?.let { m -> runCatching { DisinfectionTask.fromJson(m) }.getOrNull() } }
                val rev = (o["rev"] as? String)?.takeIf { it.isNotBlank() }
                val name = (o["name"] as? String)?.takeIf { it.isNotBlank() }
                val controller = (o["controller"] as? String)?.takeIf { it.isNotBlank() }
                onAgent { a ->
                    val kept = a.task.replacePhoneRoutines(caller ?: "?", name, controller, parsed, rev, now())
                    Reply(200, Json.obj("ok" to true, "count" to kept.routines.size, "rev" to kept.rev))
                }
            }
        }
        "POST /v1/routines/delete" -> {
            val id = Json.field(body, "id")
            onAgent { a ->
                val ok = id != null && a.task.deleteRoutine(id)
                Reply(if (ok) 200 else 409, Json.obj("ok" to ok, "reasons" to if (ok) emptyList() else listOf("No such routine, or it is the one running")))
            }
        }
        // {id} of a saved routine, or {task} (START DISINFECTION and TEST ROUTE, built by the phone),
        // with the map's {points:[{name,x,y}]} and {pile} (null: none), {requestId, controller}.
        "POST /v1/task/start" -> {
            val o = Json.parseOrNull(body) as? Map<*, *>
            val requestId = o?.get("requestId") as? String
            val controller = o?.get("controller") as? String
            if (o == null || requestId.isNullOrBlank() || controller.isNullOrBlank()) {
                Reply(400, Json.obj("ok" to false, "reasons" to listOf("requestId and controller are required")))
            } else onAgent { a ->
                (o["points"] as? List<*>)?.let { list ->
                    val pts = list.mapNotNull { p -> (p as? Map<*, *>)?.let { m ->
                        (m["name"] as? String)?.let { TaskPoint(it, (m["x"] as? Number)?.toDouble(), (m["y"] as? Number)?.toDouble()) } } }
                    a.task.setPoints(pts, o["pile"] as? String, o.containsKey("pile"))
                }
                val inline = (o["task"] as? Map<*, *>)?.let { runCatching { DisinfectionTask.fromJson(it) }.getOrNull() }
                val task = inline ?: (o["id"] as? String)?.let { id -> a.task.findRoutine(id, caller) }
                if (task == null) Reply(404, Json.obj("ok" to false, "requestId" to requestId, "reasons" to listOf("No such routine on this robot")))
                else {
                    val d = a.task.start(task, controller, requestId, a.robotNow(now()))
                    Reply(if (d.accepted) 200 else 409, Json.obj("ok" to d.accepted, "requestId" to requestId, "reasons" to d.reasons))
                }
            }
        }
        // Makes the robot safer, so no token, like STOP.
        "POST /v1/task/pause" -> onAgent { a ->
            val ok = a.task.pause(a.robotNow(now()))
            Reply(200, Json.obj("ok" to true, "paused" to ok))
        }
        "POST /v1/task/end" -> onAgent { a ->
            a.task.end("Task ended from the app" + (Json.field(body, "reason")?.let { ": " + it.take(80) } ?: ""), a.robotNow(now()))
            Reply(200, Json.obj("ok" to true))
        }
        "POST /v1/task/resume" -> {
            val controller = Json.field(body, "controller")
            if (controller.isNullOrBlank()) Reply(400, Json.obj("ok" to false, "reasons" to listOf("controller is required")))
            else onAgent { a ->
                val why = a.task.resume(controller, a.robotNow(now()))
                Reply(if (why.isEmpty()) 200 else 409, Json.obj("ok" to why.isEmpty(), "reasons" to why))
            }
        }
        // Trips this phone didn't send (the robot's screen, Resume, another phone, a charge trip):
        // Cancel needs no token, like STOP; Resume drives, so it does.
        "POST /v1/trip/cancel" -> onAgent { a -> answer(a.cancelTrip(now())) }
        "POST /v1/trip/resume" -> onAgent { a -> answer(a.resumeStoppedTrip(now())) }
        else -> Reply(404, Json.obj("ok" to false, "reasons" to listOf("no such call")))
    }

    private fun answer(why: List<String>) = Reply(if (why.isEmpty()) 200 else 409, Json.obj("ok" to why.isEmpty(), "reasons" to why))

    companion object {
        /** Section 6: tokens for these, and never for STOP, OFF, pairing or reading state. */
        val NEEDS_TOKEN = setOf("POST /v1/lamp/on", "POST /v1/lease", "POST /v1/sensor", "POST /v1/settings", "POST /v1/voice/test",
            "POST /v1/task/start", "POST /v1/task/resume", "POST /v1/routines/save", "POST /v1/routines/delete",
            "POST /v1/routines/replace", "POST /v1/trip/resume")
        const val PAIR_FIRST = "Pair this phone with the robot first"
        const val WRONG_CODE = "Wrong code: check the robot's screen"
        const val CODE_EXPIRED = "This code has expired"
        private val OK = Reply(200, "{}")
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
    // Bound pending clients as well as workers: broken/slow clients must not accumulate
    // sockets and request objects indefinitely. Active streams are owned by StreamHub.
    private val pool = ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(16))
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    val stream = StreamHub(
        // As the watcher's own GET /v1/state would be: its routines' rev, and it counts as a phone that's here.
        state = { token, from -> api.handle("GET", "/v1/state", "", token, from).json },
        onMessage = { text, token -> api.streamMessage(text, token) },
    )

    fun start(): Int {
        val s = ServerSocket(port)
        server = s
        Thread({
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: Exception) { break }
                clients += c
                try {
                    pool.execute { serve(c) }
                } catch (_: RejectedExecutionException) {
                    clients -= c
                    runCatching { c.close() }
                }
            }
        }, "agent-http").apply { isDaemon = true }.start()
        return s.localPort
    }

    fun stop() {
        server?.close()
        stream.stop()
        pool.shutdownNow()
        for (c in clients) runCatching { c.close() }
        clients.clear()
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
                        else -> api.handle(req.method, req.path, req.body, req.token, c.inetAddress.hostAddress)
                    }
                }
            } catch (e: Exception) {
                Reply(500, Json.obj("ok" to false, "reasons" to listOf(e.javaClass.simpleName)))
            }
            write(c.getOutputStream(), reply)
        } catch (_: Exception) {
        } finally {
            clients -= c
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
        /** A routine with 20 stops and a map's points fit with room to spare. */
        const val MAX_BODY = 65_536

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
            if (length !in 0..MAX_BODY) return null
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
