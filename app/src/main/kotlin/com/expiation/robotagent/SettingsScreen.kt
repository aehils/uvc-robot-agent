package com.expiation.robotagent

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.expiation.robotagent.core.*
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object ToolsColors {
 val Background=Color(0xFF0D2538); val Panel=Color(0xFF183A52); val Muted=Color(0xFFADC3D2)
 val Accent=Color(0xFF67DDE3); val Green=Color(0xFF70DDA6); val Amber=Color(0xFFFFB85C); val Red=Color(0xFFFF8196)
 val Line=Color(0xFF2E4D63)
}
internal enum class ToolsPage(val label:String) { OVERVIEW("Status"), CONNECTIONS("Connections"), DIAGNOSTICS("Diagnostics"), TESTS("Tests"), LOG("Activity log") }
internal data class ToolsData(val state:AgentState?,val link:String="—",val port:String="—",val voice:String="—",val pairing:String="—",val code:String?=null,val lines:List<LogLine> = emptyList(),val wifi:WifiConnection=WifiConnection())
internal data class ToolsActions(val pair:()->Unit={},val forget:()->Unit={},val sensor:(Boolean)->Unit={},val speak:()->Unit={},val uv:()->Unit={})

@Composable
internal fun Screen(onDone:()->Unit,onPreview:()->Unit,onWifi:()->Unit,initialPage:ToolsPage=ToolsPage.OVERVIEW) {
 val st by AgentHub.state.collectAsStateWithLifecycle()
 val wifiConnection by AgentHub.wifiConnection.collectAsStateWithLifecycle()
 val link by AgentHub.link.collectAsStateWithLifecycle();val port by AgentHub.portCheck.collectAsStateWithLifecycle()
 val voice by AgentHub.voiceStatus.collectAsStateWithLifecycle();val pairing by AgentHub.pairingStatus.collectAsStateWithLifecycle()
 val code by AgentHub.pairCode.collectAsStateWithLifecycle()
 // The high-volume log is collected only while its destination is visible.
 RobotSettings(ToolsData(st,link,port,voice,pairing,code,wifi=wifiConnection),ToolsActions(
  pair={AgentHub.showPairCode()},forget={AgentHub.forgetPhones()},sensor={AgentHub.sensor(it)},
  speak={AgentHub.speakTest()},uv={AgentHub.screenLamp(10)}),onDone,onWifi,initialPage,liveLog=true)
}

@Composable
internal fun RobotSettings(data:ToolsData,actions:ToolsActions,onDone:()->Unit,onWifi:()->Unit,
 initialPage:ToolsPage=ToolsPage.OVERVIEW,liveLog:Boolean=false) {
 var pageName by rememberSaveable { mutableStateOf(initialPage.name) }
 var operatorPage by rememberSaveable {mutableStateOf(ToolsPage.OVERVIEW.name)}
 val page=ToolsPage.valueOf(pageName)
 val service=page in listOf(ToolsPage.DIAGNOSTICS,ToolsPage.TESTS,ToolsPage.LOG)
 fun back() {if(service) pageName=operatorPage else onDone()}
 if(androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!=null) BackHandler {back()}
 Column(Modifier.fillMaxSize().background(ToolsColors.Background).padding(horizontal=40.dp,vertical=12.dp)) {
  SettingsHeading(if(service) "Service tools" else "Robot settings",if(service) "Settings" else "Back to robot",{back()},
   action=if(!service) ({ TextButton(onClick={operatorPage=pageName;pageName=ToolsPage.DIAGNOSTICS.name}) {Text("Service tools",color=ToolsColors.Muted,fontSize=16.sp)} }) else null)
  Spacer(Modifier.height(8.dp))
  val destinations=if(service) listOf(ToolsPage.DIAGNOSTICS,ToolsPage.TESTS,ToolsPage.LOG) else listOf(ToolsPage.OVERVIEW,ToolsPage.CONNECTIONS)
  Row(Modifier.fillMaxWidth().height(44.dp),horizontalArrangement=Arrangement.spacedBy(30.dp)) {
   destinations.forEach {destination->
    val selected=destination==page
    Column(Modifier.width(148.dp).height(44.dp).selectable(selected=selected,role=Role.Tab,onClick={pageName=destination.name}).padding(horizontal=8.dp),horizontalAlignment=Alignment.CenterHorizontally) {
     Box(Modifier.weight(1f),contentAlignment=Alignment.Center) {Text(destination.label,color=if(selected) ToolsColors.Accent else ToolsColors.Muted,fontSize=18.sp,fontWeight=if(selected) FontWeight.SemiBold else FontWeight.Normal)}
     Box(Modifier.fillMaxWidth().height(2.dp).background(if(selected) ToolsColors.Accent else Color.Transparent))
    }
   }
  }
  HorizontalDivider(color=ToolsColors.Line)
  Spacer(Modifier.height(18.dp))
  Box(Modifier.weight(1f)) {
   when(page) {
    ToolsPage.OVERVIEW -> OperatorStatus(data)
    ToolsPage.CONNECTIONS -> ConnectionsPanel(data,actions,onWifi)
    ToolsPage.DIAGNOSTICS -> OverviewPanel(data)
    ToolsPage.TESTS -> TestsPanel(data,actions)
    ToolsPage.LOG -> Column {if(liveLog) LiveActivityPanel(data.state) else ActivityPanel(data.state,data.lines)}
   }
  }
 }
}

@Composable internal fun SettingsHeading(title:String,backLabel:String,onBack:()->Unit,action:(@Composable ()->Unit)?=null) {
 Column(Modifier.fillMaxWidth()) {
  Row(Modifier.fillMaxWidth().height(44.dp),verticalAlignment=Alignment.CenterVertically) {
   TextButton(onClick=onBack,contentPadding=PaddingValues(0.dp),modifier=Modifier.heightIn(min=48.dp)) {
    Canvas(Modifier.size(18.dp)) {
     val ink=ToolsColors.Accent;val stroke=2.dp.toPx()
     drawLine(ink,androidx.compose.ui.geometry.Offset(size.width*.86f,size.height*.5f),androidx.compose.ui.geometry.Offset(size.width*.16f,size.height*.5f),stroke,cap=androidx.compose.ui.graphics.StrokeCap.Round)
     drawLine(ink,androidx.compose.ui.geometry.Offset(size.width*.16f,size.height*.5f),androidx.compose.ui.geometry.Offset(size.width*.46f,size.height*.2f),stroke,cap=androidx.compose.ui.graphics.StrokeCap.Round)
     drawLine(ink,androidx.compose.ui.geometry.Offset(size.width*.16f,size.height*.5f),androidx.compose.ui.geometry.Offset(size.width*.46f,size.height*.8f),stroke,cap=androidx.compose.ui.graphics.StrokeCap.Round)
    }
    Spacer(Modifier.width(10.dp));Text(backLabel,color=ToolsColors.Accent,fontSize=16.sp)
   }
   Spacer(Modifier.weight(1f));action?.invoke()
  }
  Text(title,color=Color.White,fontSize=30.sp,lineHeight=36.sp,fontWeight=FontWeight.Medium,modifier=Modifier.padding(top=4.dp))
 }
}

@Composable internal fun WifiConnectionSummary(wifi:WifiConnection,showLabel:Boolean=true) {
 Column(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
  Text((if(showLabel) "Wi-Fi · " else "")+wifi.status,color=if(wifi.connected) ToolsColors.Green else ToolsColors.Muted,fontSize=18.sp,fontWeight=FontWeight.SemiBold)
  if(wifi.connected) Text(wifi.network,color=Color.White,fontSize=26.sp,fontWeight=FontWeight.Medium)
  wifi.hint?.let {Text(it,color=ToolsColors.Muted,fontSize=16.sp,lineHeight=22.sp)}
 }
}

@Composable private fun OperatorStatus(data:ToolsData) {
 val st=data.state
 val faults=st?.faults.orEmpty().filter {it !in setOf("LOCKED","PERSON","ESTOP")}
 ToolScroll {
  Text(when {st==null->"Connecting to robot…";st.serialOk!=true->"Robot unavailable";faults.isNotEmpty()->"Something needs attention";else->"Robot connected"},
   color=if(faults.isNotEmpty()) ToolsColors.Amber else Color.White,fontSize=34.sp,fontWeight=FontWeight.Medium)
  Text(if(faults.isNotEmpty()) faults.joinToString(" · ",transform=::faultText) else if(st?.controller==Agent.LOCAL_CONTROLLER) "Routine started on this robot." else if(st?.controller!=null) "Your phone is connected." else "Connect your phone to get started.",color=ToolsColors.Muted,fontSize=19.sp,lineHeight=28.sp)
  Spacer(Modifier.height(10.dp))
  WifiConnectionSummary(data.wifi)
  Row(horizontalArrangement=Arrangement.spacedBy(56.dp)) {
   Column(Modifier.weight(1f)) {
    ToolValue("Battery",st?.battery?.let {"$it%"+(if(st.charging==true) " · charging" else "")} ?: "Unavailable")
    HorizontalDivider(color=ToolsColors.Line)
    ToolValue("UV lamps",if(st==null) "Unavailable" else when(st.lamp) {is LampState.On->"On";is LampState.Countdown->"Countdown";is LampState.PersonWait->"Paused";else->"Off"})
   }
   Column(Modifier.weight(1f)) {
    ToolValue("Routine",st?.taskLine ?: if(st==null) "Unavailable" else "None running")
    HorizontalDivider(color=ToolsColors.Line)
    ToolValue("Charging",st?.let {if(it.charge=="ok") "Standby" else it.chargeReason ?: it.charge} ?: "Unavailable")
   }
  }
 }
}

/** Match the existing 1024-unit signage on head units with different Android densities. */
@Composable internal fun RobotToolsViewport(content:@Composable ()->Unit) {
 BoxWithConstraints(Modifier.fillMaxSize()) {
  val density=androidx.compose.ui.platform.LocalDensity.current
  val scale=maxWidth.value/1024f
  CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density*scale,density.fontScale)) {content()}
 }
}

@Composable private fun ToolScroll(content:@Composable ColumnScope.()->Unit) {
 val scroll=rememberScrollState()
 Box(Modifier.fillMaxSize()) {
  Column(Modifier.fillMaxSize().padding(end=10.dp).verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(14.dp),content=content)
  Canvas(Modifier.align(Alignment.CenterEnd).width(3.dp).fillMaxHeight()) {
   if(scroll.maxValue>0 && scroll.maxValue<Int.MAX_VALUE) {
    val fraction=size.height/(size.height+scroll.maxValue)
    val thumb=(size.height*fraction).coerceAtLeast(24.dp.toPx())
    val y=(size.height-thumb)*(scroll.value.toFloat()/scroll.maxValue)
    drawRoundRect(ToolsColors.Line,cornerRadius=androidx.compose.ui.geometry.CornerRadius(size.width))
    drawRoundRect(ToolsColors.Muted.copy(alpha=.65f),topLeft=androidx.compose.ui.geometry.Offset(0f,y),size=androidx.compose.ui.geometry.Size(size.width,thumb),cornerRadius=androidx.compose.ui.geometry.CornerRadius(size.width))
   }
  }
 }
}

@Composable internal fun ToolCard(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
 Column(modifier) {content();HorizontalDivider(Modifier.padding(top=12.dp),color=ToolsColors.Line)}
}
@Composable internal fun ToolLabel(text:String) {Text(text,color=ToolsColors.Muted,fontSize=13.sp,letterSpacing=1.2.sp,fontWeight=FontWeight.Medium)}
@Composable internal fun ToolValue(label:String,value:String,color:Color=Color.White) {
 Row(Modifier.fillMaxWidth().padding(vertical=10.dp),horizontalArrangement=Arrangement.spacedBy(14.dp)) {
  Text(label,color=ToolsColors.Muted,fontSize=17.sp,modifier=Modifier.width(132.dp))
  Text(value,color=color,fontSize=18.sp,modifier=Modifier.weight(1f))
 }
}
internal fun faultText(name:String)=Fault.entries.firstOrNull {it.name==name}?.text ?: name.replace('_',' ').lowercase()
@Composable private fun OverviewPanel(data:ToolsData) {
 val st=data.state
 ToolScroll {
  val faults=st?.faults.orEmpty().filter {it !in setOf("LOCKED","PERSON","ESTOP")}
  if(st==null || faults.isNotEmpty()) ToolCard(Modifier.fillMaxWidth()) {
   Text(if(st==null) "Waiting for robot data" else "Needs attention",color=ToolsColors.Amber,fontSize=20.sp,fontWeight=FontWeight.SemiBold)
   if(faults.isNotEmpty()) Text(faults.joinToString("\n",transform=::faultText),color=Color.White,fontSize=18.sp,modifier=Modifier.padding(top=8.dp))
  }
  ToolCard(Modifier.fillMaxWidth()) {
   ToolLabel("DEVICE")
   ToolValue("Robot ID",st?.rosHostname ?: "Unavailable")
   ToolValue("Serial port",data.port)
   ToolValue("Base link",data.link)
   ToolValue("Voice",data.voice)
   ToolValue("Controller",st?.controller ?: "None")
   ToolValue("Pairing",data.pairing.ifBlank {"Unavailable"})
  }
  Row(horizontalArrangement=Arrangement.spacedBy(14.dp)) {
   ToolCard(Modifier.weight(1f)) {
    ToolLabel("BATTERY")
    Text(st?.battery?.let {"$it%"} ?: "Unavailable",color=Color.White,fontSize=34.sp,modifier=Modifier.padding(top=8.dp))
    Text(when(st?.charging) {true->"Charging";false->"Not charging";null->"Charging state unavailable"},color=ToolsColors.Muted,fontSize=17.sp)
   }
   ToolCard(Modifier.weight(1f)) {
    ToolLabel("ROBOT LINK")
    Text(if(st?.serialOk==true) "Connected" else "No data",color=if(st?.serialOk==true) ToolsColors.Green else ToolsColors.Amber,fontSize=28.sp,modifier=Modifier.padding(top=8.dp))
    Text(if(st?.serialOk==true) "${"%.0f".format(st.rates.values.sum())} messages / sec" else data.link,color=ToolsColors.Muted,fontSize=17.sp)
   }
  }
  ToolCard(Modifier.fillMaxWidth()) {
   ToolLabel("OPERATION")
   ToolValue("UV lamps",when(st?.lamp) {is LampState.On->"On";is LampState.Countdown->"Countdown";is LampState.PersonWait->"Paused · movement";else->"Off"})
   ToolValue("Routine",if(st==null) "Unavailable" else st.taskLine ?: "No routine running")
   st?.lastOffReason?.takeUnless {it==Fault.ESTOP.text}?.let {ToolValue("Last UV stop",it)}
   ToolValue("Charging",st?.let {it.charge+(it.chargeReason ?: it.chargeLastResult)?.let {r->" · $r"}.orEmpty()} ?: "Unavailable")
  }
  ToolCard(Modifier.fillMaxWidth()) {
   ToolLabel("CONFIGURATION")
   ToolValue("Auto-charge",st?.let {(if(it.chargeUnlocked) "Unlocked" else "Locked")+" · threshold ${it.lowBattery ?: "—"}%"} ?: "Unavailable")
   ToolValue("Routines",st?.let {(if(it.tasksUnlocked) "Unlocked" else "Locked")+if(it.phoneAwayCarriesOn) " · continue without phone" else " · stop if phone disconnects"} ?: "Unavailable")
  }
 }
}

@Composable private fun ConnectionsPanel(data:ToolsData,actions:ToolsActions,onWifi:()->Unit) {
 var forget by remember {mutableStateOf(false)}
 var manage by remember {mutableStateOf(false)}
 var requesting by remember {mutableStateOf(false)}
 LaunchedEffect(requesting) {if(requesting) {delay(5000);requesting=false}}
 ToolScroll {
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(40.dp)) {
   Column(Modifier.weight(1f)) {
    Text("Phone",color=Color.White,fontSize=26.sp,fontWeight=FontWeight.Medium)
    Text(if(data.state?.controller==Agent.LOCAL_CONTROLLER) "Routine controlled by this robot" else if(data.state?.controller!=null) "Connected" else "No phone connected",color=ToolsColors.Muted,fontSize=19.sp,modifier=Modifier.padding(top=8.dp))
    data.code?.let {Text("PAIRING CODE",color=ToolsColors.Muted,fontSize=12.sp,letterSpacing=1.5.sp,modifier=Modifier.padding(top=18.dp));Text(it.chunked(3).joinToString(" "),color=ToolsColors.Accent,fontSize=38.sp,fontFamily=FontFamily.Monospace)}
   }
   Button(onClick={requesting=true;actions.pair()},enabled=!requesting,shape=RoundedCornerShape(12.dp),modifier=Modifier.align(Alignment.Top).heightIn(min=52.dp),colors=ButtonDefaults.buttonColors(containerColor=ToolsColors.Accent,contentColor=SignColors.Ink)) {
    Text(if(requesting && data.code==null) "Getting code…" else if(data.code!=null) "Refresh code" else "Connect a phone",fontSize=18.sp)
   }
  }
  HorizontalDivider(Modifier.padding(vertical=8.dp),color=ToolsColors.Line)
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
   Column(Modifier.weight(1f)) {
    Text("Wi-Fi",color=Color.White,fontSize=26.sp,fontWeight=FontWeight.Medium)
    WifiConnectionSummary(data.wifi,showLabel=false)
    data.state?.headWifi?.takeIf {data.wifi.connected && it.rssi!=null}?.let {
     Text(it.shown(data.state.headWifiWeak),color=ToolsColors.Muted,fontSize=16.sp,modifier=Modifier.padding(top=4.dp))
    }
   }
   TextButton(onClick=onWifi,modifier=Modifier.heightIn(min=52.dp)){Text("Manage Wi-Fi  ›",color=ToolsColors.Accent,fontSize=18.sp)}
  }
  HorizontalDivider(Modifier.padding(top=12.dp),color=ToolsColors.Line)
  TextButton(onClick={manage=!manage}) {Text(if(manage) "Hide paired phone details  −" else "Manage paired phones  +",color=ToolsColors.Muted,fontSize=16.sp)}
  if(manage) {
   ToolValue("Pairing",data.pairing.ifBlank {"Unavailable"})
   TextButton(onClick={forget=true}) {Text("Forget paired phones",color=ToolsColors.Red,fontSize=17.sp)}
  }
 }
 if(forget) AlertDialog(onDismissRequest={forget=false},title={Text("Forget paired phones?")},text={Text("Paired phones will need to pair again before reconnecting.")},
  confirmButton={TextButton(onClick={forget=false;actions.forget()}) {Text("Forget phones",color=ToolsColors.Red)}},dismissButton={TextButton(onClick={forget=false}){Text("Cancel")}})
}

@Composable private fun TestsPanel(data:ToolsData,actions:ToolsActions) {
 val st=data.state
 var pending by remember {mutableStateOf<Boolean?>(null)};var feedback by remember {mutableStateOf<String?>(null)}
 var confirmUv by remember {mutableStateOf(false)}
 var hardwareFeedback by remember {mutableStateOf<String?>(null)}
 var uvRequested by remember {mutableStateOf(false)}
 LaunchedEffect(uvRequested) {
  if(uvRequested) {
   hardwareFeedback="UV test requested…"
   delay(4500)
   hardwareFeedback="UV test did not start. "+(data.state?.faults?.takeIf {it.isNotEmpty()}?.joinToString(" · ",transform=::faultText) ?: "Check the robot status.")
   uvRequested=false
  }
 }
 val sensorOn=st?.sensorMode==SensorTracker.Mode.ON || st?.sensorMode==SensorTracker.Mode.ARMING
 LaunchedEffect(pending,st?.sensorMode) {
  val target=pending ?: return@LaunchedEffect
  if((target && st?.sensorMode==SensorTracker.Mode.ON) || (!target && st?.sensorMode==SensorTracker.Mode.OFF)) {pending=null;feedback=null}
  else {delay(4500);pending=null;feedback="No confirmation from the sensor. Check the robot link."}
 }
 ToolScroll {
  Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(40.dp)) {
  ToolCard(Modifier.weight(1f)) {
   Row(verticalAlignment=Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
     ToolLabel("MOVEMENT SENSOR")
     Text(when(st?.sensorMode) {SensorTracker.Mode.ON->if(st.person) "Movement detected" else "Monitoring";SensorTracker.Mode.ARMING->"Starting…";SensorTracker.Mode.NO_ANSWER->"Not responding";null->"Unavailable";else->"Off"},color=if(st?.person==true) ToolsColors.Amber else Color.White,fontSize=23.sp,modifier=Modifier.padding(top=8.dp))
    }
    Switch(checked=sensorOn,colors=SwitchDefaults.colors(checkedThumbColor=SignColors.Ink,checkedTrackColor=ToolsColors.Accent,uncheckedThumbColor=ToolsColors.Muted,uncheckedTrackColor=ToolsColors.Background,uncheckedBorderColor=ToolsColors.Muted),onCheckedChange={pending=it;feedback=null;actions.sensor(it)},enabled=pending==null && st?.serialOk==true)
   }
   Text(if(pending!=null) "Waiting for robot confirmation…" else if(st?.person==true) "Active sensors are highlighted below" else st?.lastMovementAgoMs?.let {"Last movement ${it/1000} seconds ago"} ?: "No movement recorded",color=ToolsColors.Muted,fontSize=16.sp,modifier=Modifier.padding(top=6.dp))
   Spacer(Modifier.height(12.dp))
   Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
    for(bits in listOf(1,2,4,8).chunked(2)) Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
     for(bit in bits) {
      val active=st!=null && st.sensorMask and bit!=0
      Row(Modifier.weight(1f).background(if(active) Color(0xFF66502D) else Color.Transparent,RoundedCornerShape(10.dp)).padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
       Column {
        Text(Tuning().domeNames[bit] ?: "$bit",color=Color.White,fontSize=17.sp,fontWeight=FontWeight.Medium)
        Text(if(active) "Active" else st?.bitAgoMs?.get(bit)?.let {"${it/1000}s ago"} ?: "No activity",color=if(active) ToolsColors.Amber else ToolsColors.Muted,fontSize=15.sp,modifier=Modifier.padding(top=4.dp))
       }
      }
     }
    }
   }
   feedback?.let {Text(it,color=ToolsColors.Amber,fontSize=16.sp,modifier=Modifier.padding(top=12.dp))}
  }
  ToolCard(Modifier.weight(1f)) {
   ToolLabel("HARDWARE TESTS")
   hardwareFeedback?.let {Text(it,color=ToolsColors.Accent,fontSize=16.sp,modifier=Modifier.padding(top=8.dp))}
   Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {Text("Robot speech",color=Color.White,fontSize=20.sp);Text(data.voice,color=ToolsColors.Muted,fontSize=16.sp)}
    OutlinedButton(onClick={actions.speak();hardwareFeedback="Speech test sent."},modifier=Modifier.heightIn(min=48.dp)) {Text("Test speech",color=ToolsColors.Accent,fontSize=17.sp)}
   }
   HorizontalDivider(Modifier.padding(vertical=8.dp),color=ToolsColors.Line)
   Row(verticalAlignment=Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {Text("UV lamps",color=Color.White,fontSize=20.sp);Text("10-second test · 15-second warning",color=ToolsColors.Muted,fontSize=16.sp)}
    OutlinedButton(onClick={confirmUv=true},enabled=st!=null && !uvRequested,modifier=Modifier.heightIn(min=48.dp)){Text(if(uvRequested) "Requesting…" else "Test UV",color=if(st!=null) ToolsColors.Amber else ToolsColors.Muted,fontSize=17.sp)}
   }
  }
 }
  }
 if(confirmUv) AlertDialog(onDismissRequest={confirmUv=false},title={Text("Start a UV lamp test?")},text={Text("UV will run for 10 seconds after the 15-second warning. Clear the room before starting.")},
  confirmButton={TextButton(onClick={confirmUv=false;uvRequested=true;actions.uv()}){Text("Start warning countdown",color=ToolsColors.Amber)}},dismissButton={TextButton(onClick={confirmUv=false}){Text("Cancel")}})
}

@Composable private fun LiveActivityPanel(st:AgentState?) {val lines by AgentHub.log.collectAsStateWithLifecycle();ActivityPanel(st,lines)}
internal fun filteredLog(lines:List<LogLine>,filter:Int)=lines.asReversed().filter {filter==0 || (filter==2)==it.out}
@Composable internal fun ActivityPanel(st:AgentState?,lines:List<LogLine>) {
 var filter by rememberSaveable {mutableIntStateOf(0)}
 var frozen by remember {mutableStateOf<List<LogLine>?>(null)}
 var expanded by remember {mutableStateOf<LogLine?>(null)}
 var traffic by remember {mutableStateOf(false)}
 val source=frozen ?: lines
 val shown=remember(source,filter){filteredLog(source,filter)}
 val format=remember {SimpleDateFormat("HH:mm:ss",Locale.US)}
 val bootWall=remember {System.currentTimeMillis()-android.os.SystemClock.elapsedRealtime()}
 Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
  listOf("All","Received","Sent").forEachIndexed {i,label->FilterChip(selected=filter==i,onClick={filter=i},colors=FilterChipDefaults.filterChipColors(selectedContainerColor=ToolsColors.Panel,selectedLabelColor=ToolsColors.Accent,labelColor=ToolsColors.Muted),label={Text(label,fontSize=16.sp)})}
  Spacer(Modifier.weight(1f))
  TextButton(onClick={traffic=!traffic},modifier=Modifier.heightIn(min=48.dp)){Text(if(traffic) "Hide traffic" else "Traffic details",color=ToolsColors.Accent,fontSize=15.sp)}
  OutlinedButton(onClick={frozen=if(frozen==null) lines.toList() else null},modifier=Modifier.heightIn(min=48.dp)){Text(if(frozen==null) "Pause log" else "Resume live",color=ToolsColors.Accent,fontSize=16.sp)}
 }
 Text(st?.let {"${it.framesGood} good frames   ·   ${it.framesBad} bad   ·   ${it.junkBytes} junk bytes"} ?: "Waiting for robot data",color=ToolsColors.Muted,fontSize=15.sp,modifier=Modifier.padding(vertical=10.dp))
 if(traffic) Text(st?.rates?.entries?.sortedByDescending {it.value}?.takeIf {it.isNotEmpty()}?.joinToString("   ") {"${it.key}: ${"%.1f".format(it.value)}/s"} ?: "No traffic measurements yet",color=ToolsColors.Muted,fontSize=15.sp,modifier=Modifier.fillMaxWidth().heightIn(max=100.dp).verticalScroll(rememberScrollState()).padding(bottom=10.dp))
 if(frozen!=null) Text("PAUSED · incoming events are still recorded",color=ToolsColors.Amber,fontSize=14.sp,modifier=Modifier.padding(bottom=8.dp))
 if(shown.isEmpty()) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
  Column(horizontalAlignment=Alignment.CenterHorizontally) {Text(when(filter){1->"No received events";2->"No sent events";else->"No events yet"},color=Color.White,fontSize=24.sp);Text("New robot activity will appear here.",color=ToolsColors.Muted,fontSize=17.sp,modifier=Modifier.padding(top=10.dp))}
 } else LazyColumn(Modifier.fillMaxSize().padding(horizontal=14.dp)) {
  item {Text("${if(frozen==null) "LIVE" else "PAUSED"} · newest first · tap an event to expand",color=ToolsColors.Muted,fontSize=13.sp,modifier=Modifier.padding(vertical=14.dp))}
  items(shown) {line->
   Column(Modifier.fillMaxWidth().clickable {expanded=if(expanded==line)null else line}.padding(vertical=12.dp)) {
    Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
     Text(format.format(Date(bootWall+line.at)),color=ToolsColors.Muted,fontSize=14.sp,fontFamily=FontFamily.Monospace)
     Text(if(line.out) "SENT" else "RECEIVED",color=if(line.out) ToolsColors.Accent else ToolsColors.Muted,fontSize=12.sp)
    }
    Text(line.text,color=Color.White,fontSize=16.sp,fontFamily=FontFamily.Monospace,maxLines=if(expanded==line) Int.MAX_VALUE else 2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,modifier=Modifier.padding(top=6.dp))
   }
   HorizontalDivider(color=ToolsColors.Line)
  }
 }
}
