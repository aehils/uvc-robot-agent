package com.expiation.robotagent

import android.content.Intent
import android.os.Bundle
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.expiation.robotagent.core.AgentState
import com.expiation.robotagent.core.Fault
import com.expiation.robotagent.core.LampState
import com.expiation.robotagent.core.LogLine
import com.expiation.robotagent.core.SensorTracker
import com.expiation.robotagent.core.Tuning
import com.expiation.robotagent.core.Samples
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * R12: the robot's own screen. People around the robot see one full-screen sign
 * ([Signboard]); the engineering view is behind a 3-second press on the footer.
 *
 * Preview, to check signs on the real screen with nothing switched on:
 *   adb shell am start -n com.expiation.robotagent/.MainActivity --es preview UV_ON   (any Page name, or "cycle")
 */
class MainActivity : ComponentActivity() {
    private val preview = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        startForegroundService(Intent(this, AgentService::class.java))
        preview.value = intent?.getStringExtra("preview")
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = SignColors.CalmGreen, onPrimary = SignColors.Ink, surface = SignColors.Ink, background = SignColors.Calm, onSurface = SignColors.White)) { Root(preview, onExit = ::finishAndRemoveTask) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        preview.value = intent.getStringExtra("preview")
    }

    override fun onResume() {
        super.onResume()
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

@Composable
private fun Root(preview: MutableState<String?>, onExit: () -> Unit) {
    val st by AgentHub.state.collectAsStateWithLifecycle()
    var engineering by remember { mutableStateOf(false) }
    var wifi by remember { mutableStateOf(false) }
    val p = preview.value
    val liveSign = com.expiation.robotagent.core.Signage.of(st)
    val publicWarning = liveSign.level in setOf(
        com.expiation.robotagent.core.Level.DANGER, com.expiation.robotagent.core.Level.WARNING,
        com.expiation.robotagent.core.Level.CAUTION, com.expiation.robotagent.core.Level.STOP)
    // A real warning must remain visible even during setup or a sample preview.
    LaunchedEffect(publicWarning) {
        if (publicWarning) { engineering = false; wifi = false; preview.value = null }
    }
    when {
        publicWarning -> Signboard(st, onExit = onExit)
        wifi -> WifiSetupScreen(onDone = { wifi = false })
        engineering -> Screen(onDone = { engineering = false }, onPreview = { preview.value = "cycle"; engineering = false },
            onWifi = { wifi = true; engineering = false })
        p != null -> PreviewBoard(p, onEnd = { preview.value = null }, onExit = onExit)
        else -> {
            val code by AgentHub.pairCode.collectAsStateWithLifecycle()
            val expired by AgentHub.pairExpired.collectAsStateWithLifecycle()
            Signboard(st, pairCode = code, pairExpired = expired, onPairRefresh = { AgentHub.showPairCode() },
                onEngineering = { engineering = true }, onExit = onExit)
        }
    }
}

/** Sample states drawn on the real screen. */
@Composable
private fun PreviewBoard(which: String, onEnd: () -> Unit, onExit: () -> Unit) {
    val pages = Samples.all
    var i by remember(which) { mutableIntStateOf(pages.indexOfFirst { it.first.name == which }.coerceAtLeast(0)) }
    if (which == "cycle") LaunchedEffect(Unit) { while (true) { delay(5_000); i = (i + 1) % pages.size } }
    Signboard(pages[i].second, preview = true, onEndPreview = onEnd, onExit = onExit)
}

private val Bg = Color(0xFF102D46)
private val Panel = Color(0xFF173B58)
private val Green = Color(0xFF236B91)
private val Amber = Color(0xFFE0A100)
private val Red = Color(0xFFC8102E)
private val Violet = Color(0xFF7B4DFF)
private val Dim = Color(0xFFB6CADA)

/** Engineering view: status, log, tests. */
@Composable
internal fun Screen(onDone: () -> Unit, onPreview: () -> Unit, onWifi: () -> Unit) {
    val st by AgentHub.state.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().background(Bg).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Headline(st, Modifier.weight(1f))

        }
        Spacer(Modifier.height(10.dp))
        Row {
            listOf("Status", "Log").forEachIndexed { i, name ->
                FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(name, fontSize = 18.sp) },
                    modifier = Modifier.padding(end = 8.dp))
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = onWifi, modifier = Modifier.padding(end = 8.dp)) { Text("Wi-Fi setup") }
            OutlinedButton(onClick = onPreview, modifier = Modifier.padding(end = 8.dp)) { Text("Preview signs") }
            Button(onClick = onDone) { Text("Done") }
        }
        Spacer(Modifier.height(8.dp))
        if (tab == 0) Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { StatusTab(st) } else LogTab(st)
    }
}

@Composable
private fun Headline(st: AgentState?, modifier: Modifier) {
    val now = st
    val hard = now?.faults?.filter { it != Fault.LOCKED.name && it != Fault.PERSON.name }.orEmpty()
    val (word, sub, color) = when {
        now == null -> Triple("STARTING", "", Panel)
        now.lamp is LampState.On -> Triple("UV ON · STAY OUT", "${clock(now.lampLeftMs)} left", Violet)
        now.lamp is LampState.Countdown -> Triple("UV IN ${clock(now.countdownLeftMs)}", "then ${clock(now.lampLeftMs)} of UV · leave the room", Amber)
        now.lamp is LampState.PersonWait -> Triple("PAUSED · MOVEMENT", "${clock(now.lampLeftMs)} of UV left", Amber)
        hard.isNotEmpty() -> Triple("NOT READY", hard.joinToString(" · ") { f -> Fault.valueOf(f).text }, Red)
        else -> Triple("READY", now.lastOffReason?.let { "Last off: $it" } ?: "", Green)
    }
    Column(modifier.background(color, RoundedCornerShape(16.dp)).padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 96.dp),
        verticalArrangement = Arrangement.Center) {
        Text(word, fontSize = 48.sp, fontWeight = FontWeight.Black, color = if (color == Amber) Color.Black else Color.White, maxLines = 1)
        if (sub.isNotEmpty()) Text(sub, fontSize = 20.sp, color = if (color == Amber) Color.Black else Color.White, maxLines = 2)
    }
}

@Composable
private fun StatusTab(st: AgentState?) {
    val domes = Tuning().domeNames
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (bit in listOf(0x01, 0x02, 0x04, 0x08)) {
            val on = st != null && st.sensorMask and bit != 0
            val ago = st?.bitAgoMs?.get(bit)
            Column(Modifier.weight(1f).background(if (on) Amber else Panel, RoundedCornerShape(12.dp)).padding(12.dp)) {
                Text(domes[bit] ?: "bit %02X".format(bit), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (on) Color.Black else Color.White)
                Text(if (on) "now" else ago?.let { "${it / 1000} s ago" } ?: "never", fontSize = 18.sp, color = if (on) Color.Black else Color.White)
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    val sensorText = when (st?.sensorMode) {
        SensorTracker.Mode.ON -> if (st.person) "on · movement" else "on · " + (st.lastMovementAgoMs?.let { "still for ${it / 1000} s" } ?: "nothing yet")
        SensorTracker.Mode.ARMING -> "switching on"
        SensorTracker.Mode.NO_ANSWER -> "NO ANSWER"
        SensorTracker.Mode.OFF, null -> "off"
    }
    val link by AgentHub.link.collectAsStateWithLifecycle()
    val port by AgentHub.portCheck.collectAsStateWithLifecycle()
    val voice by AgentHub.voiceStatus.collectAsStateWithLifecycle()
    val pairing by AgentHub.pairingStatus.collectAsStateWithLifecycle()
    val code by AgentHub.pairCode.collectAsStateWithLifecycle()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { AgentHub.showPairCode() }) { Text("Pair a phone") }
        OutlinedButton(onClick = { AgentHub.forgetPhones() }) { Text("Forget paired phones") }
        code?.let { Text("Code $it", fontSize = 28.sp, fontWeight = FontWeight.Black, color = Color.White) }
    }
    Spacer(Modifier.height(10.dp))
    val rows = listOf(
        "Battery" to (st?.battery?.let { "$it%" + if (st.charging == true) " · charging" else "" } ?: "—"),
        "E-stop" to when (st?.estop) { true -> "PRESSED"; false -> "released"; null -> "—" },
        "Sensor" to sensorText,
        "Base link" to (if (st?.serialOk == true) "ok · ${"%.0f".format(st.rates.values.sum())} msg/s" else "NO DATA · $link"),
        "Port" to port,
        "Lamps" to (if (st?.lampsUnlocked == true) "unlocked" else "locked"),
        "Phone" to (st?.controller ?: "none"),
        "Voice" to voice,
        "Pairing" to pairing,
        "Auto-charge" to (st?.let { (if (it.chargeUnlocked) "unlocked" else "locked") + " · at ${it.lowBattery ?: "—"}%" } ?: "—"),
        "Charge" to (st?.let { it.charge + (it.chargeReason ?: it.chargeLastResult)?.let { r -> " · $r" }.orEmpty() } ?: "—"),
        "Routines" to (st?.let { (if (it.tasksUnlocked) "unlocked" else "locked") + if (it.phoneAwayCarriesOn) " · carry on" else "" } ?: "—"),
        "Routine" to (st?.taskLine ?: "none"),
    )
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(12.dp)) {
        rows.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                pair.forEach { (k, v) ->
                    Row(Modifier.weight(1f)) {
                        Text(k, fontSize = 20.sp, color = Dim, modifier = Modifier.width(130.dp))
                        Text(v, fontSize = 20.sp, color = Color.White, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun LogTab(st: AgentState?) {
    val lines by AgentHub.log.collectAsStateWithLifecycle()
    var sensorOn by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { sensorOn = !sensorOn; AgentHub.sensor(sensorOn) }) { Text(if (sensorOn) "Sensor off" else "Sensor on") }
        OutlinedButton(onClick = { AgentHub.speakTest() }) { Text("Speak test") }
        if (st?.lampsUnlocked == true) {
            Button(onClick = { AgentHub.screenLamp(10) }, colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Color.White)) { Text("UV 10 s") }
        }
        Spacer(Modifier.width(12.dp))
        Text(st?.let { "frames ${it.framesGood} · bad ${it.framesBad} · junk ${it.junkBytes}" } ?: "", color = Dim, fontSize = 16.sp)
    }
    Spacer(Modifier.height(6.dp))
    Text(st?.rates?.entries?.sortedByDescending { it.value }?.joinToString("  ") { "${it.key} ${"%.1f".format(it.value)}" } ?: "",
        color = Dim, fontSize = 14.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
    Spacer(Modifier.height(6.dp))
    val fmt = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    val bootWall = remember { System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime() }
    LazyColumn(Modifier.fillMaxSize().background(Panel, RoundedCornerShape(12.dp)).padding(8.dp)) {
        items(lines.asReversed()) { l: LogLine ->
            Text("${fmt.format(Date(bootWall + l.at))} ${if (l.out) "→" else " "} ${l.text}",
                fontFamily = FontFamily.Monospace, fontSize = 15.sp, color = if (l.out) Amber else Color.White, maxLines = 1)
        }
    }
}

private fun clock(ms: Long?): String {
    if (ms == null) return "—"
    val s = (ms + 999) / 1000
    return "%d:%02d".format(s / 60, s % 60)
}
