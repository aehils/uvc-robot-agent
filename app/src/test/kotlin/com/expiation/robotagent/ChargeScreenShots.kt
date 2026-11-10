package com.expiation.robotagent

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.platform.ComposeView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test

class ChargeScreenShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,
  xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 private val low=Samples.ready.copy(battery=19,charging=false,charge="going",chargeWhy=ChargeController.LOW)
 @Test fun selectedScreens() {
  for((id,state) in listOf("R08" to low,"R09" to Samples.ready.copy(battery=68,charging=false,charge="going",chargeWhy="Routine finished"))) {
   paparazzi.snapshot(id) { MaterialTheme(colorScheme=darkColorScheme()) {Signboard(state)} }
  }
 }
 @Test fun lowBatteryPulse() {
  val view=ComposeView(paparazzi.context).apply {setContent {MaterialTheme(colorScheme=darkColorScheme()) {Signboard(low)}}}
  paparazzi.gif(view,"R08-PULSE",0L,2200L,12)
 }
}
