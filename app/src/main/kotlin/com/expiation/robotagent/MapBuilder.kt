package com.expiation.robotagent

import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.expiation.robotagent.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// ------------------------------------------------------------------ guarded steps

/**
 * Map work from the robot's own screen, inside the agent's guards: every map change holds
 * [Agent.beginLocalMapChange] (UV, routines and charge trips refused, the robot still), and every
 * motion asks [Agent.screenDrive] first. Blocking: call off the main thread.
 */
internal object MapSteps {
    /** How the current scan started. Survives leaving the page (not an app restart: see [MapWork.saveMapping]). */
    @Volatile var start: MappingStart? = null
    private fun now() = SystemClock.elapsedRealtime()

    private fun <T> mapChange(changesMap: Boolean, block: (MapWork) -> T): T {
        val service = RobotShortcuts.agent()
        val errors = service.call { it.beginLocalMapChange(now()) } ?: error("The robot is not responding.")
        check(errors.isEmpty()) { errors.joinToString("\n") }
        var done = false
        try { return block(RobotShortcuts.work()).also { done = true } }
        // A map change not confirmed keeps its short reservation; a point edit never changes the map.
        finally { service.call { it.finishLocalMapChange(done || !changesMap, invalidatePoints = changesMap) } }
    }

    private fun drive(leavingCharger: Boolean = false) {
        val problems = RobotShortcuts.agent().call { it.screenDrive(now(), leavingCharger) } ?: listOf("The robot is not responding.")
        check(problems.isEmpty()) { problems.first() }
    }

    fun mode(): NavMode? = RobotShortcuts.work().mode()
    fun startMapping() { start = mapChange(true) { it.startMapping() } }
    fun cancelMapping() { mapChange(false) { it.cancelMapping() }; start = null }
    fun saveMapping(name: String): SavedNewMap = mapChange(true) { it.saveMapping(name, start) }.also { start = null }
    fun current(): NavMap? = RobotShortcuts.work().current()
    fun points(): NavPoints = RobotShortcuts.work().points()
    fun addPoint(name: String, taken: List<String>) { mapChange(false) { it.addPointHere(name, taken) } }
    fun renamePoint(p: NavPoint, name: String, taken: List<String>) { mapChange(false) { it.renamePoint(p, name, taken) } }
    fun deletePoint(p: NavPoint) { mapChange(false) { it.deletePoint(p.name) } }
    fun markPile() {
        check(AgentHub.state.value?.charging == true) { "Dock the robot on its charger first." }
        mapChange(false) { it.markPileHere() }
    }

    /** Ends charging, lets the contacts part, then a short step forward off the pile. */
    fun leaveCharger() {
        drive(leavingCharger = true)
        val work = RobotShortcuts.work()
        work.endCharging()
        Thread.sleep(MapWork.UNDOCK_SETTLE_MS)
        drive(leavingCharger = true)
        work.stepOffPile()
    }

    fun dock() { drive(); RobotShortcuts.work().dock() }
}

// ------------------------------------------------------------------ hold-to-drive

/** What the drive pad shows. [problem]: why the arrows can't move the robot now. */
internal data class DriveView(val problem: String? = null, val held: Arrow? = null, val docked: Boolean = false, val note: String? = null)

/**
 * The drive pad's link to the robot, while its page is open: [watch] holds the agent's
 * screen-drive lease and keeps [view] current; a press streams `/cmd/speed` on the [Jog] ramp,
 * asking the agent before every command, so the e-stop, a person, a bumper or UV stop it at once.
 */
internal class DriveSession(private val scope: CoroutineScope) {
    private val state = MutableStateFlow(DriveView())
    val view: StateFlow<DriveView> = state
    private val jog = Jog()
    private val lock = Any()
    private var job: Job? = null
    private val speed by lazy { RobotShortcuts.nav(quick = true) }
    private fun now() = SystemClock.elapsedRealtime()
    private fun gate(): List<String> = AgentHub.service?.call { it.screenDrive(now()) } ?: listOf("The robot is not responding.")

    private fun publish(problem: String? = state.value.problem) = synchronized(lock) {
        state.value = state.value.copy(problem = problem, held = jog.held, note = jog.ended,
            docked = AgentHub.state.value?.charging == true)
    }

    /** While the page is open: hold the lease and show what blocks the arrows. */
    suspend fun watch() {
        while (true) { publish(withContext(Dispatchers.IO) { gate() }.firstOrNull()); delay(500) }
    }

    fun press(a: Arrow) { synchronized(lock) { jog.press(a, now()) }; publish(); start() }
    fun alive() = synchronized(lock) { jog.alive(now()) }
    fun release() { synchronized(lock) { jog.release() }; publish() }

    /** STOP: zero at once, and every other way the robot could be moving called off. */
    fun stop() {
        synchronized(lock) { jog.halt("Stopped.") }
        publish()
        val docked = state.value.docked
        scope.launch(Dispatchers.IO) { RobotShortcuts.work().stopAll(cancelDocking = !docked) }
    }

    /** The page closed: stop, and give the robot back. Not a coroutine: the page's scope is ending. */
    fun close() {
        synchronized(lock) { jog.halt(null) }
        job?.cancel()
        Thread { runCatching { speed.post(MapWork.SPEED, Velocity.ZERO.json()) } }.start()
        AgentHub.service?.post { it.endScreenDrive() }
    }

    private fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val t = now()
                val problems = gate()
                val v = synchronized(lock) { jog.next(t, problems.isEmpty(), problems.firstOrNull()) } ?: break
                val ok = runCatching { speed.post(MapWork.SPEED, v.json()) }.isSuccess
                val giveUp = synchronized(lock) { if (ok) { jog.sent(v); false } else jog.failed() }
                publish(problems.firstOrNull())
                if (giveUp) break
                delay((Jog.TICK_MS - (now() - t)).coerceAtLeast(0))
            }
            publish()
        }
    }
}

// ------------------------------------------------------------------ the live map

/** What the map panel draws. [frame] places things on [image]; [waiting] shows until there is one. */
internal data class MapView(
    val image: ImageBitmap? = null, val frame: NavPicture? = null, val pose: NavPose? = null,
    val points: List<NavPoint> = emptyList(), val pile: NavPoint? = null, val selected: String? = null,
    val waiting: String = "Loading the map…",
)

/** The robot's position twice a second, and the map image: every few seconds while mapping, else on [imageKey]. */
@Composable
internal fun rememberMapFeed(mapping: Boolean, imageKey: Int): State<MapView> {
    val view = remember { mutableStateOf(MapView()) }
    LaunchedEffect(mapping, imageKey) {
        val work = RobotShortcuts.work()
        var imageAt = Long.MIN_VALUE / 2
        var first = true
        while (isActive) {
            val t = SystemClock.elapsedRealtime()
            withContext(Dispatchers.IO) { runCatching { work.pose() }.getOrNull() }?.let { view.value = view.value.copy(pose = it) }
            if (first || (mapping && t - imageAt >= MAP_REFRESH_MS)) {
                first = false; imageAt = t
                val pic = withContext(Dispatchers.IO) { runCatching { work.picture() }.getOrNull()?.let { it to decode(it) } }
                view.value = if (pic?.second != null) view.value.copy(image = pic.second, frame = pic.first)
                else view.value.copy(waiting = if (mapping) "The map appears here as the robot drives." else "No map picture from the robot.")
            }
            delay(500)
        }
    }
    return view
}

private const val MAP_REFRESH_MS = 3_000L

/** The PNG, scaled down on decode so a big map never costs the head unit much memory. */
private fun decode(pic: NavPicture): ImageBitmap? = runCatching {
    val bytes = Base64.decode(pic.pngBase64, Base64.DEFAULT)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

/** The scan in the screen's own colours: free space dark, walls light. Grey-scale in, so red is enough. */
private val MapTint = run {
    val free = Color(0xFF173A52); val wall = Color(0xFFDDEFF5)
    fun row(f: Float, w: Float) = floatArrayOf(f - w, 0f, 0f, 0f, w * 255f)
    ColorFilter.colorMatrix(ColorMatrix(row(free.red, wall.red) + row(free.green, wall.green) + row(free.blue, wall.blue) +
        floatArrayOf(0f, 0f, 0f, 1f, 0f)))
}

@Composable
internal fun MapPanel(view: MapView, modifier: Modifier = Modifier) {
    val text = rememberTextMeasurer()
    Box(modifier.clip(RoundedCornerShape(16.dp)).background(ToolsColors.Panel).border(1.dp, ToolsColors.Line, RoundedCornerShape(16.dp))) {
        val image = view.image
        if (image == null) {
            Text(view.waiting, color = ToolsColors.Muted, fontSize = 18.sp, modifier = Modifier.align(Alignment.Center).padding(24.dp))
            return@Box
        }
        Canvas(Modifier.fillMaxSize().padding(12.dp)) {
            val f = view.frame
            val fw = (f?.width?.takeIf { it > 0 } ?: image.width).toFloat()
            val fh = (f?.height?.takeIf { it > 0 } ?: image.height).toFloat()
            val scale = min(size.width / fw, size.height / fh)
            val left = (size.width - fw * scale) / 2; val top = (size.height - fh * scale) / 2
            drawImage(image, IntOffset.Zero, IntSize(image.width, image.height), IntOffset(left.toInt(), top.toInt()),
                IntSize((fw * scale).toInt(), (fh * scale).toInt()), colorFilter = MapTint)
            if (f == null || !f.placeable) return@Canvas
            fun at(p: NavPose) = Offset(left + f.pixelX(p.x).toFloat() * scale, top + f.pixelY(p.y).toFloat() * scale)
            val label = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            view.pile?.pose?.let { p ->
                val o = at(p)
                drawCircle(ToolsColors.Green, 9.dp.toPx(), o, style = Stroke(3.dp.toPx()))
                drawText(text, "Charger", o + Offset(12.dp.toPx(), -9.dp.toPx()), label.copy(color = ToolsColors.Green))
            }
            for (pt in view.points) {
                val o = at(pt.pose ?: continue)
                val chosen = pt.name == view.selected
                drawCircle(if (chosen) ToolsColors.Amber else ToolsColors.Accent, (if (chosen) 8 else 6).dp.toPx(), o)
                drawText(text, pt.name, o + Offset(10.dp.toPx(), -9.dp.toPx()), if (chosen) label.copy(color = ToolsColors.Amber) else label)
            }
            view.pose?.let { robot(at(it), it.theta) }
        }
    }
}

/** The robot: a disc with a nose, facing [theta] (map frame: anticlockwise from east; the screen's y points down). */
private fun DrawScope.robot(o: Offset, theta: Double) {
    val r = 11.dp.toPx()
    drawCircle(SignColors.Ink, r + 3.dp.toPx(), o)
    drawCircle(ToolsColors.Accent, r, o)
    val nose = o + Offset((cos(theta) * r * 1.9).toFloat(), (-sin(theta) * r * 1.9).toFloat())
    drawLine(ToolsColors.Accent, o, nose, 4.dp.toPx(), StrokeCap.Round)
    drawCircle(Color.White, 3.dp.toPx(), o)
}

// ------------------------------------------------------------------ the drive pad

internal data class PadActions(
    val press: (Arrow) -> Unit = {}, val release: () -> Unit = {}, val alive: () -> Unit = {}, val stop: () -> Unit = {},
    val leaveCharger: () -> Unit = {}, val dock: () -> Unit = {},
)

/**
 * Four hold-to-drive arrows round a STOP. They work only while held: let go and the robot slows
 * to a stop. Greyed, with the reason underneath, whenever the agent says driving isn't safe now.
 */
@Composable
internal fun DrivePad(drive: DriveView, actions: PadActions, busy: Boolean, modifier: Modifier = Modifier) {
    var confirmDock by remember { mutableStateOf(false) }
    val held = drive.held
    LaunchedEffect(held) { while (held != null) { actions.alive(); delay(Jog.ALIVE_MS) } }
    val allowed = drive.problem == null && !busy
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        val cell = 76.dp
        @Composable fun arrow(a: Arrow, angle: Float) = PadKey(a.word, angle, pressed = held == a, enabled = allowed, cell = cell,
            onDown = { actions.press(a) }, onUp = actions.release)
        Row { Spacer(Modifier.size(cell)); arrow(Arrow.FORWARD, 0f); Spacer(Modifier.size(cell)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            arrow(Arrow.LEFT, -90f)
            Box(Modifier.size(cell).padding(6.dp).clip(CircleShape).background(ToolsColors.Red).clickable(onClick = actions.stop),
                contentAlignment = Alignment.Center) { Text("STOP", color = SignColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
            arrow(Arrow.RIGHT, 90f)
        }
        Row { Spacer(Modifier.size(cell)); arrow(Arrow.BACK, 180f); Spacer(Modifier.size(cell)) }
        Spacer(Modifier.height(10.dp))
        val line = when {
            drive.problem != null -> drive.problem
            held != null -> " "
            drive.note != null && drive.note != "Stopped." -> drive.note
            else -> "Hold an arrow to drive."
        }
        Text(line, color = if (drive.problem != null || (held == null && drive.note != null && drive.note != "Stopped.")) ToolsColors.Amber else ToolsColors.Muted,
            fontSize = 16.sp, lineHeight = 20.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.heightIn(min = 40.dp))
        Spacer(Modifier.height(6.dp))
        if (drive.docked) QuietButton("Leave charger", enabled = !busy, onClick = actions.leaveCharger)
        else QuietButton("Dock on charger", enabled = !busy && held == null, onClick = { confirmDock = true })
    }
    if (confirmDock) AlertDialog(onDismissRequest = { confirmDock = false }, title = { Text("Dock on the charger?") },
        text = { Text("Park it about 1 m in front of the charger, back first.") },
        confirmButton = { TextButton(onClick = { confirmDock = false; actions.dock() }) { Text("Dock") } },
        dismissButton = { TextButton(onClick = { confirmDock = false }) { Text("Cancel") } })
}

@Composable
private fun PadKey(word: String, angle: Float, pressed: Boolean, enabled: Boolean, cell: androidx.compose.ui.unit.Dp, onDown: () -> Unit, onUp: () -> Unit) {
    val down by rememberUpdatedState(onDown); val up by rememberUpdatedState(onUp)
    Box(Modifier.size(cell).padding(6.dp).semantics { contentDescription = word }.clip(RoundedCornerShape(18.dp))
        .background(if (pressed) ToolsColors.Accent else ToolsColors.Panel)
        .border(1.dp, if (pressed) ToolsColors.Accent else ToolsColors.Line, RoundedCornerShape(18.dp))
        .alpha(if (enabled) 1f else 0.35f)
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                awaitFirstDown()
                // Always a let-go, even if the gesture is cut off (the pad greyed out mid-press).
                try { down(); waitForUpOrCancellation() } finally { up() }
            }
        }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(28.dp)) {
            rotate(angle) {
                val ink = if (pressed) SignColors.Ink else Color.White
                val w = 4.dp.toPx()
                drawLine(ink, Offset(size.width * .18f, size.height * .66f), Offset(size.width * .5f, size.height * .3f), w, StrokeCap.Round)
                drawLine(ink, Offset(size.width * .5f, size.height * .3f), Offset(size.width * .82f, size.height * .66f), w, StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun MainButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Button(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(12.dp), modifier = modifier.heightIn(min = 56.dp),
        colors = ButtonDefaults.buttonColors(containerColor = ToolsColors.Accent, contentColor = SignColors.Ink)) { Text(text, fontSize = 19.sp) }

@Composable
internal fun QuietButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, tone: Color = ToolsColors.Accent, onClick: () -> Unit) =
    OutlinedButton(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(12.dp), modifier = modifier.heightIn(min = 52.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (enabled) tone.copy(alpha = .6f) else ToolsColors.Line),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = tone)) { Text(text, fontSize = 17.sp) }

/** One, two, three, with the step under way lit. */
@Composable
private fun Steps(now: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        listOf("Start", "Drive", "Save").forEachIndexed { i, word ->
            val lit = i == now; val past = i < now
            Box(Modifier.size(26.dp).clip(CircleShape).background(if (lit) ToolsColors.Accent else if (past) ToolsColors.Green else ToolsColors.Panel),
                contentAlignment = Alignment.Center) { Text("${i + 1}", color = if (lit || past) SignColors.Ink else ToolsColors.Muted, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            Text(word, color = if (lit) Color.White else ToolsColors.Muted, fontSize = 16.sp, modifier = Modifier.padding(start = 8.dp, end = if (i < 2) 18.dp else 0.dp))
        }
    }
}

// ------------------------------------------------------------------ new map

internal enum class MapStage { INTRO, MAPPING, SAVED }

/** New map, start to finish: start on the charger, drive round, save. Then on to its points. */
@Composable
internal fun MapStudio(onBack: () -> Unit, onPoints: () -> Unit) {
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<MapStage?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf<SavedNewMap?>(null) }
    val st by AgentHub.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        // Already mapping (the page was left, or the phone started it): carry on where it is.
        stage = withContext(Dispatchers.IO) { runCatching { MapSteps.mode() }.getOrNull() }
            .let { if (it == NavMode.MAPPING || it == NavMode.EXTENDING) MapStage.MAPPING else MapStage.INTRO }
    }
    fun step(what: String, block: () -> Unit, then: () -> Unit) { scope.launch {
        busy = what; notice = null
        try { withContext(Dispatchers.IO) { block() }; then() }
        catch (c: kotlinx.coroutines.CancellationException) { throw c }
        catch (e: Exception) { notice = e.message ?: "The robot could not do that. Try again." }
        finally { busy = null }
    } }
    val session = remember { DriveSession(scope) }
    DisposableEffect(Unit) { onDispose { session.close() } }
    val drive by session.view.collectAsStateWithLifecycle()
    val mapping = stage == MapStage.MAPPING
    if (mapping) LaunchedEffect(Unit) { session.watch() }
    val map by rememberMapFeed(mapping = mapping, imageKey = if (mapping) 1 else 0)
    var leaving by remember { mutableStateOf(false) }
    val back: () -> Unit = { if (mapping) { leaving = true } else onBack() }
    if (androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current != null) BackHandler(onBack = back)
    MapStudioContent(stage ?: MapStage.INTRO, if (mapping) map else MapView(), drive, docked = st?.charging == true, loading = stage == null,
        busy = busy, notice = notice, saved = saved, onBack = back,
        onStart = { step("Starting…", MapSteps::startMapping) { stage = MapStage.MAPPING } },
        onSave = { name -> step("Saving the map…", { saved = MapSteps.saveMapping(name) }) { stage = MapStage.SAVED } },
        onPoints = onPoints, onDone = onBack,
        pad = PadActions(session::press, session::release, session::alive, session::stop,
            leaveCharger = { step("Leaving the charger…", MapSteps::leaveCharger) {} },
            dock = { step("Docking…", MapSteps::dock) {} }))
    if (leaving) AlertDialog(onDismissRequest = { leaving = false }, title = { Text("Stop mapping?") },
        text = { Text("The new map will not be saved.") },
        confirmButton = { TextButton(onClick = { leaving = false; step("Stopping…", MapSteps::cancelMapping) { onBack() } }) { Text("Stop and discard") } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("Keep mapping") } })
}

@Composable
internal fun MapStudioContent(
    stage: MapStage, map: MapView = MapView(), drive: DriveView = DriveView(), docked: Boolean = false, loading: Boolean = false,
    busy: String? = null, notice: String? = null, saved: SavedNewMap? = null,
    onBack: () -> Unit = {}, onStart: () -> Unit = {}, onSave: (String) -> Unit = {}, onPoints: () -> Unit = {}, onDone: () -> Unit = {},
    pad: PadActions = PadActions(),
) {
    var naming by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(ToolsColors.Background).padding(horizontal = 40.dp, vertical = 12.dp)) {
        SettingsHeading("New map", if (stage == MapStage.MAPPING) "Stop mapping" else "Maps", onBack) {
            Steps(when (stage) { MapStage.INTRO -> 0; MapStage.MAPPING -> 1; MapStage.SAVED -> 3 })
        }
        notice?.let { Text(it, color = ToolsColors.Amber, fontSize = 17.sp, modifier = Modifier.padding(top = 6.dp)) }
        Spacer(Modifier.height(14.dp))
        when {
            loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = ToolsColors.Accent) }
            stage == MapStage.INTRO -> Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp)).background(ToolsColors.Panel).padding(28.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp)) {
                    Tip(1, "Start on the charger.")
                    Tip(2, "Drive slowly through every room.")
                    Tip(3, "Finish on the charger and save.")
                }
                Column(Modifier.width(300.dp).fillMaxHeight(), verticalArrangement = Arrangement.Bottom) {
                    ReadyLine(docked, if (docked) "On the charger" else "Not on the charger")
                    Spacer(Modifier.height(18.dp))
                    MainButton(busy ?: "Start mapping", enabled = busy == null, modifier = Modifier.fillMaxWidth(), onClick = onStart)
                }
            }
            stage == MapStage.MAPPING -> Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                MapPanel(map, Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(300.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    DrivePad(drive, pad, busy != null)
                    Spacer(Modifier.weight(1f))
                    MainButton(busy ?: "Save map", enabled = busy == null && drive.held == null, modifier = Modifier.fillMaxWidth()) { naming = true }
                }
            }
            else -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Canvas(Modifier.size(64.dp)) {
                        drawCircle(ToolsColors.Green, size.minDimension / 2)
                        val w = 6.dp.toPx()
                        drawLine(SignColors.Ink, Offset(size.width * .28f, size.height * .52f), Offset(size.width * .45f, size.height * .68f), w, StrokeCap.Round)
                        drawLine(SignColors.Ink, Offset(size.width * .45f, size.height * .68f), Offset(size.width * .74f, size.height * .36f), w, StrokeCap.Round)
                    }
                    Spacer(Modifier.height(18.dp))
                    Text("${saved?.name ?: "The map"} is saved" + if (saved?.inUse != false) " and in use." else ".", color = Color.White, fontSize = 28.sp)
                    if (saved?.inUse == false) Text("Choose it in Maps to use it.", color = ToolsColors.Muted, fontSize = 19.sp, modifier = Modifier.padding(top = 8.dp))
                    Spacer(Modifier.height(28.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        QuietButton("Done", onClick = onDone, modifier = Modifier.width(160.dp))
                        if (saved?.inUse != false) MainButton("Add points", modifier = Modifier.width(220.dp), onClick = onPoints)
                    }
                }
            }
        }
    }
    if (naming) NameDialog("Save the new map", "Map name", "", MapWork::mapNameProblem, "Save",
        onDismiss = { naming = false }) { naming = false; onSave(it) }
}

@Composable
private fun Tip(n: Int, title: String) = Row(verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(36.dp).clip(CircleShape).background(ToolsColors.Accent), contentAlignment = Alignment.Center) {
        Text("$n", color = SignColors.Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
    Text(title, color = Color.White, fontSize = 24.sp, modifier = Modifier.padding(start = 18.dp))
}

@Composable
private fun ReadyLine(ok: Boolean, title: String) = Row(verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(12.dp).clip(CircleShape).background(if (ok) ToolsColors.Green else ToolsColors.Amber))
    Text(title, color = Color.White, fontSize = 19.sp, modifier = Modifier.padding(start = 12.dp))
}

@Composable
private fun NameDialog(title: String, label: String, initial: String, problem: (String) -> String?, confirm: String,
                       onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
    val why = problem(name.text)
    val focus = remember { FocusRequester() }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(label) }, isError = why != null && name.text.isNotEmpty(),
                supportingText = { Text(if (name.text.isEmpty()) " " else why ?: " ") }, modifier = Modifier.focusRequester(focus))
        },
        confirmButton = { TextButton(onClick = { onConfirm(name.text.trim()) }, enabled = why == null) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

// ------------------------------------------------------------------ disinfection points

/** The points on the map in use: drive to a spot, add it; mark the charger docked; rename or delete. */
@Composable
internal fun PointsStudio(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var points by remember { mutableStateOf<NavPoints?>(null) }
    var mapName by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val st by AgentHub.state.collectAsStateWithLifecycle()
    suspend fun reload() {
        try {
            val (p, m) = withContext(Dispatchers.IO) { MapSteps.points() to runCatching { MapSteps.current() }.getOrNull() }
            points = p; m?.let { mapName = it.name }
            if (p.points.none { it.name == selected }) selected = null
        } catch (c: kotlinx.coroutines.CancellationException) { throw c }
        catch (e: Exception) { notice = e.message ?: "Couldn't read the points. Try again." }
    }
    LaunchedEffect(Unit) { reload() }
    fun step(what: String, block: () -> Unit) { scope.launch {
        busy = what; notice = null
        try { withContext(Dispatchers.IO) { block() } }
        catch (c: kotlinx.coroutines.CancellationException) { throw c }
        catch (e: Exception) { notice = e.message ?: "The robot could not do that. Try again." }
        finally { reload(); busy = null }
    } }
    val session = remember { DriveSession(scope) }
    DisposableEffect(Unit) { onDispose { session.close() } }
    LaunchedEffect(Unit) { session.watch() }
    val drive by session.view.collectAsStateWithLifecycle()
    val feed by rememberMapFeed(mapping = false, imageKey = 0)
    if (androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current != null) BackHandler(onBack = onBack)
    val taken = points?.points?.map { it.name }.orEmpty()
    PointsStudioContent(mapName, feed.copy(points = points?.points.orEmpty(), pile = points?.pile, selected = selected), drive,
        points = points, docked = st?.charging == true, moving = st?.moving == true, selected = selected,
        busy = busy, notice = notice, onBack = onBack, onSelect = { selected = if (selected == it) null else it },
        onAdd = { name -> step("Saving…", { MapSteps.addPoint(name, taken) }) },
        onRename = { p, name -> step("Renaming…", { MapSteps.renamePoint(p, name, taken) }); selected = name },
        onDelete = { p -> step("Deleting…", { MapSteps.deletePoint(p) }) },
        onMarkPile = { step("Marking…", MapSteps::markPile) },
        pad = PadActions(session::press, session::release, session::alive, session::stop,
            leaveCharger = { step("Leaving the charger…", MapSteps::leaveCharger) },
            dock = { step("Docking…", MapSteps::dock) }))
}

@Composable
internal fun PointsStudioContent(
    mapName: String?, map: MapView = MapView(), drive: DriveView = DriveView(), points: NavPoints? = null,
    docked: Boolean = false, moving: Boolean = false, selected: String? = null,
    busy: String? = null, notice: String? = null,
    onBack: () -> Unit = {}, onSelect: (String) -> Unit = {}, onAdd: (String) -> Unit = {}, onRename: (NavPoint, String) -> Unit = { _, _ -> },
    onDelete: (NavPoint) -> Unit = {}, onMarkPile: () -> Unit = {}, pad: PadActions = PadActions(),
) {
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<NavPoint?>(null) }
    var deleting by remember { mutableStateOf<NavPoint?>(null) }
    var marking by remember { mutableStateOf(false) }
    val list = points?.points.orEmpty()
    val canMark = busy == null && points != null && !moving && drive.held == null
    Column(Modifier.fillMaxSize().background(ToolsColors.Background).padding(horizontal = 40.dp, vertical = 12.dp)) {
        SettingsHeading("Disinfection points", "Maps", onBack) {
            mapName?.let { Text("Map: $it", color = ToolsColors.Muted, fontSize = 17.sp) }
        }
        notice?.let { Text(it, color = ToolsColors.Amber, fontSize = 17.sp, modifier = Modifier.padding(top = 4.dp)) }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.width(272.dp).fillMaxHeight()) {
                // The charger first: routines and Go to charger need it, and it is marked docked.
                val pile = points?.pile
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ToolsColors.Panel).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(if (pile != null) ToolsColors.Green else ToolsColors.Amber))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("Charger", color = Color.White, fontSize = 19.sp)
                        Text(if (pile != null) "Marked" else "Not marked", color = ToolsColors.Muted, fontSize = 15.sp)
                    }
                    TextButton(onClick = { marking = true }, enabled = canMark && docked) {
                        Text(if (pile != null) "Mark again" else "Mark here", color = if (canMark && docked) ToolsColors.Accent else ToolsColors.Muted, fontSize = 17.sp)
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(if (list.isEmpty()) "Points" else "Points · ${list.size}", color = ToolsColors.Muted, fontSize = 16.sp, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
                if (points == null) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (notice == null) CircularProgressIndicator(color = ToolsColors.Accent) else Text("Points unavailable", color = ToolsColors.Muted, fontSize = 18.sp)
                } else if (list.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().padding(4.dp)) {
                    Text("No points yet", color = ToolsColors.Muted, fontSize = 18.sp)
                } else LazyColumn(Modifier.weight(1f)) {
                    items(list, key = { it.name }) { p ->
                        val open = p.name == selected
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (open) ToolsColors.Panel else Color.Transparent)
                            .clickable(enabled = busy == null) { onSelect(p.name) }.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text(p.name, color = if (open) ToolsColors.Amber else Color.White, fontSize = 20.sp)
                            if (open) Row {
                                TextButton(onClick = { renaming = p }, enabled = busy == null, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("Rename", color = ToolsColors.Accent, fontSize = 17.sp) }
                                Spacer(Modifier.width(18.dp))
                                TextButton(onClick = { deleting = p }, enabled = busy == null, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("Delete", color = ToolsColors.Amber, fontSize = 17.sp) }
                            }
                        }
                    }
                }
            }
            MapPanel(map, Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.width(240.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                DrivePad(drive, pad, busy != null)
                Spacer(Modifier.weight(1f))
                MainButton(busy ?: "Add point here", enabled = canMark, modifier = Modifier.fillMaxWidth()) { adding = true }
            }
        }
    }
    val taken = list.map { it.name }
    if (adding) NameDialog("Add a point here", "Point name", MapWork.suggestName(taken), { MapWork.pointNameProblem(it, taken) }, "Add",
        onDismiss = { adding = false }) { adding = false; onAdd(it) }
    renaming?.let { p -> NameDialog("Rename ${p.name}", "Point name", p.name, { if (it.trim() == p.name) "Type a new name." else MapWork.pointNameProblem(it, taken - p.name) },
        "Rename", onDismiss = { renaming = null }) { renaming = null; onRename(p, it) } }
    deleting?.let { p -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete ${p.name}?") },
        text = { Text("This can’t be undone.") },
        confirmButton = { TextButton(onClick = { deleting = null; onDelete(p) }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }) }
    if (marking) AlertDialog(onDismissRequest = { marking = false }, title = { Text(if (points?.pile != null) "Mark the charger again?" else "Mark the charger here?") },
        confirmButton = { TextButton(onClick = { marking = false; onMarkPile() }) { Text("Mark charger") } },
        dismissButton = { TextButton(onClick = { marking = false }) { Text("Cancel") } })
}
