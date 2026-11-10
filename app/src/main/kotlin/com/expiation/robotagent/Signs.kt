package com.expiation.robotagent

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import kotlinx.coroutines.delay
import kotlin.math.abs
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Surface
import kotlinx.coroutines.launch
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.TextButton
import com.expiation.robotagent.core.Fault
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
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
    headerState: AgentState? = state,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(screenColor(sign))) {
        val scale = minOf(maxWidth.value / 1024f, maxHeight.value / 600f)
        CompositionLocalProvider(LocalU provides scale) {
            Column(Modifier.fillMaxSize()) {
                StatusBand(headerState, sign, onEngineering, onExit)
                if (!immersive(sign) && !normalMotion(sign)) sign.signalWord?.let { SignalBand(it, sign.level) }

                // One spoken summary of the sign for a screen reader, announced when it changes; the drawings are decoration.
                val spoken = listOfNotNull(sign.signalWord, sign.title, sign.big, *sign.lines.toTypedArray()).joinToString(". ")
                Box(Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = spoken; liveRegion = LiveRegionMode.Polite }) {
                    if ((pairCode != null || pairExpired) && Signage.canShowPairCode(sign.page) && state?.taskLine == null) PairingBody(pairCode, sign, onPairRefresh)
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

private val FullDanger = Color(0xFFB40E29)
private fun normalMotion(sign: Sign) = sign.page == Page.MOVING && sign.title == "ROBOT MOVING"
private fun immersive(sign: Sign) = sign.page in setOf(Page.COUNTDOWN, Page.UV_ON, Page.PAUSED)
private fun screenColor(sign: Sign) = when {
    sign.title == "PHONE CONNECTION LOST" -> Color(0xFF081D2E)
    sign.title == "ROBOT NEEDS ATTENTION" || sign.page == Page.NOT_READY -> SignColors.Ink
    sign.page == Page.TO_CHARGER -> SignColors.Ink
    normalMotion(sign) -> SignColors.Ink
    sign.page == Page.UV_ON -> FullDanger
    sign.page == Page.COUNTDOWN || sign.page == Page.PAUSED -> SignColors.WarningOrange
    else -> bodyColor(sign.level)
}

/** Shared live status row for diagnostic and setup destinations. */
@Composable
internal fun RobotStatusHeader(state: AgentState?, onEngineering: () -> Unit, onExit: () -> Unit) {
    val scale = minOf(LocalConfiguration.current.screenWidthDp / 1024f, 1f)
    CompositionLocalProvider(LocalU provides scale) {
        StatusBand(state, Signage.of(state), onEngineering, onExit)
    }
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

internal val LocalWifiConnection = staticCompositionLocalOf { WifiConnection() }

/** Back to the home page from a tools screen; null on the home page itself, which then shows no home icon. */
internal val LocalGoHome = staticCompositionLocalOf<(() -> Unit)?> { null }

/** A house outline: roof, walls and door, drawn so no icon library is needed. */
@Composable
private fun HomeGlyph(color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height; val sw = w * .09f
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(Path().apply { moveTo(w * .08f, h * .48f); lineTo(w * .5f, h * .1f); lineTo(w * .92f, h * .48f) }, color, style = stroke)
        drawPath(Path().apply {
            moveTo(w * .2f, h * .4f); lineTo(w * .2f, h * .9f); lineTo(w * .8f, h * .9f); lineTo(w * .8f, h * .4f)
        }, color, style = stroke)
        drawPath(Path().apply { moveTo(w * .41f, h * .9f); lineTo(w * .41f, h * .64f); lineTo(w * .59f, h * .64f); lineTo(w * .59f, h * .9f) }, color, style = stroke)
    }
}

internal enum class MenuAction { PHONE, WIFI, ROUTINES, CHARGER, MAPS }
internal val LocalMenuActions=staticCompositionLocalOf<(MenuAction)->Unit> { {} }
/** Cancel on the TRIP STOPPED page. */
internal val LocalCancelTrip=staticCompositionLocalOf<()->Unit> { {} }
/** Resume on the TRIP STOPPED page: why it didn't go, or empty when it did. Runs off the main thread. */
internal val LocalResumeTrip=staticCompositionLocalOf<suspend ()->List<String>> { { emptyList() } }

private val MenuSurface = Color(0xFF153A55)
private val MenuMuted = Color(0xFFB0C5D5)
private val MenuLine = Color(0xFF345970)

internal enum class MenuSeverity { NORMAL, ATTENTION, FAULT }

/** Operational motion is normal; loss of required data or a real fault is not. */
internal fun menuSeverity(state: AgentState?): MenuSeverity {
    if (state == null) return MenuSeverity.ATTENTION
    val failures = setOf("SERIAL_DOWN", "BOARD_SILENT", "NO_CORE_DATA", "SENSOR_FAULT", "SENSOR_NO_ANSWER", "BUMPER", "CLIFF", "LOST_POSITION")
    if (!state.serialOk || state.faults.any { it in failures } || state.charge == "failed") return MenuSeverity.FAULT
    if (!state.lampsUnlocked || "LOCKED" in state.faults || state.estop == true || state.person ||
        (state.battery ?: 0) <= (state.lowBattery ?: Tuning().lowBatteryDefault)) return MenuSeverity.ATTENTION
    return MenuSeverity.NORMAL
}

@Composable
private fun StatusBand(state: AgentState?, sign: Sign, onEngineering: () -> Unit, onExit: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    val integrated = immersive(sign)
    val ink = if (integrated && sign.page != Page.UV_ON) SignColors.Black else SignColors.White
    val background = if (integrated || sign.title == "PHONE CONNECTION LOST") screenColor(sign) else SignColors.Ink
    Row(Modifier.fillMaxWidth().height(u(72)).background(background).padding(start = u(16), end = u(32)), verticalAlignment = Alignment.CenterVertically) {
        val goHome = LocalGoHome.current
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            // Away from the home page, the whole brand group is the way back to it.
            val brand = if (goHome == null) Modifier else Modifier.clip(RoundedCornerShape(u(12)))
                .clickable(onClickLabel = "Go to home page", onClick = goHome).padding(horizontal = u(8), vertical = u(6))
            Row(brand.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.expiation_logo_white), contentDescription = "Expiation",
                    tint = ink, modifier = Modifier.width(u(48)).height(u(40)))
                Spacer(Modifier.width(u(10)))
                Text("Robot", color = ink, fontSize = t(26), fontWeight = FontWeight.Bold)
                if (goHome != null) {
                    Spacer(Modifier.width(u(14)))
                    HomeGlyph(ink, Modifier.size(u(30)).semantics { contentDescription = "Home" })
                }
            }
        }
        EStopIndicator(state, if (integrated) { if (sign.page == Page.UV_ON) SignColors.CautionYellow else Color(0xFF640014) } else Color(0xFFFF8196), emphasized = integrated && sign.page == Page.UV_ON)
        Spacer(Modifier.width(u(20)))
        BatteryIndicator(state, if (integrated) ink else null)
        Spacer(Modifier.width(u(24)))
        Button(onClick = { menuOpen = true }, shape = RoundedCornerShape(u(12)),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF234B69), contentColor = SignColors.White),
            border = BorderStroke(1.dp, Color(0xFF54758D)), modifier = Modifier.height(u(48))) {
            Text("☰  Menu", fontSize = t(20))
        }
    }
    if (menuOpen) RobotMenuOverlay(state, sign, onEngineering, onExit) { menuOpen = false }
}

@Composable
private fun RobotMenuOverlay(state: AgentState?, sign: Sign, onEngineering: () -> Unit, onExit: () -> Unit, onDismiss: () -> Unit) {
    val dispatch=LocalMenuActions.current
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    fun dismissThen(action: () -> Unit) {
        if (closing) return
        closing = true
        scope.launch { progress.animateTo(0f, tween(170)); onDismiss(); action() }
    }
    Dialog(onDismissRequest = { dismissThen {} }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        DisposableEffect(view) {
            (view.parent as? DialogWindowProvider)?.window?.insetsController?.hide(android.view.WindowInsets.Type.systemBars())
            onDispose {}
        }
        LaunchedEffect(Unit) { progress.animateTo(1f, tween(230)) }
        CompositionLocalProvider(LocalMenuActions provides {action -> dismissThen {dispatch(action)}}) {
            RobotMenuLayer(state, sign, progress.value,
                onEngineering = { dismissThen(onEngineering) }, onExit = { dismissThen(onExit) }, onDismiss = { dismissThen {} })
        }
    }
}

/** The same layer is used by the native dialog and the targeted screen renders. */
@Composable
internal fun RobotMenuLayer(state: AgentState?, sign: Sign, progress: Float = 1f,
    onEngineering: () -> Unit, onExit: () -> Unit, onDismiss: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .55f * progress)).clickable(onClick = onDismiss))
        Surface(color = MenuSurface, shadowElevation = 18.dp,
            shape = RoundedCornerShape(topStart = u(24), bottomStart = u(24)),
            border = BorderStroke(1.dp, MenuLine),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(u(440))
                .graphicsLayer { translationX = size.width * (1f - progress) }
                .pointerInput(Unit) { detectTapGestures(onTap = {}) }) {
            RobotMenuContent(state, sign, onEngineering, onExit, onDismiss)
        }
    }
}

/** A committed-width control sheet, with a single readable health summary. */
@Composable
internal fun RobotMenuContent(state: AgentState?, sign: Sign, onEngineering: () -> Unit, onExit: () -> Unit, onDismiss: () -> Unit) {
    val severity = menuSeverity(state)
    val statusColor = when (severity) {
        MenuSeverity.NORMAL -> Color(0xFF70DDA6)
        MenuSeverity.ATTENTION -> Color(0xFFFFB85C)
        MenuSeverity.FAULT -> Color(0xFFFF8196)
    }
    val warning = sign.level in setOf(Level.CAUTION, Level.WARNING, Level.DANGER, Level.STOP)
    val dispatch=LocalMenuActions.current
    Column(Modifier.fillMaxSize().padding(horizontal=u(28),vertical=u(16))) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(state?.rosHostname ?: "UVC ROBOT",color=SignColors.White,fontSize=t(20),lineHeight=t(26),fontWeight=FontWeight.Medium,
                modifier=Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
            TextButton(onClick=onDismiss,contentPadding=PaddingValues(0.dp),modifier=Modifier.size(u(48)).semantics {contentDescription="Close menu"}) {
                Canvas(Modifier.size(u(22))) {
                    val red=Color(0xFFFF8196);val stroke=size.width*.09f
                    drawLine(red,Offset(size.width*.2f,size.height*.2f),Offset(size.width*.8f,size.height*.8f),stroke,StrokeCap.Round)
                    drawLine(red,Offset(size.width*.8f,size.height*.2f),Offset(size.width*.2f,size.height*.8f),stroke,StrokeCap.Round)
                }
            }
        }
        Spacer(Modifier.height(u(12)))
        Row(Modifier.fillMaxWidth().height(u(56)).background(Color(0xFF20445F),RoundedCornerShape(u(12)))
            .clickable(enabled=!warning,onClick=onEngineering).padding(horizontal=u(16)),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(u(10))) {
            MenuGlyph("gear",SignColors.White)
            Text("STATUS",color=SignColors.White,fontSize=t(17),fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
            if(severity!=MenuSeverity.NORMAL) AlertSymbol(Modifier.size(u(22)),triangle=statusColor,mark=MenuSurface)
            else Box(Modifier.size(u(9)).background(statusColor,CircleShape))
            Text(if(severity==MenuSeverity.NORMAL) "Normal" else "Attention",color=statusColor,fontSize=t(17),fontWeight=FontWeight.Medium)
        }
        Spacer(Modifier.height(u(16)))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(u(12))) {
            MenuGridTile("Connect phone","phone",Modifier.weight(1f),!warning) {dispatch(MenuAction.PHONE)}
            MenuGridTile("Wi-Fi","wifi",Modifier.weight(1f),!warning,connected=LocalWifiConnection.current.connected) {dispatch(MenuAction.WIFI)}
        }
        Spacer(Modifier.height(u(12)))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(u(12))) {
            MenuGridTile("Routines","list",Modifier.weight(1f),!warning) {dispatch(MenuAction.ROUTINES)}
            MenuGridTile("Select map","map",Modifier.weight(1f),!warning) {dispatch(MenuAction.MAPS)}
        }
        Spacer(Modifier.weight(1f))
        Button(onClick={dispatch(MenuAction.CHARGER)},enabled=!warning,shape=RoundedCornerShape(u(16)),
            colors=ButtonDefaults.buttonColors(containerColor=SignColors.CalmGreen,contentColor=SignColors.Ink),modifier=Modifier.fillMaxWidth().height(u(60))) {
            MenuGlyph("bolt",if(warning) MenuMuted else SignColors.Ink,26);Spacer(Modifier.width(u(12)));Text("Go to charger",fontSize=t(20),fontWeight=FontWeight.SemiBold)
        }
        Spacer(Modifier.height(u(8)))
        OutlinedButton(onClick=onExit,shape=RoundedCornerShape(u(14)),border=BorderStroke(1.dp,MenuLine),
            modifier=Modifier.fillMaxWidth().height(u(56))) {
            MenuGlyph("exit",Color(0xFFFF8196),24);Spacer(Modifier.width(u(12)));Text("Exit app",color=SignColors.White,fontSize=t(19))
        }
    }
}

@Composable private fun MenuGridTile(label:String,icon:String,modifier:Modifier,enabled:Boolean,connected:Boolean=false,onClick:()->Unit) {
    val green=Color(0xFF70DDA6)
    val ink=if(!enabled) MenuMuted.copy(alpha=.5f) else if(connected) green else SignColors.White
    Surface(onClick=onClick,enabled=enabled,color=if(connected) Color(0xFF28516D) else Color(0xFF20445F),shape=RoundedCornerShape(u(16)),
        border=BorderStroke(if(connected) 2.dp else 1.dp,if(connected) green else MenuLine),modifier=modifier.height(u(112))) {
        Column(Modifier.fillMaxSize().padding(horizontal=u(10)),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.spacedBy(u(12),Alignment.CenterVertically)) {
            MenuGlyph(icon,ink,28)
            Text(label,color=ink,fontSize=t(19),fontWeight=FontWeight.Medium,textAlign=TextAlign.Center,maxLines=1)
            if(connected) Text("Connected",color=ink,fontSize=t(13),maxLines=1)
        }
    }
}

@Composable private fun MenuGlyph(kind:String,color:Color,iconSize:Int=22) {
    Canvas(Modifier.size(u(iconSize))) {
        val w=size.width;val h=size.height;val stroke=w*.075f
        fun line(x:Float,y:Float,x2:Float,y2:Float)=drawLine(color,Offset(w*x,h*y),Offset(w*x2,h*y2),stroke,StrokeCap.Round)
        when(kind) {
            "gear" -> {
                // Eight broad teeth and a clear hub opening, rather than radial spokes.
                val cog=Path().apply {
                    repeat(8) {tooth ->
                        val angles=listOf(-22.5,-14.0,-14.0,14.0,14.0,22.5)
                        val radii=listOf(.34f,.34f,.46f,.46f,.34f,.34f)
                        angles.forEachIndexed {i,offset ->
                            val angle=Math.toRadians(tooth*45.0+offset)
                            val x=w*(.5f+radii[i]*kotlin.math.cos(angle).toFloat())
                            val y=h*(.5f+radii[i]*kotlin.math.sin(angle).toFloat())
                            if(tooth==0 && i==0) moveTo(x,y) else lineTo(x,y)
                        }
                    }
                    close()
                    fillType=androidx.compose.ui.graphics.PathFillType.EvenOdd
                    addOval(androidx.compose.ui.geometry.Rect(w*.34f,h*.34f,w*.66f,h*.66f))
                }
                drawPath(cog,color)
            }
            "phone" -> {drawRoundRect(color,Offset(w*.24f,h*.08f),androidx.compose.ui.geometry.Size(w*.52f,h*.84f),androidx.compose.ui.geometry.CornerRadius(w*.07f),style=Stroke(stroke));line(.44f,.8f,.56f,.8f)}
            "wifi" -> {drawArc(color,215f,110f,false,Offset(w*.04f,h*.16f),androidx.compose.ui.geometry.Size(w*.92f,h*.92f),style=Stroke(stroke,cap=StrokeCap.Round));drawArc(color,215f,110f,false,Offset(w*.24f,h*.4f),androidx.compose.ui.geometry.Size(w*.52f,h*.52f),style=Stroke(stroke,cap=StrokeCap.Round));drawCircle(color,w*.065f,Offset(w*.5f,h*.85f))}
            "list" -> repeat(3){i->val y=.25f+i*.25f;drawCircle(color,w*.04f,Offset(w*.12f,h*y));line(.3f,y,.9f,y)}
            "map" -> {line(.08f,.22f,.34f,.1f);line(.34f,.1f,.66f,.24f);line(.66f,.24f,.92f,.1f);line(.08f,.22f,.08f,.9f);line(.08f,.9f,.34f,.76f);line(.34f,.76f,.66f,.9f);line(.66f,.9f,.92f,.76f);line(.92f,.76f,.92f,.1f);line(.34f,.1f,.34f,.76f);line(.66f,.24f,.66f,.9f)}
            "bolt" -> {val p=Path().apply {moveTo(w*.6f,h*.06f);lineTo(w*.2f,h*.55f);lineTo(w*.48f,h*.55f);lineTo(w*.4f,h*.94f);lineTo(w*.82f,h*.4f);lineTo(w*.54f,h*.4f);close()};drawPath(p,color,style=Stroke(stroke,join=StrokeJoin.Round))}
            "exit" -> {line(.43f,.15f,.15f,.15f);line(.15f,.15f,.15f,.85f);line(.15f,.85f,.43f,.85f);line(.43f,.5f,.9f,.5f);line(.7f,.3f,.9f,.5f);line(.7f,.7f,.9f,.5f)}
        }
    }
}

@Composable
private fun BatteryIndicator(state: AgentState?, tint: Color? = null) {
    val percent = state?.battery?.coerceIn(0, 100)
    val low = (state?.lowBattery ?: Tuning().lowBatteryDefault).coerceAtLeast(Tuning().lowBatteryFloor)
    val color = tint ?: when {
        state?.charging == true -> Color(0xFF70DDA6)
        percent == null -> SignColors.Grey
        percent <= (low + 15).coerceAtMost(100) -> Color(0xFFFFB85C)
        else -> SignColors.White
    }
    val fill = if(state?.charging != true && percent != null && percent <= low) Color(0xFFFF5263) else color
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(10))) {
        Canvas(Modifier.size(u(38), u(22))) {
            val w = size.width * 0.88f
            drawRoundRect(color, size = androidx.compose.ui.geometry.Size(w, size.height),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height * 0.15f), style = Stroke(size.height * 0.09f))
            drawRect(color, topLeft = Offset(size.width * 0.92f, size.height * 0.32f),
                size = androidx.compose.ui.geometry.Size(size.width * 0.08f, size.height * 0.36f))
            percent?.let { drawRect(fill, topLeft = Offset(size.width * 0.08f, size.height * 0.16f),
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

/** A pressed-only text flag. E-stop never changes the body or takes over a destination. */
@Composable
private fun EStopIndicator(state: AgentState?, color: Color, emphasized:Boolean=false) {
    if (state?.estop != true || !state.serialOk || Fault.NO_CORE_DATA.name in state.faults) return
    val ink=if(emphasized) Color.White else color
    val flag=if(emphasized) Modifier.background(Color(0xFF191C2C),RoundedCornerShape(u(9))).padding(horizontal=u(10),vertical=u(7)) else Modifier
    Row(flag,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(u(8))) {
        Canvas(Modifier.size(u(22)).semantics { contentDescription = "Emergency stop pressed" }) {
            val hex=Path().apply {
                for(i in 0 until 6) {
                    val angle=Math.PI/3*i
                    val x=center.x+size.width*.46f*kotlin.math.cos(angle).toFloat()
                    val y=center.y+size.height*.46f*kotlin.math.sin(angle).toFloat()
                    if(i==0) moveTo(x,y) else lineTo(x,y)
                }
                close()
            }
            // A fine contrasting edge keeps the red hexagon visible on red UV screens.
            drawPath(hex,Color(0xFFEF3340))
            drawPath(hex,ink,style=Stroke(size.width*.065f))
        }
        Text("E-STOP PRESSED", color = ink, fontSize = t(if(emphasized)19 else 18), fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Home family: the title is the anchor, without a decorative accent consuming space. */
@Composable
private fun WelcomeBody(sign: Sign) {
    if(sign.title == "ROBOT STATUS") {
        val raw=sign.lines.joinToString(" · ")
        val parts=raw.split(" · ")
        val structured=parts.size>=3 && parts[parts.size-2].matches(Regex("\\d+ of \\d+"))
        Box(Modifier.fillMaxSize().padding(horizontal=u(72),vertical=u(40)),contentAlignment=Alignment.Center) {
            Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(u(24))) {
                if(structured) Text(parts.dropLast(2).joinToString(" · "),color=SignColors.Grey,fontSize=t(26),textAlign=TextAlign.Center)
                val status=if(structured) parts.last() else raw
                val size=when {status.length>100->38;status.length>65->46;else->64}
                Text(status.uppercase(),color=SignColors.White,fontSize=t(size),lineHeight=t(size+14),
                    fontWeight=FontWeight.Medium,textAlign=TextAlign.Center)
                if(structured) Text(parts[parts.size-2],color=SignColors.CalmGreen,fontSize=t(28),textAlign=TextAlign.Center)
            }
        }
        return
    }
    val title = when (sign.page) {
        Page.STARTING -> "GETTING READY"
        Page.RUN_DONE -> "RUN COMPLETE"
        Page.NOT_READY -> "A LITTLE HELP,\nPLEASE"
        else -> "READY FOR\nDISINFECTION"
    }
    val instruction = when (sign.page) {
        Page.NOT_READY -> "Please contact the operator.\nDetails are available in Menu."
        Page.READY -> ""
        else -> ""
    }
    Row(Modifier.fillMaxSize().padding(horizontal = u(64), vertical = u(40)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(64))) {
        if (sign.page == Page.RUN_DONE) CompletionAvatar() else PresenceFace(concerned = sign.page == Page.NOT_READY)
        Column(Modifier.weight(1f)) {
            Text(title,color=if(sign.page==Page.RUN_DONE) Color(0xFF67DDE3) else SignColors.White,
                fontSize=t(if(sign.page==Page.READY)48 else 58),lineHeight=t(if(sign.page==Page.READY)58 else 66),
                fontWeight=FontWeight.Medium,letterSpacing=t(-1.5))
            if(sign.page==Page.STARTING) {
                Spacer(Modifier.height(u(24)))
                StartupMessage()
            } else if(instruction.isNotEmpty()) {
                Spacer(Modifier.height(u(24)))
                Text(instruction,color=SignColors.Grey,fontSize=t(27),lineHeight=t(38))
            }
        }
    }
}

/** A brief spring-in completion mark, followed by the usual avatar in the same footprint. */
@Composable
private fun CompletionAvatar() {
    var complete by remember { mutableStateOf(true) }
    val scale = remember { Animatable(.72f) }
    val opacity = remember { Animatable(1f) }
    val avatarOpacity = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        scale.animateTo(1f, spring(dampingRatio = .45f, stiffness = 420f))
        delay(1900)
        opacity.animateTo(0f, tween(220))
        complete = false
        avatarOpacity.animateTo(1f, tween(220))
    }
    Box(Modifier.size(u(328)), contentAlignment = Alignment.Center) {
        if (complete) Canvas(Modifier.size(u(328)).graphicsLayer {
            scaleX = scale.value; scaleY = scale.value; alpha = opacity.value
        }) {
            val green = Color(0xFF58DF9C)
            drawCircle(green.copy(alpha = .12f), radius = size.minDimension * .45f)
            drawCircle(green, radius = size.minDimension * .45f, style = Stroke(size.width * .025f))
            val tick = Path().apply {
                moveTo(size.width * .28f, size.height * .51f)
                lineTo(size.width * .44f, size.height * .67f)
                lineTo(size.width * .73f, size.height * .34f)
            }
            drawPath(tick, green, style = Stroke(size.width * .055f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else Box(Modifier.graphicsLayer { alpha = avatarOpacity.value }) { PresenceFace(false) }
    }
}

@Composable
private fun StartupMessage() {
    val messages=remember { listOf("Checking the connection...", "Please wait a moment...") }
    var index by remember { mutableIntStateOf(0) }
    val phase=remember { Animatable(0f) }
    val distance=with(LocalDensity.current) { u(8).toPx() }
    LaunchedEffect(Unit) {
        while(true) {
            delay(2400)
            phase.animateTo(-1f,tween(240))
            index=(index+1)%messages.size
            phase.snapTo(1f)
            phase.animateTo(0f,tween(240))
        }
    }
    Box(Modifier.fillMaxWidth().height(u(40)).clipToBounds()) {
        Text(messages[index],color=SignColors.Grey,fontSize=t(27),lineHeight=t(38),maxLines=1,softWrap=false,
            modifier=Modifier.graphicsLayer { translationY=phase.value*distance;alpha=1f-abs(phase.value) })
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
    if (sign.title == "PHONE CONNECTION LOST") { ConnectionLostBody(); return }
    if (sign.title == "ROBOT NEEDS ATTENTION" || sign.page == Page.NOT_READY) { FaultBody(sign); return }
    if (sign.page == Page.RUN_DONE) { RunCompleteBody(); return }
    if (sign.page == Page.TO_CHARGER) { ChargingBody(state); return }
    if (sign.page == Page.TRIP_STOPPED) { TripStoppedBody(sign, state?.estop == true); return }
    if (normalMotion(sign)) { MovingBody(); return }
    if (immersive(sign)) { ImmersiveWarning(sign); return }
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

/** Completion uses the same fixed illustration slot as Home, with a balanced two-line title. */
@Composable
private fun RunCompleteBody() {
    Box(Modifier.fillMaxSize().padding(horizontal=u(40),vertical=u(32)),contentAlignment=Alignment.Center) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(u(28))) {
            CompletionAvatar()
            Text("RUN\nCOMPLETE",color=Color(0xFF67DDE3),fontSize=t(58),lineHeight=t(68),fontWeight=FontWeight.Medium)
        }
    }
}

@Composable
private fun ConnectionLostBody() {
    Row(Modifier.fillMaxSize().padding(horizontal = u(64), vertical = u(40)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(64))) {
        Canvas(Modifier.size(u(328))) {
            val muted = Color(0xFF91B1C5)
            val orange = Color(0xFFFFAD52)
            val stroke = size.width * .018f
            drawRoundRect(muted, Offset(size.width * .33f, size.height * .20f),
                androidx.compose.ui.geometry.Size(size.width * .34f, size.height * .60f),
                androidx.compose.ui.geometry.CornerRadius(size.width * .035f), style = Stroke(stroke))
            drawLine(muted,Offset(size.width*.43f,size.height*.26f),Offset(size.width*.57f,size.height*.26f),stroke,StrokeCap.Round)
            drawCircle(muted,size.width*.012f,Offset(size.width*.5f,size.height*.74f))
            val prohibition = Path().apply {
                val center=Offset(size.width*.5f,size.height*.5f);val radius=size.width*.43f
                addOval(androidx.compose.ui.geometry.Rect(center.x-radius,center.y-radius,center.x+radius,center.y+radius))
                val d=radius*.7071068f
                moveTo(center.x-d,center.y+d);lineTo(center.x+d,center.y-d)
            }
            drawPath(prohibition,orange,style=Stroke(size.width*.020f,cap=StrokeCap.Round))
        }
        Column(Modifier.weight(1f)) {
            Text("PHONE CONNECTION\nLOST",color=SignColors.White,fontSize=t(44),lineHeight=t(55),fontWeight=FontWeight.Medium)
            Spacer(Modifier.height(u(24)))
            Text("RECONNECT YOUR PHONE",color=Color(0xFFFFAD52),fontSize=t(25),lineHeight=t(34),fontWeight=FontWeight.SemiBold)
        }
    }
}

/** One diagnostic visual language for a run fault and an unavailable robot connection. */
@Composable
private fun FaultBody(sign: Sign) {
    val connection = sign.lines.any { it.contains("No data from") || it.contains("No status from") }
    Row(Modifier.fillMaxSize().padding(horizontal=u(64),vertical=u(40)),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(u(64))) {
        Canvas(Modifier.size(u(328))) {
            val amber=Color(0xFFFFAD52)
            drawCircle(amber.copy(alpha=.08f),radius=size.width*.43f)
            drawCircle(amber,radius=size.width*.43f,style=Stroke(size.width*.018f))
            drawLine(amber,Offset(size.width*.5f,size.height*.28f),Offset(size.width*.5f,size.height*.55f),size.width*.045f,StrokeCap.Round)
            drawCircle(amber,size.width*.024f,Offset(size.width*.5f,size.height*.69f))
        }
        Column(Modifier.weight(1f)) {
            Text(if(connection) "ROBOT CONNECTION\nUNAVAILABLE" else "ROBOT NEEDS\nATTENTION",
                color=SignColors.White,fontSize=t(44),lineHeight=t(55),fontWeight=FontWeight.Medium)
            Spacer(Modifier.height(u(22)))
            Text("OPEN MENU FOR DETAILS",color=Color(0xFFFFAD52),fontSize=t(25),lineHeight=t(34),fontWeight=FontWeight.Medium)
        }
    }
}

/** The e-stop ended a trip: where it was going, Resume (drives on, once the e-stop is up) and Cancel (clears this page). Not emergency controls. */
@Composable
private fun TripStoppedBody(sign: Sign, estop: Boolean) {
    val cancel = LocalCancelTrip.current
    val resume = LocalResumeTrip.current
    val scope = rememberCoroutineScope()
    var refused by remember(sign.lines) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val amber = Color(0xFFFFAD52)
    Row(Modifier.fillMaxSize().padding(horizontal = u(64), vertical = u(40)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(64))) {
        Canvas(Modifier.size(u(280))) {
            drawCircle(amber.copy(alpha = .08f), radius = size.width * .43f)
            drawCircle(amber, radius = size.width * .43f, style = Stroke(size.width * .018f))
            val side = size.width * .30f
            drawRoundRect(amber, Offset((size.width - side) / 2, (size.height - side) / 2),
                androidx.compose.ui.geometry.Size(side, side), androidx.compose.ui.geometry.CornerRadius(size.width * .03f))
        }
        Column(Modifier.weight(1f)) {
            Text("TRIP STOPPED", color = amber, fontSize = t(25), fontWeight = FontWeight.SemiBold, letterSpacing = t(1.5))
            Spacer(Modifier.height(u(16)))
            sign.lines.getOrNull(0)?.let { Text(it, color = SignColors.White, fontSize = t(48), lineHeight = t(58), fontWeight = FontWeight.Medium, maxLines = 2) }
            Spacer(Modifier.height(u(12)))
            sign.lines.getOrNull(1)?.let { Text(it, color = SignColors.Grey, fontSize = t(28), lineHeight = t(36)) }
            Spacer(Modifier.height(u(32)))
            Row(horizontalArrangement = Arrangement.spacedBy(u(20))) {
                Button(onClick = {
                        busy = true; refused = null
                        scope.launch { refused = resume().firstOrNull(); busy = false }
                    }, enabled = !estop && !busy, shape = RoundedCornerShape(u(16)), modifier = Modifier.height(u(72)),
                    colors = ButtonDefaults.buttonColors(containerColor = SignColors.White, contentColor = SignColors.Black)) {
                    Text("Resume", fontSize = t(28), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = u(24)))
                }
                OutlinedButton(onClick = cancel, enabled = !busy, shape = RoundedCornerShape(u(16)), modifier = Modifier.height(u(72)),
                    border = BorderStroke(u(2), SignColors.White),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SignColors.White)) {
                    Canvas(Modifier.size(u(22))) {
                        val w = size.width * .14f
                        drawLine(SignColors.White, Offset(0f, 0f), Offset(size.width, size.height), w, StrokeCap.Round)
                        drawLine(SignColors.White, Offset(size.width, 0f), Offset(0f, size.height), w, StrokeCap.Round)
                    }
                    Spacer(Modifier.width(u(14)))
                    Text("Cancel", fontSize = t(28), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(end = u(12)))
                }
            }
            if (estop) Text("Release the e-stop to resume", color = SignColors.Grey, fontSize = t(22), modifier = Modifier.padding(top = u(14)))
            refused?.let { Text(it, color = amber, fontSize = t(22), lineHeight = t(28), modifier = Modifier.padding(top = u(14)), maxLines = 2) }
        }
    }
}

/** Charge is a normal operation. Low-battery styling is tied to the trip reason, not the reading. */
@Composable
private fun ChargingBody(state: AgentState?) {
    val lowReturn = Signage.isLowBatteryReturn(state)
    val orange = Color(0xFFFFAD52)
    val fluid = if (lowReturn) {
        val motion = rememberInfiniteTransition(label = "low battery")
        val alpha by motion.animateFloat(.62f, 1f,
            infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Reverse), label = "battery fill")
        alpha
    } else 1f
    Row(Modifier.fillMaxSize().padding(horizontal = u(64), vertical = u(40)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(64))) {
        Canvas(Modifier.size(u(328))) {
            if (lowReturn) {
                val left = size.width * .06f; val top = size.height * .27f
                val width = size.width * .81f; val height = size.height * .46f
                val stroke = size.width * .018f
                drawRoundRect(SignColors.White, Offset(left, top), androidx.compose.ui.geometry.Size(width, height),
                    androidx.compose.ui.geometry.CornerRadius(size.width * .045f), style = Stroke(stroke))
                drawRoundRect(SignColors.White, Offset(size.width * .90f, size.height * .42f),
                    androidx.compose.ui.geometry.Size(size.width * .05f, size.height * .16f), androidx.compose.ui.geometry.CornerRadius(stroke))
                val inset = size.width * .035f
                val level = ((state?.battery ?: 15).coerceIn(3, 100)) / 100f
                drawRoundRect(orange.copy(alpha = fluid), Offset(left + inset, top + inset),
                    androidx.compose.ui.geometry.Size((width - inset * 2) * level, height - inset * 2),
                    androidx.compose.ui.geometry.CornerRadius(size.width * .014f))
            } else {
                val bolt = Path().apply {
                    moveTo(size.width * .61f, size.height * .09f)
                    lineTo(size.width * .23f, size.height * .55f)
                    lineTo(size.width * .47f, size.height * .55f)
                    lineTo(size.width * .38f, size.height * .91f)
                    lineTo(size.width * .79f, size.height * .40f)
                    lineTo(size.width * .55f, size.height * .40f)
                    close()
                }
                drawPath(bolt, Color(0xFF67DDE3))
            }
        }
        Column(Modifier.weight(1f)) {
            if (lowReturn) {
                Text("BATTERY LOW", color = orange, fontSize = t(25), fontWeight = FontWeight.SemiBold, letterSpacing = t(1.5))
                Spacer(Modifier.height(u(20)))
            }
            Text(if (lowReturn) "RETURNING TO\nCHARGE" else "GOING TO\nCHARGE",
                color = SignColors.White, fontSize = t(52), lineHeight = t(64), fontWeight = FontWeight.Medium)
        }
    }
}

/** Ground-plane arrows project from a vanishing point and approach the viewer. */
@Composable
private fun MovingBody() {
    val motion = rememberInfiniteTransition(label = "approaching motion")
    val phase by motion.animateFloat(0f, 1f,
        infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "depth flow")
    Box(Modifier.fillMaxSize().padding(horizontal = u(48), vertical = u(24))) {
        Text("ROBOT MOVING", color = SignColors.White, fontSize = t(34), fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = u(12)))
        Canvas(Modifier.align(Alignment.Center).offset(y = u(-12)).size(u(660), u(330)).clipToBounds()) {
            val cyan = Color(0xFF67DDE3)
            val horizon = size.height * .04f
            val focal = size.width * .94f
            val eyeHeight = .72f
            fun project(x: Float, z: Float): Offset = Offset(size.width / 2 + focal * x / z, horizon + focal * eyeHeight / z)
            // Converging, restrained guides reinforce depth rather than a left/right direction.
            for (side in listOf(-1f, 1f)) drawLine(cyan.copy(alpha = .12f),
                project(side * .68f, 8f), project(side * .68f, 1.1f), size.width * .002f)
            // Paint far-to-near so nearer arrow faces naturally occlude the distant ones.
            val arrows = (0..3).map { ((phase + it / 4f) % 1f) }.sorted()
            for (travel in arrows) {
                val z = 8f - travel * 6.4f
                val fadeIn = (travel / .14f).coerceIn(0f, 1f)
                val fadeOut = ((1f - travel) / .14f).coerceIn(0f, 1f)
                val alpha = fadeIn * fadeOut
                val vertices = listOf(-.46f to z, -.17f to z, -.17f to (z + .95f),
                    .17f to (z + .95f), .17f to z, .46f to z, 0f to (z - .60f))
                val points = vertices.map { (x, depth) -> project(x, depth) }
                val thickness = size.height * .035f / z
                val side = Path().apply {
                    points.forEachIndexed { i, pt -> if (i == 0) moveTo(pt.x, pt.y + thickness) else lineTo(pt.x, pt.y + thickness) }
                    close()
                }
                drawPath(side, Color(0xFF21899F).copy(alpha = alpha))
                val face = Path().apply {
                    points.forEachIndexed { i, pt -> if (i == 0) moveTo(pt.x, pt.y) else lineTo(pt.x, pt.y) }
                    close()
                }
                drawPath(face, cyan.copy(alpha = alpha))
                // Bright near-facing edges make the arrow heads feel raised from the plane.
                val edge = Path().apply {
                    moveTo(points[5].x, points[5].y)
                    lineTo(points[6].x, points[6].y)
                    lineTo(points[0].x, points[0].y)
                }
                drawPath(edge, SignColors.White.copy(alpha = alpha),
                    style = Stroke(size.width * .016f / z, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Text("KEEP CLEAR", color = Color(0xFF67DDE3), fontSize = t(58), lineHeight = t(68), fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = u(12)))
    }
}

/** Full-view countdown/UV states, with one stable central time anchor. */
@Composable
private fun ImmersiveWarning(sign: Sign) {
    val live=sign.page==Page.UV_ON
    val fg=if(live) SignColors.White else SignColors.Black
    Box(Modifier.fillMaxSize().padding(horizontal=u(48),vertical=u(24))) {
        if(sign.page==Page.PAUSED) {
            val pulse=remember { Animatable(1f) }
            // Two slow pulses draw attention without sustained blinking or disappearing text.
            LaunchedEffect(Unit) { repeat(2) { pulse.animateTo(.75f,tween(1200));pulse.animateTo(1f,tween(1200)) } }
            Row(Modifier.align(Alignment.Center).offset(y = u(-30)),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(u(32))) {
                Column(Modifier.width(u(700)), horizontalAlignment = Alignment.Start) {
                    Text("UV PAUSED", color = fg, fontSize = t(36), lineHeight = t(44), fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(u(20)))
                    Text("MOVEMENT DETECTED", color = fg.copy(alpha = pulse.value), fontSize = t(60),
                        lineHeight = t(72), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                }
                Canvas(Modifier.size(u(96))) {
                    drawCircle(fg,style=Stroke(size.width*.055f))
                    val w=size.width*.11f; val h=size.height*.38f
                    drawRoundRect(fg,Offset(size.width*.32f,size.height*.31f),androidx.compose.ui.geometry.Size(w,h),androidx.compose.ui.geometry.CornerRadius(w*.2f))
                    drawRoundRect(fg,Offset(size.width*.57f,size.height*.31f),androidx.compose.ui.geometry.Size(w,h),androidx.compose.ui.geometry.CornerRadius(w*.2f))
                }
            }
            Text("LEAVE THE ROOM", color = fg, fontSize = t(38), fontWeight = FontWeight.Medium,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = u(32)), textAlign = TextAlign.Center)
        } else {
            Row(Modifier.align(Alignment.TopCenter).padding(top=u(12)),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(u(16))) {
                Pictogram(sign,Modifier.size(u(80)))
                Text(if(live) "UV LIGHT ON" else sign.title,color=fg,fontSize=t(34),fontWeight=FontWeight.Bold)
            }
            val timer=sign.big ?: "0:00"
            val minutes=timer.substringBefore(':');val seconds=timer.substringAfter(':',"00")
            val number=buildAnnotatedString {
                withStyle(SpanStyle(color=if(minutes=="0") fg.copy(alpha=.75f) else fg)) { append(minutes) }
                append(":");append(seconds)
            }
            Column(Modifier.align(Alignment.Center).offset(y=u(-36)),horizontalAlignment=Alignment.CenterHorizontally) {
                Text(number,color=fg,fontSize=t(180),lineHeight=t(190),fontWeight=FontWeight.Bold,
                    style=TextStyle(fontFeatureSettings="tnum"),maxLines=1,softWrap=false)
            }
            if (live) Text("STAY OUT", color = SignColors.CautionYellow, fontSize = t(58), fontWeight = FontWeight.Black,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = u(80)))
            Text(if(live) "UV LIGHT HARMS EYES AND SKIN" else if (sign.title == "UV LIGHT RESUMES IN") "LEAVE THE ROOM" else "LEAVE THE ROOM NOW",color=fg,
                fontSize=t(if(live)28 else 38),fontWeight=FontWeight.Bold,
                modifier=Modifier.align(Alignment.BottomCenter).padding(bottom=u(12)),textAlign=TextAlign.Center)
        }
    }
}

/** The live code and expired-code action share one focal position and one bottom instruction. */
@Composable
private fun PairingBody(code: String?, sign: Sign, onRefresh: () -> Unit) {
    val cyan=Color(0xFF67DDE3)
    Box(Modifier.fillMaxSize().padding(horizontal=u(48),vertical=u(24))) {
        if(code!=null) {
            Box(Modifier.align(Alignment.Center).offset(y=u(-36)).size(u(690),u(200)),contentAlignment=Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val color=cyan.copy(alpha=.55f);val len=size.height*.18f;val w=size.width;val h=size.height;val stroke=size.height*.014f
                    for((x,y,dx,dy) in listOf(listOf(0f,0f,1f,1f),listOf(w,0f,-1f,1f),listOf(0f,h,1f,-1f),listOf(w,h,-1f,-1f))) {
                        drawLine(color,Offset(x+dx*len,y),Offset(x,y),stroke,StrokeCap.Round)
                        drawLine(color,Offset(x,y),Offset(x,y+dy*len),stroke,StrokeCap.Round)
                    }
                }
                Text("PAIRING CODE",color=SignColors.Grey,fontSize=t(18),letterSpacing=t(2),fontWeight=FontWeight.Medium,
                    modifier=Modifier.align(Alignment.TopCenter).offset(y=u(-34)))
                Text(code.chunked(3).joinToString(" "),color=SignColors.White,fontSize=t(132),lineHeight=t(160),letterSpacing=t(8),
                    fontWeight=FontWeight.Medium,style=TextStyle(fontFeatureSettings="tnum"),maxLines=1,softWrap=false)
            }
        } else {
            Column(Modifier.align(Alignment.Center).offset(y=u(-30)),horizontalAlignment=Alignment.CenterHorizontally) {
                Text("CODE EXPIRED",color=Color(0xFFFFAD52),fontSize=t(23),fontWeight=FontWeight.SemiBold,letterSpacing=t(2))
                Spacer(Modifier.height(u(18)))
                TextButton(onClick=onRefresh,shape=RoundedCornerShape(u(24)),
                    colors=ButtonDefaults.textButtonColors(containerColor=Color.Transparent),
                    modifier=Modifier.size(u(260),u(220))) {
                    Column(horizontalAlignment=Alignment.CenterHorizontally) {
                        Canvas(Modifier.size(u(132))) {
                            val stroke=size.width*.055f;val inset=size.width*.16f
                            drawArc(cyan,-90f,300f,false,Offset(inset,inset),androidx.compose.ui.geometry.Size(size.width-2*inset,size.height-2*inset),style=Stroke(stroke,cap=StrokeCap.Round))
                            val angle=Math.toRadians(210.0);val radius=size.width*.34f
                            val end=Offset(size.width*.5f+kotlin.math.cos(angle).toFloat()*radius,size.height*.5f+kotlin.math.sin(angle).toFloat()*radius)
                            val dir=Offset(.5f,-.866f);val normal=Offset(.866f,.5f)
                            val arrow=Path().apply {
                                moveTo(end.x+dir.x*stroke*1.7f,end.y+dir.y*stroke*1.7f)
                                lineTo(end.x-dir.x*stroke*1.7f+normal.x*stroke*1.4f,end.y-dir.y*stroke*1.7f+normal.y*stroke*1.4f)
                                lineTo(end.x-dir.x*stroke*1.7f-normal.x*stroke*1.4f,end.y-dir.y*stroke*1.7f-normal.y*stroke*1.4f)
                                close()
                            }
                            drawPath(arrow,cyan)
                        }
                        Spacer(Modifier.height(u(12)))
                        Text("REFRESH",color=SignColors.White,fontSize=t(24),fontWeight=FontWeight.SemiBold)
                    }
                }
            }
        }
        Text("CONNECT YOUR PHONE",color=cyan,fontSize=t(32),fontWeight=FontWeight.Medium,
            modifier=Modifier.align(Alignment.BottomCenter).padding(bottom=u(18)))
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
            Page.NOT_READY, Page.TRIP_STOPPED -> infoTriangle()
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

