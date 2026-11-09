package com.expiation.robotagent

import android.Manifest
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.expiation.robotagent.core.PinGate
import com.expiation.robotagent.core.WifiJoin
import com.expiation.robotagent.core.WifiSetup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Bg = Color(0xFF101418)
private val Panel = Color(0xFF1C232B)
private val Green = Color(0xFF2E9E5B)
private val Amber = Color(0xFFE0A100)
private val Red = Color(0xFFD03030)
private val Dim = Color(0xFF8A96A3)

/**
 * R15 on the robot's screen, behind the setup PIN. STOP stays on screen throughout. The
 * password lives only in this screen's state until Join, and is cleared from it at once.
 */
@Composable
fun WifiSetupScreen(onDone: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Bg).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Wi-Fi setup", fontSize = 40.sp, fontWeight = FontWeight.Black, color = Color.White, modifier = Modifier.weight(1f))
            Button(onClick = { AgentHub.wifiReset(); onDone() }, modifier = Modifier.padding(end = 12.dp)) { Text("Done", fontSize = 20.sp) }
            Button(onClick = { AgentHub.stop("STOP on the robot's screen") }, colors = ButtonDefaults.buttonColors(containerColor = Red),
                shape = RoundedCornerShape(16.dp), modifier = Modifier.size(width = 200.dp, height = 88.dp)) {
                Text("STOP", fontSize = 40.sp, fontWeight = FontWeight.Black)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (open) WifiPick() else PinPad(onOk = { open = true })
    }
}

@Composable
private fun PinPad(onOk: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Enter the setup PIN") }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(320.dp)) {
            Text(message, fontSize = 22.sp, color = Color.White)
            Spacer(Modifier.height(8.dp))
            Text("●".repeat(pin.length).ifEmpty { " " }, fontSize = 40.sp, color = Color.White)
        }
        Spacer(Modifier.width(32.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in listOf("123", "456", "789", "⌫0✓")) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in row) Button(
                    onClick = {
                        when (k) {
                            '⌫' -> pin = pin.dropLast(1)
                            '✓' -> {
                                message = when (val r = AgentHub.checkPin(pin)) {
                                    PinGate.Result.Ok -> { onOk(); "" }
                                    PinGate.Result.NotSet -> "No setup PIN on this robot. Set one from the laptop: agent pin"
                                    is PinGate.Result.Wrong -> "Wrong PIN, ${r.triesLeft} tries left"
                                    is PinGate.Result.LockedOut -> "Too many wrong PINs: try again in ${(r.leftMs + 59_999) / 60_000} min"
                                }
                                pin = ""
                            }
                            else -> if (pin.length < 8) pin += k
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = if (k == '✓') Green else Panel),
                    modifier = Modifier.size(width = 110.dp, height = 84.dp),
                ) { Text(k.toString(), fontSize = 34.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun WifiPick() {
    val ctx = LocalContext.current
    val head = remember { WifiHead(ctx) }
    val st by AgentHub.wifi.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var networks by remember { mutableStateOf(emptyList<String>()) }
    var canRead by remember { mutableStateOf(head.canReadNames()) }
    var ssid by remember { mutableStateOf("") }
    var pwd by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val askLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        ask?.complete(r.resultCode == Activity.RESULT_OK)
    }
    fun rescan() = scope.launch { networks = withContext(Dispatchers.IO) { head.scan() } }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> canRead = ok; rescan() }
    LaunchedEffect(Unit) { rescan() }
    val busy = st is WifiSetup.State.HeadJoining || st is WifiSetup.State.NavJoining || st is WifiSetup.State.Checking

    fun join() {
        val name = ssid.trim()
        val pw = pwd
        pwd = ""
        error = WifiJoin.problem(name, pw)
        if (error != null) return
        scope.launch {
            error = withContext(Dispatchers.IO) { AgentHub.wifiBegin(name, pw) }
            if (error != null) return@launch
            val (cur, ip) = head.current()
            val r = when {
                !head.wifiOn -> WifiSetup.Head(false, "Wi-Fi is off on the head unit")
                cur == name && ip != null -> WifiSetup.Head(true, "Already on this network", name, ip)
                else -> {
                    val id = withContext(Dispatchers.IO) { head.addLegacy(name, pw) }
                    if (id != -1) withContext(Dispatchers.IO) { head.waitFor(name, id) }
                    else {
                        val i = head.askIntent(name, pw)
                        if (!head.canAsk(i)) WifiSetup.Head(false, "Android on this head unit won't add networks for the agent")
                        else {
                            val d = CompletableDeferred<Boolean>().also { ask = it }
                            askLauncher.launch(i)
                            if (d.await()) withContext(Dispatchers.IO) { head.waitFor(name, null) }
                            else WifiSetup.Head(false, "Not saved on the head unit")
                        }
                    }
                }
            }
            AgentHub.wifiHeadDone(r)
        }
    }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).fillMaxHeight().background(Panel, RoundedCornerShape(12.dp)).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Networks", fontSize = 22.sp, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (canRead) OutlinedButton(onClick = { rescan() }) { Text("Search again") }
                else OutlinedButton(onClick = { permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION) }) { Text("Allow listing networks") }
            }
            if (!canRead) Text("Android shows nearby networks only with the location permission. Or type the name.", color = Dim, fontSize = 18.sp)
            LazyColumn {
                items(networks) { n ->
                    Text(n, fontSize = 24.sp, color = if (n == ssid) Amber else Color.White,
                        modifier = Modifier.fillMaxWidth().clickable { ssid = n }.padding(vertical = 10.dp))
                }
            }
        }
        Column(Modifier.weight(1f)) {
            OutlinedTextField(value = ssid, onValueChange = { ssid = it.take(32) }, label = { Text("Network name") }, singleLine = true,
                enabled = !busy, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = pwd, onValueChange = { pwd = it.take(63) }, label = { Text("Password") }, singleLine = true,
                enabled = !busy, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { join() }, enabled = !busy && st !is WifiSetup.State.Done, colors = ButtonDefaults.buttonColors(containerColor = Green)) {
                    Text("Join head unit, then navigation", fontSize = 18.sp)
                }
                if (st is WifiSetup.State.Done) OutlinedButton(onClick = { AgentHub.wifiReset(); error = null }) { Text("Set up again") }
            }
            error?.let { Text(it, color = Red, fontSize = 20.sp) }
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(12.dp)) {
                for ((k, v) in progress(st)) Row(Modifier.padding(vertical = 3.dp)) {
                    Text(k, fontSize = 20.sp, color = Dim, modifier = Modifier.width(150.dp))
                    Text(v, fontSize = 20.sp, color = Color.White)
                }
            }
        }
    }
}

/** Both results, as R15 asks, and whether they ended up on the same network. */
private fun progress(st: WifiSetup.State): List<Pair<String, String>> = when (st) {
    WifiSetup.State.Idle -> listOf("Head unit" to "—", "Navigation" to "—")
    is WifiSetup.State.HeadJoining -> listOf("Head unit" to "joining…", "Navigation" to "waits for the head unit")
    is WifiSetup.State.NavJoining -> listOf("Head unit" to headLine(st.head), "Navigation" to "joining…")
    is WifiSetup.State.Checking -> listOf("Head unit" to headLine(st.head), "Navigation" to "joined, reading its network…")
    is WifiSetup.State.Done -> st.report.let { r ->
        listOfNotNull(
            "Head unit" to headLine(r.head),
            "Navigation" to (r.navDetail + listOfNotNull(r.navSsid, r.navIp).joinToString(" · ").let { if (it.isEmpty()) "" else " · $it" }),
            "Same network" to when (r.sameNetwork) { true -> "yes"; false -> "NO"; null -> "can't tell" },
            r.note?.let { "Note" to it },
        )
    }
}

private fun headLine(h: WifiSetup.Head) = (if (h.ok) "" else "FAILED: ") + h.detail +
    listOfNotNull(h.ssid, h.ip).joinToString(" · ").let { if (it.isEmpty()) "" else " · $it" }
