package com.expiation.robotagent

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test

abstract class RefinementShots(density: Density, dpi: Int) {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(
  screenWidth=1024,screenHeight=600,xdpi=dpi,ydpi=dpi,density=density,
  orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 @Test fun selectedScreens() {
  val samples=Samples.all.toMap()
  val views=listOf("R01" to null,"R03" to samples[Page.COUNTDOWN],"R04" to samples[Page.UV_ON],
   "R05" to samples[Page.PAUSED],"R07" to samples[Page.MOVING],"R11" to samples[Page.ESTOP],"R12" to samples[Page.RUN_DONE])
  for((id,state) in views) paparazzi.snapshot(id) {
   MaterialTheme(colorScheme=darkColorScheme(primary=SignColors.CalmGreen,onPrimary=SignColors.Ink,surface=SignColors.Ink,onSurface=SignColors.White)) {Signboard(state)}
  }
 }
}
class RefinementShotsMdpi:RefinementShots(Density.MEDIUM,160)
class RefinementShotsHdpi:RefinementShots(Density.HIGH,240)
