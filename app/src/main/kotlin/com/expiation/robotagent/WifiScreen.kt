package com.expiation.robotagent

import android.Manifest
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import android.os.SystemClock
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.expiation.robotagent.core.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/** The whole display step, Android's prompt included: past this it reports, never just spins. */
internal const val HEAD_STEP_MS=40_000L

/** Android's network-saving activity may never return on some head units. */
internal suspend fun awaitWifiPrompt(result:CompletableDeferred<Boolean>,timeoutMs:Long=HEAD_STEP_MS):Boolean? =
 withTimeoutOrNull(timeoutMs) {result.await()}

@Composable
fun WifiSetupScreen(onDone:()->Unit) {
 // Leaving after navigation has started does not cancel or claim to undo the connection attempt.
 fun leave() {AgentHub.wifiReset();onDone()}
 BackHandler {leave()}
 // A finished report is from an earlier attempt: opening the screen starts from the live picture,
 // not an old "Connection incomplete" (menu shortcuts leave without passing through leave()).
 LaunchedEffect(Unit) {if(AgentHub.wifi.value is WifiSetup.State.Done) AgentHub.wifiReset()}
 WifiFrame(onBack={leave()}) {WifiPick()}
}

@Composable internal fun WifiFrame(onBack:()->Unit={},content:@Composable ()->Unit) {
 Column(Modifier.fillMaxSize().background(ToolsColors.Background).imePadding().padding(horizontal=40.dp,vertical=12.dp)) {
  SettingsHeading("Wi-Fi","Connections",onBack)
  Spacer(Modifier.height(24.dp));Box(Modifier.weight(1f)){content()}
 }
}

@Composable
private fun WifiPick() {
    val ctx = LocalContext.current
    val head = remember { WifiHead(ctx) }
    val st by AgentHub.wifi.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var networks by remember { mutableStateOf(emptyList<String>()) }
    var scanning by remember { mutableStateOf(false) }
    var canRead by remember { mutableStateOf(head.canReadNames()) }
    var ssid by remember { mutableStateOf("") }
    var pwd by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    val keyboard=androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var ask by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val askLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        ask?.complete(r.resultCode == Activity.RESULT_OK)
    }
    fun rescan() = scope.launch {
        scanning=true
        try { networks = withContext(Dispatchers.IO) { head.scan() } }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { error="Could not list nearby networks. Try Refresh or enter a network name." }
        finally { scanning=false }
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> canRead = ok; rescan() }
    LaunchedEffect(Unit) { rescan() }
    // Leaving mid-attempt (Back, Home, a warning taking the screen) ends it now, not after the agent's timeout.
    DisposableEffect(Unit) { onDispose { if(submitting) AgentHub.wifiHeadDone(WifiSetup.Head(false,"Wi-Fi setup was interrupted. Try again.")) } }
    val busy = st is WifiSetup.State.HeadJoining || st is WifiSetup.State.NavJoining || st is WifiSetup.State.Checking

    fun join() {
        if(submitting || busy) return
        val name = ssid.trim()
        val pw = pwd
        error = WifiJoin.problem(name, pw)
        if (error != null) return
        pwd = ""
        keyboard?.hide()
        submitting=true
        scope.launch {
          var began=false
          try {
            error = withContext(Dispatchers.IO) { AgentHub.wifiBegin(name, pw) }
            if (error != null) return@launch
            began=true
            val deadline=SystemClock.elapsedRealtime()+HEAD_STEP_MS
            fun left()=(deadline-SystemClock.elapsedRealtime()).coerceAtLeast(0)
            val (cur, ip) = head.current()
            val r = when {
                !head.wifiOn -> WifiSetup.Head(false, "Wi-Fi is off on the head unit")
                cur == name && ip != null -> WifiSetup.Head(true, "Already connected", name, ip)
                else -> {
                    val id = withContext(Dispatchers.IO) { head.addLegacy(name, pw) }
                    if (id != -1) withContext(Dispatchers.IO) { head.waitFor(name, id, left()) }
                    else {
                        val i = head.askIntent(name, pw)
                        if (!head.canAsk(i)) WifiSetup.Head(false, "Android on this robot won't let the app add networks.")
                        else {
                            val d = CompletableDeferred<Boolean>().also { ask = it }
                            askLauncher.launch(i)
                            val accepted=awaitWifiPrompt(d,left())
                            val current=head.connection()
                            when {
                                current.connected && current.ssid==name -> WifiSetup.Head(true,"Connected",name,current.ip)
                                accepted==true -> withContext(Dispatchers.IO) { head.waitFor(name, null, left()) }
                                accepted==null -> WifiSetup.Head(false,"Android didn't finish adding the network. Try again.")
                                else -> WifiSetup.Head(false,"The network wasn't saved. Try again and tap Save.")
                            }
                        }
                    }
                }
            }
            AgentHub.wifiHeadDone(if(r.ok) r.copy(prefixLength=head.prefixLength(r.ip)) else r)
          } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
          catch(_:Exception) {
            if(began) AgentHub.wifiHeadDone(WifiSetup.Head(false,"Android could not finish Wi-Fi setup. Try again."))
            else error="Could not start Wi-Fi setup. Try again."
          } finally {submitting=false;ask=null}
        }
    }
    WifiNetworkContent(if(submitting && st==WifiSetup.State.Idle) WifiSetup.State.HeadJoining(ssid,0) else st,networks,canRead,scanning,ssid,pwd,error,
        onSsid={ssid=it.take(32);error=null},onPassword={pwd=it.take(63);error=null},
        onRefresh={rescan()},onPermission={permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)},
        onJoin={join()},onReset={AgentHub.wifiReset();error=null})
}

@Composable internal fun WifiNetworkContent(st:WifiSetup.State=WifiSetup.State.Idle,networks:List<String> = emptyList(),canRead:Boolean=true,scanning:Boolean=false,
 ssid:String="",password:String="",error:String?=null,onSsid:(String)->Unit={},onPassword:(String)->Unit={},onRefresh:()->Unit={},onPermission:()->Unit={},onJoin:()->Unit={},onReset:()->Unit={}) {
 if(st!=WifiSetup.State.Idle) {WifiConnectionProgress(st,onReset);return}
 var showPassword by remember {mutableStateOf(false)}
 val fields=OutlinedTextFieldDefaults.colors(focusedBorderColor=ToolsColors.Accent,unfocusedBorderColor=ToolsColors.Muted,
  errorBorderColor=ToolsColors.Amber,focusedLabelColor=ToolsColors.Accent,unfocusedLabelColor=ToolsColors.Muted,
  errorLabelColor=ToolsColors.Amber,cursorColor=ToolsColors.Accent,focusedTextColor=Color.White,unfocusedTextColor=Color.White)
 Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.spacedBy(20.dp)) {
  Column(Modifier.width(342.dp).fillMaxHeight().padding(end=24.dp)) {
   Row(verticalAlignment=Alignment.CenterVertically) {
    Text("Networks",color=Color.White,fontSize=20.sp,modifier=Modifier.weight(1f))
    TextButton(onClick=onRefresh,enabled=!scanning && canRead) {Text("Refresh",color=ToolsColors.Accent,fontSize=15.sp)}
   }
   if(!canRead) {
    Text("Allow access to list nearby networks, or enter a name on the right.",color=ToolsColors.Muted,fontSize=17.sp,lineHeight=24.sp,modifier=Modifier.padding(vertical=14.dp))
    OutlinedButton(onClick=onPermission,modifier=Modifier.heightIn(min=48.dp)){Text("Allow network listing",color=ToolsColors.Accent)}
   } else if(scanning) Text("Looking for networks…",color=ToolsColors.Muted,fontSize=17.sp,modifier=Modifier.padding(vertical=20.dp))
   else if(networks.isEmpty()) Text("No networks found. Refresh or enter a network name.",color=ToolsColors.Muted,fontSize=17.sp,lineHeight=25.sp,modifier=Modifier.padding(vertical=20.dp))
   val live=LocalWifiConnection.current
   LazyColumn(Modifier.weight(1f)) {
    items(networks.distinct()) {name->
     Row(Modifier.fillMaxWidth().heightIn(min=62.dp).selectable(selected=name==ssid,role=Role.RadioButton,onClick={onSsid(name)}),verticalAlignment=Alignment.CenterVertically) {
      RadioButton(selected=name==ssid,onClick=null,colors=RadioButtonDefaults.colors(selectedColor=ToolsColors.Accent,unselectedColor=ToolsColors.Muted))
      Text(name,color=Color.White,fontSize=18.sp,modifier=Modifier.weight(1f).padding(start=12.dp))
      if(live.connected && live.ssid==name) Text("Connected",color=ToolsColors.Green,fontSize=15.sp)
     }
    }
   }
   TextButton(onClick={onSsid("")},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("Other network",color=ToolsColors.Accent,fontSize=17.sp)}
  }
  Box(Modifier.fillMaxHeight().width(1.dp).background(ToolsColors.Line))
  Column(Modifier.weight(1f).fillMaxHeight().padding(start=16.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(14.dp)) {
   Text(if(ssid.isBlank()) "Join a network" else ssid,color=Color.White,fontSize=30.sp,fontWeight=FontWeight.Medium)
   Text("Connect both parts of your robot to Wi-Fi.",color=ToolsColors.Muted,fontSize=17.sp,lineHeight=24.sp)
   OutlinedTextField(colors=fields,value=ssid,onValueChange=onSsid,label={Text("Network name")},singleLine=true,modifier=Modifier.fillMaxWidth())
   OutlinedTextField(colors=fields,value=password,onValueChange=onPassword,label={Text("Password")},singleLine=true,
    visualTransformation=if(showPassword) VisualTransformation.None else PasswordVisualTransformation(),
    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),isError=error!=null,
    trailingIcon={TextButton(onClick={showPassword=!showPassword}){Text(if(showPassword) "Hide" else "Show",color=ToolsColors.Accent)}},modifier=Modifier.fillMaxWidth())
   error?.let {Text(it,color=ToolsColors.Amber,fontSize=17.sp,lineHeight=23.sp)}
   Button(onClick=onJoin,enabled=ssid.isNotBlank(),shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth().heightIn(min=54.dp),
    colors=ButtonDefaults.buttonColors(containerColor=ToolsColors.Accent,contentColor=SignColors.Ink)){Text("Connect",fontSize=19.sp,fontWeight=FontWeight.SemiBold)}
  }
 }
}

internal data class WifiOutcome(val title:String,val detail:String,val good:Boolean=false,val warning:Boolean=false)
internal fun wifiOutcome(st:WifiSetup.State):WifiOutcome=when(st) {
 is WifiSetup.State.HeadJoining->WifiOutcome("Connecting display","If Android asks to save the network, tap Save.")
 is WifiSetup.State.NavJoining->WifiOutcome("Connecting navigation","The display is connected. Joining the navigation computer next.")
 is WifiSetup.State.Checking->WifiOutcome("Checking the connection","Verifying that both computers are on the same network.")
 is WifiSetup.State.Done->when {
  !st.report.head.ok->WifiOutcome("Display could not connect",st.report.head.detail,warning=true)
  st.report.navOk!=true->WifiOutcome("Navigation could not connect",st.report.navDetail,warning=true)
  st.report.sameNetwork==false->WifiOutcome("Different networks",st.report.note ?: "Both computers must join the same network.",warning=true)
  st.report.sameNetwork==null || st.report.note!=null->WifiOutcome("Connection needs checking",st.report.note ?: "The network could not be verified.",warning=true)
  else->WifiOutcome("Robot connected","Both computers are on the same Wi-Fi network.",good=true)
 }
 else->WifiOutcome("Choose a network","")
}

@Composable internal fun WifiConnectionProgress(st:WifiSetup.State,onReset:()->Unit={}) {
 val outcome=wifiOutcome(st);val report=(st as? WifiSetup.State.Done)?.report
 val head=when(st) {is WifiSetup.State.NavJoining->st.head;is WifiSetup.State.Checking->st.head;is WifiSetup.State.Done->st.report.head;else->null}
 val network=when(st) {is WifiSetup.State.HeadJoining->st.ssid;is WifiSetup.State.NavJoining->st.ssid;is WifiSetup.State.Checking->st.ssid;is WifiSetup.State.Done->st.report.ssid;else->""}
 val color=if(outcome.good) ToolsColors.Green else if(outcome.warning) ToolsColors.Amber else ToolsColors.Accent
 var details by remember {mutableStateOf(false)}
 Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=20.dp),verticalArrangement=Arrangement.spacedBy(22.dp)) {
  Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(60.dp),verticalAlignment=Alignment.CenterVertically) {
   Column(Modifier.weight(1f)) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
     if(report==null) CircularProgressIndicator(Modifier.size(26.dp),color=color,strokeWidth=2.dp)
     Text(if(outcome.good) "Connected" else if(outcome.warning) "Connection incomplete" else "Connecting…",color=color,fontSize=32.sp,fontWeight=FontWeight.Medium)
    }
    Text(network,color=Color.White,fontSize=24.sp,modifier=Modifier.padding(top=18.dp))
    Text(outcome.detail,color=ToolsColors.Muted,fontSize=18.sp,lineHeight=28.sp,modifier=Modifier.padding(top=12.dp))
   }
   Column(Modifier.width(330.dp),verticalArrangement=Arrangement.spacedBy(22.dp)) {
    ConnectionStep("Display",if(head==null) "Connecting" else if(head.ok) "Connected" else "Not connected",head?.ok,st is WifiSetup.State.HeadJoining)
    ConnectionStep("Navigation",when {st is WifiSetup.State.HeadJoining->"Waiting for display";st is WifiSetup.State.NavJoining->"Connecting";st is WifiSetup.State.Checking || report?.navOk==true->"Connected";report?.navOk==false->"Not connected";else->"Not attempted"},if(st is WifiSetup.State.Checking) true else report?.navOk,st is WifiSetup.State.NavJoining)
    ConnectionStep("Network check",when {st is WifiSetup.State.Checking->"Checking";report?.sameNetwork==true->"Verified";report?.sameNetwork==false->"Different networks";report!=null->"Not verified";else->"Waiting"},report?.sameNetwork,st is WifiSetup.State.Checking)
   }
  }
  HorizontalDivider(color=ToolsColors.Line)
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
   TextButton(onClick={details=!details}) {Text(if(details) "Hide connection details  −" else "Connection details  +",color=ToolsColors.Muted,fontSize=16.sp)}
   Spacer(Modifier.weight(1f))
   if(report!=null) Button(onClick=onReset,shape=RoundedCornerShape(12.dp),modifier=Modifier.heightIn(min=52.dp),colors=ButtonDefaults.buttonColors(containerColor=ToolsColors.Accent,contentColor=SignColors.Ink)) {
    Text(if(outcome.good) "Change network" else "Try again",fontSize=18.sp)
   }
  }
  if(details) {
   ToolValue("Display",listOfNotNull(head?.detail,head?.ssid,head?.ip).joinToString(" · ").ifBlank {"Connecting"})
   ToolValue("Navigation",listOfNotNull(report?.navDetail,report?.navSsid,report?.navIp).joinToString(" · ").ifBlank {"Waiting for connection result"})
   report?.note?.let {Text(it,color=ToolsColors.Amber,fontSize=17.sp)}
  }
 }
}

@Composable private fun ConnectionStep(name:String,status:String,ok:Boolean?,active:Boolean) {
 Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
  Box(Modifier.size(30.dp).background(when {ok==true->ToolsColors.Green.copy(alpha=.12f);ok==false->ToolsColors.Amber.copy(alpha=.12f);else->ToolsColors.Line.copy(alpha=.5f)},RoundedCornerShape(15.dp)),contentAlignment=Alignment.Center) {
   Text(when {ok==true->"✓";ok==false->"!";active->"•";else->"–"},color=when(ok){true->ToolsColors.Green;false->ToolsColors.Amber;null->ToolsColors.Muted},fontSize=18.sp)
  }
  Column {Text(name,color=Color.White,fontSize=19.sp);Text(status,color=if(ok==false) ToolsColors.Amber else ToolsColors.Muted,fontSize=16.sp,modifier=Modifier.padding(top=4.dp))}
 }
}
