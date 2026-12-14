package com.expiation.robotagent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import app.cash.paparazzi.*
import com.android.resources.*
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test
class QuickMenuShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 private fun shot(id:String,body:@Composable ()->Unit) {paparazzi.snapshot(id) {MaterialTheme(colorScheme=darkColorScheme(primary=SignColors.CalmGreen,onPrimary=SignColors.Ink)){body()}}}
 @Composable private fun tools(body:@Composable ()->Unit) {Column(Modifier.fillMaxSize()){RobotStatusHeader(Samples.ready,{},{});Box(Modifier.weight(1f)){RobotToolsViewport{body()}}}}
 @Test fun targetedViews() {
  for((id,state) in listOf("R20" to Samples.ready,"R21" to Samples.ready.copy(battery=19,charging=false),"R22" to Samples.ready.copy(serialOk=false,faults=listOf("SERIAL_DOWN","NO_CORE_DATA")))) shot(id) {
   Box {Signboard(state);RobotMenuLayer(state,Signage.of(state),onEngineering={},onExit={},onDismiss={})}
  }
  shot("R58"){Signboard(Samples.all.toMap()[Page.UV_ON]!!.copy(estop=true))}
  shot("R59"){tools {QuickActionContent(MenuAction.MAPS,maps=MapChoices(listOf(RobotMapChoice("ward-a","Ward A"),RobotMapChoice("ward-b","Ward B")),"ward-a"),selected="ward-b")}}
  shot("R60"){tools {QuickActionContent(MenuAction.ROUTINES,routines=RoutineChoices(listOf(DisinfectionTask("ward","Ward A — evening",listOf(TaskStop("Bed 1",2),TaskStop("Bed 2",2))))),selected="ward")}}
  // Two lists: saved on this robot, and on the connected phone.
  shot("R64"){tools {QuickActionContent(MenuAction.ROUTINES,routines=RoutineChoices(listOf(DisinfectionTask("ward","Ward A — evening",listOf(TaskStop("Bed 1",2),TaskStop("Bed 2",2)))),
   listOf(PhoneRoutineChoice("t:1","On Pixel 8",listOf(DisinfectionTask("icu","ICU — morning",listOf(TaskStop("Bed 3",5)),rounds=2),DisinfectionTask("test","Route test",listOf(TaskStop("Bed 1",1)),lampsOff=true))))),
   selected=RoutineChoices.choiceOf("t:1","icu"))}}
  shot("R61"){tools {QuickActionContent(MenuAction.ROUTINES,routines=RoutineChoices(emptyList()))}}
  shot("R62"){tools {QuickActionContent(MenuAction.MAPS,notice="Waiting for the navigation connection. Try again shortly.")}}
  shot("R63"){tools {QuickActionContent(MenuAction.CHARGER,notice="Return to charger is not enabled on this robot.")}}
 }
}
