package com.expiation.robotagent

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test

abstract class UiRevisionShots(density: Density, dpi: Int) {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(
  screenWidth=1024,screenHeight=600,xdpi=dpi,ydpi=dpi,density=density,
  orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 private fun capture(id:String,state:AgentState?,body:@Composable ()->Unit={Signboard(state)}) {
  AgentHub.state.value=state
  paparazzi.snapshot(id) { MaterialTheme(colorScheme=darkColorScheme(primary=SignColors.CalmGreen,onPrimary=SignColors.Ink,surface=SignColors.Ink,onSurface=SignColors.White)) {body()} }
 }
 @Test fun revisedScreens() {
  val ready=Samples.ready
  val samples=Samples.all.toMap()
  capture("R01",null)
  capture("R02",ready)
  capture("R03",samples[Page.COUNTDOWN])
  capture("R04",samples[Page.UV_ON])
  capture("R04_LAST_SECONDS",samples[Page.UV_ON]!!.copy(lampLeftMs=12000))
  capture("R05",samples[Page.PAUSED])
  capture("R06",ready.copy(lamp=LampState.Countdown(0,180000,resume=true),countdownLeftMs=10000,lampLeftMs=180000,charging=false))
  val stopped=samples[Page.ESTOP]!!
  capture("R11",stopped)
  capture("R12",samples[Page.RUN_DONE])
  capture("R16",samples[Page.NOT_READY])
  capture("ESTOP_STATUS",stopped) {
   Column(Modifier.fillMaxSize()) { RobotStatusHeader(stopped,{},{})
    Box(Modifier.weight(1f)) { Screen({},{},{}) }
   }
  }
  capture("ESTOP_WIFI",stopped) {
   Column(Modifier.fillMaxSize()) { RobotStatusHeader(stopped,{},{})
    Box(Modifier.weight(1f)) { WifiFrame { WifiNetworkContent() } }
   }
  }
 }
}
class UiRevisionShotsMdpi:UiRevisionShots(Density.MEDIUM,160)
class UiRevisionShotsHdpi:UiRevisionShots(Density.HIGH,240)
