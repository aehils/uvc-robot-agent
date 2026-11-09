package com.expiation.robotagent

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
 * density isn't known yet. Colours follow safety signs: red DANGER, orange WARNING,
 * yellow CAUTION. Motion is a slow pulse only, never a fast flash.
 */

object SignColors {
    val DangerRed = Color(0xFFC8102E)
    val WarningOrange = Color(0xFFFF7900)
    val CautionYellow = Color(0xFFFFD100)
    val UvViolet = Color(0xFF8E5CFF)
    val Black = Color(0xFF0B0B0C)
    val Ink = Color(0xFF15191E)
    val Calm = Color(0xFF0F1D16)
    val CalmGreen = Color(0xFF2FB36B)
    val Grey = Color(0xFF9AA4AE)
    val White = Color.White
}

/** Design unit → real size, set by [Signboard] from the screen's size. */
private val LocalU = staticCompositionLocalOf { 1f }

@Composable private fun u(v: Number): Dp = (v.toFloat() * LocalU.current).dp
@Composable private fun t(v: Number): TextUnit = (v.toFloat() * LocalU.current).sp

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Signboard(
    state: AgentState?,
    sign: Sign = Signage.of(state),
    pairCode: String? = null,
    preview: Boolean = false,
    onStop: () -> Unit = {},
    onEngineering: () -> Unit = {},
    onEndPreview: () -> Unit = {},
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(bodyColor(sign.level))) {
        val scale = minOf(maxWidth.value / 1024f, maxHeight.value / 600f)
        CompositionLocalProvider(LocalU provides scale) {
            Column(Modifier.fillMaxSize().then(pulseBorder(sign))) {
                sign.signalWord?.let { SignalBand(it, sign.level) }
                Box(Modifier.weight(1f).fillMaxWidth()) { Body(sign, state) }
                BottomBar(state, sign, onStop, onEngineering)
            }
            // Over the body only: the bottom bar, and STOP, stay uncovered.
            if (pairCode != null && Signage.canShowPairCode(sign.page)) PairCodeOverlay(pairCode)
            if (preview) {
                Text("PREVIEW", color = SignColors.Black, fontSize = t(20), fontWeight = FontWeight.Black,
                    modifier = Modifier.align(Alignment.TopEnd).padding(u(10))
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

/** UV on: the whole screen edge breathes red, once a second. */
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
    Row(Modifier.fillMaxWidth().height(u(92)).background(bg), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        AlertSymbol(Modifier.size(u(66)), triangle = if (level == Level.DANGER) SignColors.White else SignColors.Black,
            mark = bg)
        Spacer(Modifier.width(u(18)))
        Text(word, color = fg, fontSize = t(64), fontWeight = FontWeight.Black, letterSpacing = t(6))
    }
}

@Composable
private fun Body(sign: Sign, state: AgentState?) {
    Row(Modifier.fillMaxSize().padding(horizontal = u(40), vertical = u(20)), verticalAlignment = Alignment.CenterVertically) {
        Pictogram(sign, Modifier.size(u(230)))
        Spacer(Modifier.width(u(40)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            val titleColor = when (sign.page) {
                Page.UV_ON -> SignColors.UvViolet
                Page.READY -> SignColors.CalmGreen
                else -> SignColors.White
            }
            Text(sign.title, color = titleColor, fontSize = t(if (sign.big != null) 54 else 76), fontWeight = FontWeight.Black,
                lineHeight = t(if (sign.big != null) 58 else 80), maxLines = 2)
            sign.big?.let {
                Text(it, color = SignColors.White, fontSize = t(140), fontWeight = FontWeight.Black,
                    style = TextStyle(fontFeatureSettings = "tnum"), lineHeight = t(144), maxLines = 1)
            }
            when (sign.page) {
                Page.PAUSED -> DomeRow(sign.domes)
                Page.MOVING -> Chevrons()
                Page.TO_CHARGER -> if (sign.big == null) Chevrons()
                Page.READY -> ReadyFacts(state)
                else -> {}
            }
            sign.lines.forEachIndexed { i, line ->
                val first = i == 0
                Text(line,
                    color = if (first && sign.page == Page.UV_ON) SignColors.CautionYellow else if (first) SignColors.White
                        else if (sign.level == Level.STOP) SignColors.White.copy(alpha = 0.85f) else SignColors.Grey,
                    fontSize = t(if (first && sign.page == Page.UV_ON) 72 else if (first) 44 else 30),
                    fontWeight = if (first) FontWeight.Black else FontWeight.Medium,
                    lineHeight = t(if (first && sign.page == Page.UV_ON) 76 else if (first) 50 else 36), maxLines = 2)
            }
        }
    }
}

/** The pairing code, big enough to read from the phone's distance. */
@Composable
private fun BoxScope.PairCodeOverlay(code: String) {
    Column(Modifier.align(Alignment.TopCenter).padding(top = u(40)).background(SignColors.White, RoundedCornerShape(u(18)))
        .padding(horizontal = u(48), vertical = u(20)), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("PAIRING CODE", color = SignColors.Ink, fontSize = t(30), fontWeight = FontWeight.Bold, letterSpacing = t(3))
        Text(code.chunked(3).joinToString(" "), color = SignColors.Black, fontSize = t(120), fontWeight = FontWeight.Black,
            style = TextStyle(fontFeatureSettings = "tnum"), lineHeight = t(124), maxLines = 1)
    }
}

@Composable
private fun ReadyFacts(state: AgentState?) {
    val battery = state?.battery?.let { "Battery $it%" + if (state.charging == true) " · charging" else "" } ?: "Battery —"
    Text(battery, color = SignColors.White, fontSize = t(40), fontWeight = FontWeight.Bold)
}

/** The paused page shows which domes saw movement. Names come from [Tuning.domeNames]. */
@Composable
private fun DomeRow(mask: Int) {
    val names = Tuning().domeNames
    Row(Modifier.padding(vertical = u(12)), horizontalArrangement = Arrangement.spacedBy(u(12))) {
        for (bit in listOf(0x01, 0x02, 0x04, 0x08)) {
            val on = mask and bit != 0
            Box(Modifier.size(width = u(140), height = u(64))
                .background(if (on) SignColors.WarningOrange else SignColors.Ink, RoundedCornerShape(u(10)))
                .border(u(2), if (on) SignColors.WarningOrange else SignColors.Grey, RoundedCornerShape(u(10))),
                contentAlignment = Alignment.Center) {
                Text(names[bit] ?: "%02X".format(bit), color = if (on) SignColors.Black else SignColors.Grey,
                    fontSize = t(24), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            }
        }
    }
}

/** Moving: chevrons that sweep slowly, so motion reads at a glance. */
@Composable
private fun Chevrons() {
    val tr = rememberInfiniteTransition(label = "chev")
    val phase by tr.animateFloat(0f, 3f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "p")
    Row(Modifier.padding(vertical = u(10))) {
        for (i in 0 until 6) {
            val lit = ((phase.toInt() + 6 - i) % 3) == 0
            Canvas(Modifier.size(width = u(60), height = u(70))) {
                val p = Path().apply {
                    moveTo(size.width * 0.2f, size.height * 0.1f)
                    lineTo(size.width * 0.75f, size.height * 0.5f)
                    lineTo(size.width * 0.2f, size.height * 0.9f)
                }
                drawPath(p, if (lit) SignColors.CautionYellow else SignColors.CautionYellow.copy(alpha = 0.3f),
                    style = Stroke(size.width * 0.18f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

@Composable
private fun BottomBar(state: AgentState?, sign: Sign, onStop: () -> Unit, onEngineering: () -> Unit) {
    val onRed = sign.level == Level.STOP
    Row(Modifier.fillMaxWidth().height(u(110)).background(if (onRed) Color(0x33000000) else Color(0xFF0A0D10))
        .padding(horizontal = u(24), vertical = u(12)), verticalAlignment = Alignment.CenterVertically) {
        Footer(state, Modifier.weight(1f), onEngineering)
        Button(onClick = onStop, shape = RoundedCornerShape(u(14)),
            colors = ButtonDefaults.buttonColors(containerColor = if (onRed) SignColors.White else SignColors.DangerRed,
                contentColor = if (onRed) SignColors.DangerRed else SignColors.White),
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.size(width = u(240), height = u(86))) {
            Text("STOP", fontSize = t(46), fontWeight = FontWeight.Black, letterSpacing = t(4))
        }
    }
}

/** Small print. A 3-second press on it opens the engineering view. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Footer(state: AgentState?, modifier: Modifier, onEngineering: () -> Unit) {
    // The hostname is unique per robot; its last two parts are enough to tell robots apart.
    val name = state?.rosHostname?.split('-')?.takeLast(2)?.joinToString("-")?.let { "Robot $it" } ?: "Robot"
    val battery = state?.battery?.let { "Battery $it%" + if (state.charging == true) " charging" else "" } ?: "Battery —"
    val phone = if (state?.controller != null) "phone connected" else "no phone"
    val link = if (state?.serialOk == true) null else "no base link"
    val uv = if (state?.lampsUnlocked == true) null else "UV locked"
    Text(listOfNotNull(name, battery, phone, link, uv).joinToString("  ·  "),
        color = SignColors.Grey, fontSize = t(22), maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(end = u(16)).combinedClickable(onClick = {}, onLongClick = onEngineering))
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

private fun DrawScope.readyDot() {
    drawCircle(SignColors.CalmGreen.copy(alpha = 0.18f), size.minDimension * 0.46f)
    drawCircle(SignColors.CalmGreen, size.minDimension * 0.26f)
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

