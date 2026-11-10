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

class DepthShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,
  xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 @Test fun selectedScreens() {
  val samples=Samples.all.toMap()
  val resume=Samples.ready.copy(lamp=LampState.Countdown(0,180000,resume=true),countdownLeftMs=10000,lampLeftMs=180000,charging=false)
  for((id,st) in listOf("R04" to samples[Page.UV_ON],"R05" to samples[Page.PAUSED],"R06" to resume,"R07" to samples[Page.MOVING])) {
   paparazzi.snapshot(id) { MaterialTheme(colorScheme=darkColorScheme()) { Signboard(st) } }
  }
 }
 @Test fun approachingArrowAnimation() {
  val view=ComposeView(paparazzi.context).apply {
   setContent { MaterialTheme(colorScheme=darkColorScheme()) {Signboard(Samples.ready.copy(moving=true,charging=false))} }
  }
  paparazzi.gif(view,"R07-MOTION",0L,2600L,12)
 }
}
