package com.expiation.robotagent

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import com.expiation.robotagent.core.Fault
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.expiation.robotagent.core.AgentState
import com.expiation.robotagent.core.Level
import com.expiation.robotagent.core.Page
import com.expiation.robotagent.core.Sign
import com.expiation.robotagent.core.Signage
import com.expiation.robotagent.core.Tuning

/*
 * The robot's public screen: one full-screen sign at a time (R12). Sizes are in "design
 * units" for a 1024×600 screen and scale with the real one, because the head unit's
 * density isn't known yet. Everyday states use navy and ice blue. Hazard colours are reserved: red DANGER, orange WARNING,
 * yellow CAUTION. Motion is a slow pulse only, never a fast flash.
 */

object SignColors {
    val DangerRed = Color(0xFFC8102E)
    val WarningOrange = Color(0xFFFF7900)
    val CautionYellow = Color(0xFFFFD100)
    val UvViolet = Color(0xFF8E5CFF)
    val Black = Color(0xFF0B0B0C)
    val Ink = Color(0xFF102D46)
    val Calm = Color(0xFF102D46)
    val CalmGreen = Color(0xFFA9DEFF)
    val Grey = Color(0xFFB6CADA)
    val White = Color.White
}

/** Design unit → real size, set by [Signboard] from the screen's size. */
internal val LocalU = staticCompositionLocalOf { 1f }

@Composable private fun u(v: Number): Dp = (v.toFloat() * LocalU.current).dp
@Composable private fun t(v: Number): TextUnit = (v.toFloat() * LocalU.current).sp

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Signboard(
    state: AgentState?,
    sign: Sign = Signage.of(state),
    pairCode: String? = null,
    /** The last code ran out: "This code has expired", and [onPairRefresh] for a new one. */
    pairExpired: Boolean = false,
    onPairRefresh: () -> Unit = {},
    preview: Boolean = false,
    onEngineering: () -> Unit = {},
    onEndPreview: () -> Unit = {},
    onExit: () -> Unit = {},
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(bodyColor(sign.level))) {
        val scale = minOf(maxWidth.value / 1024f, maxHeight.value / 600f)
        CompositionLocalProvider(LocalU provides scale) {
            Column(Modifier.fillMaxSize().then(pulseBorder(sign))) {
                StatusBand(state, sign, onEngineering, onExit)
                sign.signalWord?.let { SignalBand(it, sign.level) }

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if ((pairCode != null || pairExpired) && Signage.canShowPairCode(sign.page)) PairingBody(pairCode, sign, onPairRefresh)
                    else Body(sign, state)
                }
            }
            // Preview is deliberately marked and can be dismissed.
            if (preview) {
                Text("PREVIEW", color = SignColors.Black, fontSize = t(20), fontWeight = FontWeight.Black,
                    modifier = Modifier.align(Alignment.BottomStart).padding(u(10))
                        .background(SignColors.White, RoundedCornerShape(u(6)))
                        .combinedClickable(onClick = onEndPreview).padding(horizontal = u(10), vertical = u(4)))
            }
        }
    }
}

private fun bodyColor(l: Level) = when (l) {
    Level.DANGER -> SignColors.Black
    Level.STOP -> SignColors.DangerRed
    Level.WARNING, Level.CAUTION -> SignColors.Black
    Level.CALM -> SignColors.Calm
    Level.INFO -> SignColors.Ink
}

/** UV on: the screen edge breathes red over a two-second cycle. */
@Composable
private fun pulseBorder(sign: Sign): Modifier {
    if (sign.page != Page.UV_ON) return Modifier
    val tr = rememberInfiniteTransition(label = "pulse")
    val a by tr.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    return Modifier.border(u(14), SignColors.DangerRed.copy(alpha = a))
}

@Composable
private fun SignalBand(word: String, level: Level) {
    val (bg, fg) = when (level) {
        Level.DANGER -> SignColors.DangerRed to SignColors.White
        Level.WARNING -> SignColors.WarningOrange to SignColors.Black
        else -> SignColors.CautionYellow to SignColors.Black
    }
    Row(Modifier.fillMaxWidth().height(u(76)).background(bg), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        AlertSymbol(Modifier.size(u(48)), triangle = if (level == Level.DANGER) SignColors.White else SignColors.Black,
            mark = bg)
        Spacer(Modifier.width(u(18)))
        Text(word, color = fg, fontSize = t(42), fontWeight = FontWeight.Bold, letterSpacing = t(4))
    }
}

private val MenuPaper = Color(0xFFF4F8FC)
private val MenuText = Color(0xFF18364D)
private val MenuMuted = Color(0xFF536A7B)
private val MenuLine = Color(0xFFD5E1EA)

@Composable
private fun StatusBand(state: AgentState?, sign: Sign, onEngineering: () -> Unit, onExit: () -> Unit) {
    var menuOpen by remember(sign.page) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(u(72)).background(SignColors.Ink).padding(horizontal = u(32)), verticalAlignment = Alignment.CenterVertically) {
        Text("UVC ROBOT", color = SignColors.CalmGreen, fontSize = t(22),
            fontWeight = FontWeight.Bold, letterSpacing = t(3), modifier = Modifier.weight(1f))
        BatteryIndicator(state)
        Spacer(Modifier.width(u(24)))
        Box {
            Button(onClick = { menuOpen = true }, shape = RoundedCornerShape(u(12)),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF234B69), contentColor = SignColors.White),
                border = BorderStroke(1.dp, Color(0xFF54758D)),
                modifier = Modifier.height(u(48))) { Text("☰  Menu", fontSize = t(20)) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false },
                shape = RoundedCornerShape(u(20)), containerColor = MenuPaper,
                tonalElevation = 0.dp, shadowElevation = 16.dp,
                border = BorderStroke(1.dp, MenuLine),
                modifier = Modifier.width(u(380))) {
                RobotMenuContent(state, sign,
                    onEngineering = { menuOpen = false; onEngineering() },
                    onExit = { menuOpen = false; onExit() },
                    onDismiss = { menuOpen = false })
            }
        }
    }
}

/** A distinct light surface with status first, then two plainly labelled actions. */
@Composable
internal fun RobotMenuContent(state: AgentState?, sign: Sign, onEngineering: () -> Unit, onExit: () -> Unit, onDismiss: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(max = u(480)).padding(horizontal = u(20), vertical = u(8))) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("ROBOT MENU", color = MenuMuted, fontSize = t(13), fontWeight = FontWeight.Bold,
                letterSpacing = t(1.5), modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = u(12)),
                modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Close", color = MenuText, fontSize = t(16), fontWeight = FontWeight.Medium)
            }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            Text(state?.rosHostname ?: "Robot status", color = MenuText, fontSize = t(23),
                lineHeight = t(29), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(u(16)))
            MenuStatusRow("Base link", if (state?.serialOk == true) "Connected" else "No data", state?.serialOk == true)
            MenuStatusRow("Phone control", if (state?.controller != null) "Active" else "Not active", state?.controller != null)
            MenuStatusRow("UV control", if (state?.lampsUnlocked == true) "Unlocked" else "Locked", null)
            val faults = state?.faults.orEmpty().filter { it != Fault.LOCKED.name }
            if (faults.isNotEmpty()) {
                Spacer(Modifier.height(u(8)))
                Text(faults.take(2).joinToString(" · ") { name ->
                    runCatching { Fault.valueOf(name).text }.getOrDefault(name.lowercase().replace('_', ' '))
                }, color = MenuMuted, fontSize = t(15), lineHeight = t(21), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(u(16)))
            HorizontalDivider(color = MenuLine)
            Spacer(Modifier.height(u(12)))
            val warning = sign.level in setOf(Level.CAUTION, Level.WARNING, Level.DANGER, Level.STOP)
            if (!warning) {
                TextButton(onClick = onEngineering, contentPadding = PaddingValues(horizontal = u(12), vertical = u(12)),
                    shape = RoundedCornerShape(u(12)), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("Detailed status", color = MenuText, fontSize = t(19), fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text("›", color = MenuMuted, fontSize = t(28))
                }
                Spacer(Modifier.height(u(8)))
            }
        }
        Spacer(Modifier.height(u(8)))
        Button(onClick = onExit, shape = RoundedCornerShape(u(12)),
            colors = ButtonDefaults.buttonColors(containerColor = MenuText, contentColor = Color.White),
            contentPadding = PaddingValues(horizontal = u(18), vertical = u(14)),
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Canvas(Modifier.size(u(22))) {
                val stroke = size.width * 0.085f
                drawLine(Color.White, Offset(size.width * .43f, size.height * .16f), Offset(size.width * .16f, size.height * .16f), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(size.width * .16f, size.height * .16f), Offset(size.width * .16f, size.height * .84f), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(size.width * .16f, size.height * .84f), Offset(size.width * .43f, size.height * .84f), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(size.width * .43f, size.height * .5f), Offset(size.width * .88f, size.height * .5f), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(size.width * .7f, size.height * .32f), Offset(size.width * .88f, size.height * .5f), stroke, StrokeCap.Round)
                drawLine(Color.White, Offset(size.width * .7f, size.height * .68f), Offset(size.width * .88f, size.height * .5f), stroke, StrokeCap.Round)
            }
            Spacer(Modifier.width(u(12)))
            Text("Exit app", fontSize = t(20), fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(u(10)))
        Text("Closes this screen. Robot monitoring continues.", color = MenuMuted, fontSize = t(14),
            lineHeight = t(20), modifier = Modifier.padding(horizontal = u(2)))
        Spacer(Modifier.height(u(8)))
    }
}

@Composable
private fun MenuStatusRow(label: String, value: String, connected: Boolean?) {
    Row(Modifier.fillMaxWidth().padding(vertical = u(7)), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = MenuMuted, fontSize = t(16), modifier = Modifier.weight(1f))
        if (connected != null) {
            Box(Modifier.size(u(7)).background(if (connected) Color(0xFF207653) else Color(0xFF879AA8), CircleShape))
            Spacer(Modifier.width(u(7)))
        }
        Text(value, color = MenuText, fontSize = t(16), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun BatteryIndicator(state: AgentState?) {
    val percent = state?.battery?.coerceIn(0, 100)
    val low = (state?.lowBattery ?: Tuning().lowBatteryDefault).coerceAtLeast(Tuning().lowBatteryFloor)
    val color = when {
        state?.charging == true -> Color(0xFF70DDA6)
        percent == null -> SignColors.Grey
        percent <= (low + 15).coerceAtMost(100) -> Color(0xFFFFB85C)
        else -> SignColors.White
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(10))) {
        Canvas(Modifier.size(u(38), u(22))) {
            val w = size.width * 0.88f
            drawRoundRect(color, size = androidx.compose.ui.geometry.Size(w, size.height),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height * 0.15f), style = Stroke(size.height * 0.09f))
            drawRect(color, topLeft = Offset(size.width * 0.92f, size.height * 0.32f),
                size = androidx.compose.ui.geometry.Size(size.width * 0.08f, size.height * 0.36f))
            percent?.let { drawRect(color, topLeft = Offset(size.width * 0.08f, size.height * 0.16f),
                size = androidx.compose.ui.geometry.Size(size.width * 0.72f * it / 100f, size.height * 0.68f)) }
        }
        if (state?.charging == true) Canvas(Modifier.size(u(14), u(22))) {
            val bolt = Path().apply {
                moveTo(size.width * 0.6f, 0f)
                lineTo(0f, size.height * 0.57f)
                lineTo(size.width * 0.43f, size.height * 0.57f)
                lineTo(size.width * 0.3f, size.height)
                lineTo(size.width, size.height * 0.4f)
                lineTo(size.width * 0.56f, size.height * 0.4f)
                close()
            }
            drawPath(bolt, color)
        }
        Text(percent?.let { "$it%" } ?: "—",
            color = color, fontSize = t(22), fontWeight = FontWeight.Bold)
    }
}

/** Restrained expression, balanced with a clear typographic message. */
@Composable
private fun WelcomeBody(sign: Sign) {
    val title = when (sign.page) {
        Page.STARTING -> "Getting ready."
        Page.RUN_DONE -> "Run complete."
        Page.NOT_READY -> "A little help,\nplease."
        else -> "READY FOR\nDISINFECTION"
    }
    val instruction = when (sign.page) {
        Page.STARTING -> "Checking the connection.\nPlease wait a moment."
        Page.RUN_DONE -> "UV is off.\nThe disinfection run has finished."
        Page.NOT_READY -> "Please contact the operator.\nDetails are available in Menu."
        else -> "Start a disinfection run\nfrom your phone."
    }
    Row(Modifier.fillMaxSize().padding(horizontal = u(64), vertical = u(40)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(64))) {
        PresenceFace(concerned = sign.page == Page.NOT_READY)
        Column(Modifier.weight(1f)) {
            Box(Modifier.width(u(44)).height(u(3)).background(SignColors.CalmGreen))
            Spacer(Modifier.height(u(28)))
            Text(title, color = SignColors.White, fontSize = t(if (sign.page == Page.READY) 48 else 58), lineHeight = t(if (sign.page == Page.READY) 58 else 66),
                fontWeight = FontWeight.Medium, letterSpacing = t(-1.5))
            if (sign.page != Page.READY) {
                Spacer(Modifier.height(u(24)))
                Text(instruction, color = SignColors.Grey, fontSize = t(27), lineHeight = t(38), fontWeight = FontWeight.Normal)
            }
        }
    }
}

/** Quiet periodic expression; only the face moves, never the reading surface. */
@Composable
private fun PresenceFace(concerned: Boolean) {
    val motion = rememberInfiniteTransition(label = "presence")
    val eyes by motion.animateFloat(1f, 1f, infiniteRepeatable(keyframes {
        durationMillis = 6200
        1f at 0
        1f at 4800
        0.12f at 4900
        1f at 5050
        1f at 6200
    }), label = "blink")
    val light by motion.animateFloat(0.9f, 1.1f,
        infiniteRepeatable(tween(4000), RepeatMode.Reverse), label = "light")
    Canvas(Modifier.size(u(328))) { readyDot(concerned, eyes, light) }
}

@Composable
private fun Body(sign: Sign, state: AgentState?) {
    if (sign.page in setOf(Page.READY, Page.STARTING, Page.RUN_DONE, Page.NOT_READY)) {
        WelcomeBody(sign)
        return
    }
    Row(Modifier.fillMaxSize().padding(horizontal = u(36), vertical = u(16)), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(u(208)).background(Color.White.copy(alpha = 0.04f), RoundedCornerShape(u(32))),
            contentAlignment = Alignment.Center) { Pictogram(sign, Modifier.size(u(174))) }
        Spacer(Modifier.width(u(32)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            val title = when (sign.page) {
                Page.STARTING -> "Getting ready"
                Page.READY -> "Ready to help"
                Page.COUNTDOWN -> if (sign.title.contains("RESUMES")) "UV resumes in" else "UV starts in"
                Page.TO_CHARGER -> if (sign.big != null) "Moving to charge in" else "Going to charge"
                else -> sign.title
            }
            Text(title, color = if (sign.level == Level.CALM) SignColors.CalmGreen else SignColors.White,
                fontSize = t(if (sign.big != null) 40 else 58), fontWeight = FontWeight.Bold,
                lineHeight = t(if (sign.big != null) 44 else 62), maxLines = 2)
            sign.big?.let {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(it, color = SignColors.White, fontSize = t(if (sign.page == Page.UV_ON) 68 else 92), fontWeight = FontWeight.Bold,
                        style = TextStyle(fontFeatureSettings = "tnum"), lineHeight = t(if (sign.page == Page.UV_ON) 72 else 96), maxLines = 1)
                    Text(if (sign.page == Page.UV_ON) " remaining" else " min:sec", color = SignColors.Grey,
                        fontSize = t(22), modifier = Modifier.padding(bottom = u(10)))
                }
            }
            Spacer(Modifier.height(u(12)))
            val lines = when (sign.page) {
                Page.STARTING -> listOf("Please wait", "Checking the robot connection")
                Page.READY -> listOf("Start a run from your phone") + sign.lines
                else -> sign.lines.map { if (it == "Press STOP to keep it here") "Use the physical stop to keep me here" else it }
            }
            lines.forEachIndexed { i, line ->
                Text(line,
                    color = if (i == 0 && sign.page == Page.UV_ON) SignColors.CautionYellow else if (i == 0 || sign.level == Level.STOP) SignColors.White else SignColors.Grey,
                    fontSize = t(if (i == 0 && sign.page == Page.UV_ON) 64 else if (i == 0) 36 else 26),
                    fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Medium,
                    lineHeight = t(if (i == 0 && sign.page == Page.UV_ON) 68 else if (i == 0) 42 else 32), maxLines = 3)
            }
        }
    }
}

/** Pairing replaces only the calm body; the header remains available. */
@Composable
private fun PairingBody(code: String?, sign: Sign, onRefresh: () -> Unit) {
    Row(Modifier.fillMaxSize().padding(u(36)), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(u(32))) {
        Column(Modifier.weight(1f)) {
            Text("Connect your phone", color = SignColors.White, fontSize = t(48), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(u(16)))
            Text(if (code != null) "Enter this code on your phone" else "Ask for a new code here or on your phone",
                color = SignColors.Grey, fontSize = t(30))
            Spacer(Modifier.height(u(24)))
            Text(sign.title, color = SignColors.CalmGreen, fontSize = t(26), fontWeight = FontWeight.Bold)
        }
        Column(Modifier.background(SignColors.White, RoundedCornerShape(u(24))).padding(u(24)),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (code != null) {
                Text("PAIRING CODE", color = SignColors.Ink, fontSize = t(22), fontWeight = FontWeight.Bold, letterSpacing = t(2))
                Text(code.chunked(3).joinToString(" "), color = SignColors.Ink, fontSize = t(72), fontWeight = FontWeight.Bold,
                    style = TextStyle(fontFeatureSettings = "tnum"), maxLines = 1)
            } else {
                Text("This code has expired", color = SignColors.Ink, fontSize = t(30), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(u(16)))
                Button(onClick = onRefresh, shape = RoundedCornerShape(u(14)),
                    colors = ButtonDefaults.buttonColors(containerColor = SignColors.Ink, contentColor = SignColors.White),
                    contentPadding = PaddingValues(horizontal = u(36), vertical = u(16))) {
                    Text("Refresh", fontSize = t(30), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

// ---- Pictograms, drawn rather than images, so they scale and need no assets ----

@Composable
private fun Pictogram(sign: Sign, modifier: Modifier) {
    Canvas(modifier) {
        when (sign.page) {
            Page.UV_ON, Page.COUNTDOWN -> uvTriangle()
            Page.PAUSED -> uvTriangle(dim = true)
            Page.MOVING, Page.TO_CHARGER -> cautionTriangle()
            Page.ESTOP -> estopButton()
            Page.RUN_DONE, Page.UV_OFF -> uvOff()
            Page.NOT_READY -> infoTriangle()
            Page.READY, Page.STARTING -> readyDot()
        }
    }
}

private fun DrawScope.trianglePath(inset: Float = 0f): Path {
    val w = size.width; val h = size.height
    return Path().apply {
        moveTo(w / 2, h * 0.06f + inset)
        lineTo(w * 0.97f - inset, h * 0.92f - inset * 0.5f)
        lineTo(w * 0.03f + inset, h * 0.92f - inset * 0.5f)
        close()
    }
}

/** Yellow warning triangle with a radiating source: optical radiation. */
private fun DrawScope.uvTriangle(dim: Boolean = false) {
    val fill = if (dim) SignColors.CautionYellow.copy(alpha = 0.55f) else SignColors.CautionYellow
    drawPath(trianglePath(), fill)
    drawPath(trianglePath(), SignColors.Black, style = Stroke(size.width * 0.06f, join = StrokeJoin.Round))
    val c = Offset(size.width / 2, size.height * 0.62f)
    val r = size.width * 0.09f
    drawCircle(SignColors.Black, r, c)
    for (i in 0 until 8) {
        val a = Math.PI * 2 * i / 8
        val dx = Math.cos(a).toFloat(); val dy = Math.sin(a).toFloat()
        drawLine(SignColors.Black, Offset(c.x + dx * r * 1.6f, c.y + dy * r * 1.6f), Offset(c.x + dx * r * 2.5f, c.y + dy * r * 2.5f),
            strokeWidth = size.width * 0.035f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.cautionTriangle() {
    drawPath(trianglePath(), SignColors.CautionYellow)
    drawPath(trianglePath(), SignColors.Black, style = Stroke(size.width * 0.06f, join = StrokeJoin.Round))
    exclamation(SignColors.Black)
}

private fun DrawScope.infoTriangle() {
    drawPath(trianglePath(), SignColors.Grey, style = Stroke(size.width * 0.06f, join = StrokeJoin.Round))
    exclamation(SignColors.Grey)
}

private fun DrawScope.exclamation(color: Color) {
    val x = size.width / 2
    drawLine(color, Offset(x, size.height * 0.36f), Offset(x, size.height * 0.66f), strokeWidth = size.width * 0.08f, cap = StrokeCap.Round)
    drawCircle(color, size.width * 0.05f, Offset(x, size.height * 0.79f))
}

/** Red mushroom button on a yellow ring: the e-stop. */
private fun DrawScope.estopButton() {
    val c = center
    drawCircle(SignColors.CautionYellow, size.minDimension * 0.48f, c)
    drawCircle(SignColors.Black, size.minDimension * 0.48f, c, style = Stroke(size.width * 0.03f))
    drawCircle(Color(0xFF8B0A1E), size.minDimension * 0.33f, c.copy(y = c.y + size.height * 0.02f))
    drawCircle(SignColors.DangerRed, size.minDimension * 0.31f, c)
    drawCircle(Color.White.copy(alpha = 0.25f), size.minDimension * 0.12f, Offset(c.x - size.width * 0.1f, c.y - size.height * 0.1f))
}

/** The radiating source with a bar through it: UV off. */
private fun DrawScope.uvOff() {
    val c = center
    val r = size.minDimension * 0.12f
    drawCircle(SignColors.Grey, r, c)
    for (i in 0 until 8) {
        val a = Math.PI * 2 * i / 8
        val dx = Math.cos(a).toFloat(); val dy = Math.sin(a).toFloat()
        drawLine(SignColors.Grey, Offset(c.x + dx * r * 1.6f, c.y + dy * r * 1.6f), Offset(c.x + dx * r * 2.6f, c.y + dy * r * 2.6f),
            strokeWidth = size.width * 0.04f, cap = StrokeCap.Round)
    }
    drawCircle(SignColors.White, size.minDimension * 0.46f, c, style = Stroke(size.width * 0.05f))
    drawLine(SignColors.White, Offset(c.x - size.width * 0.32f, c.y - size.height * 0.32f), Offset(c.x + size.width * 0.32f, c.y + size.height * 0.32f),
        strokeWidth = size.width * 0.05f, cap = StrokeCap.Round)
}

private fun DrawScope.readyDot(concerned: Boolean = false, eyes: Float = 1f, light: Float = 1f) {
    val r = size.minDimension
    // A quiet optical surface: depth and a precise rim replace the literal smiley disc.
    drawCircle(Brush.radialGradient(
        colors = listOf(Color(0xFF245778), Color(0xFF173B58), Color(0xFF0C2337)),
        center = Offset(center.x - r * 0.16f, center.y - r * 0.2f), radius = r * 0.85f * light), r * 0.46f)
    drawCircle(SignColors.CalmGreen.copy(alpha = 0.16f), r * 0.46f, style = Stroke(r * 0.003f))
    drawArc(SignColors.CalmGreen.copy(alpha = 0.45f), 205f, 70f, false,
        topLeft = Offset(r * 0.04f, r * 0.04f), size = androidx.compose.ui.geometry.Size(r * 0.92f, r * 0.92f),
        style = Stroke(r * 0.005f, cap = StrokeCap.Round))
    val eyeY = center.y - r * 0.04f
    for (x in listOf(center.x - r * 0.16f, center.x + r * 0.16f)) {
        drawRoundRect(SignColors.CalmGreen, topLeft = Offset(x - r * 0.047f, eyeY - r * 0.016f * eyes),
            size = androidx.compose.ui.geometry.Size(r * 0.094f, r * 0.032f * eyes),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r * 0.016f))
    }
    if (concerned) drawLine(SignColors.CalmGreen, Offset(center.x - r * 0.055f, center.y + r * 0.13f),
        Offset(center.x + r * 0.055f, center.y + r * 0.13f), strokeWidth = r * 0.009f, cap = StrokeCap.Round)
    else drawArc(SignColors.CalmGreen, 25f, 130f, false,
        topLeft = Offset(center.x - r * 0.085f, center.y + r * 0.075f),
        size = androidx.compose.ui.geometry.Size(r * 0.17f, r * 0.075f),
        style = Stroke(r * 0.009f, cap = StrokeCap.Round))
}

/** The ANSI-style safety alert symbol: a triangle with an exclamation mark. */
@Composable
private fun AlertSymbol(modifier: Modifier, triangle: Color, mark: Color) {
    Canvas(modifier) {
        drawPath(trianglePath(), triangle)
        val x = size.width / 2
        drawLine(mark, Offset(x, size.height * 0.34f), Offset(x, size.height * 0.64f), strokeWidth = size.width * 0.1f, cap = StrokeCap.Round)
        drawCircle(mark, size.width * 0.06f, Offset(x, size.height * 0.78f))
    }
}

