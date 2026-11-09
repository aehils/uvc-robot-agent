package com.expiation.robotagent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.cash.paparazzi.*
import com.android.resources.*
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test
class SettingsShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 private val ready=Samples.ready
 private val logs=listOf(LogLine(1000,false,"core_data{0 0 1 87 2}","core_data"),LogLine(2000,true,"Lamps OFF requested","sent"),LogLine(3000,false,"base_data:{ D0 02 05 00 }","base_data"))
 private fun capture(id:String,state:AgentState?=ready,body:@Composable ()->Unit={Signboard(state)}) {
  paparazzi.snapshot(id) {MaterialTheme(colorScheme=darkColorScheme(primary=SignColors.CalmGreen,onPrimary=SignColors.Ink,surface=SignColors.Ink,background=SignColors.Calm,onSurface=SignColors.White)){body()}}
 }
 @Composable private fun Tools(state:AgentState?,content:@Composable ()->Unit) {
  Column(Modifier.fillMaxSize()){RobotStatusHeader(state,{},{});Box(Modifier.weight(1f)){RobotToolsViewport{content()}}}
 }
 private fun settings(id:String,page:ToolsPage=ToolsPage.OVERVIEW,state:AgentState=ready,code:String?=null,lines:List<LogLine> = logs) {
  capture(id,state){Tools(state){RobotSettings(ToolsData(state,"open: ok","Serial port connected","Ready","1 paired phone",code,lines),ToolsActions(),{},{},page)}}
 }
 private fun wifi(id:String,state:WifiSetup.State=WifiSetup.State.Idle,canRead:Boolean=true,networks:List<String> = listOf("Robot network","Staff Wi-Fi"),ssid:String="Robot network",password:String="",error:String?=null) {
  capture(id){Tools(ready){WifiFrame(){WifiNetworkContent(state,networks,canRead,ssid=ssid,password=password,error=error)}}}
 }
 @Test fun requestedScreens() {
  settings("R23")
  settings("R24",ToolsPage.LOG)
  settings("R25",ToolsPage.TESTS,ready.copy(lampsUnlocked=true,faults=emptyList(),sensorMode=SensorTracker.Mode.ON))
  settings("R26",ToolsPage.CONNECTIONS,code="482913")
  wifi("R31",canRead=false,networks=emptyList(),ssid="")
  wifi("R32")
  wifi("R33",WifiSetup.State.HeadJoining("Robot network",0))
  val head=WifiSetup.Head(true,"Joined","Robot network","192.168.50.10")
  wifi("R34",WifiSetup.State.NavJoining("Robot network",0,head))
  wifi("R35",WifiSetup.State.Checking("Robot network",0,head,0))
  val report=WifiSetup.Report("Robot network",head,true,"Joined","Robot network","192.168.50.11",true)
  wifi("R36",WifiSetup.State.Done(report))
  wifi("R37",WifiSetup.State.Done(report.copy(head=WifiSetup.Head(false,"Did not join within 30 seconds. Check the password."),navOk=null,navDetail="Not sent: the display did not join",sameNetwork=null,navSsid=null,navIp=null)))
  wifi("R38",WifiSetup.State.Done(report.copy(navOk=false,navDetail="The navigation computer could not join. Check the password.",sameNetwork=null,navSsid=null,navIp=null)))
  wifi("R39",WifiSetup.State.Done(report.copy(navSsid="Other network",navIp="192.168.60.11",sameNetwork=false,note="The two computers are on different networks.")))
  wifi("R40",error="The password must be 8 to 63 characters.")
  wifi("R41",networks=emptyList(),ssid="")
  settings("R46",state=ready.copy(serialOk=false,faults=listOf("SERIAL_DOWN","NO_CORE_DATA")))
  settings("R47",ToolsPage.LOG,lines=emptyList())
  wifi("R49",password="example-only")
  settings("R50",ToolsPage.TESTS,ready.copy(lampsUnlocked=true,sensorMode=SensorTracker.Mode.ON,sensorMask=4,person=true,bitAgoMs=mapOf(4 to 0L)))
  settings("R52",state=ready.copy(estop=true))
  capture("R53",ready.copy(estop=true)){Tools(ready.copy(estop=true)){WifiFrame(){WifiNetworkContent(networks=listOf("Robot network","Staff Wi-Fi"),ssid="Robot network")}}}
  settings("R55",ToolsPage.CONNECTIONS)
  settings("R56",ToolsPage.TESTS)
  settings("R57",ToolsPage.DIAGNOSTICS)

 }
}
