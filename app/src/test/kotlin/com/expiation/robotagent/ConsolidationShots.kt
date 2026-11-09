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

class ConsolidationShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,
  xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 @Test fun selectedScreens() {
  val ready=Samples.ready;val states=Samples.all.toMap()
  val views=listOf("R02" to ready,"R10" to ready.copy(taskLine="Ward A · 1 of 3 · paused"),
   "R12" to states[Page.RUN_DONE],"R13" to states[Page.UV_OFF],
   "R15" to ready.copy(lastOffKind=OffKind.FAULT,lastOffReason="The power board has gone quiet",runEndedAgoMs=1000),
   "R16" to states[Page.NOT_READY])
  for((id,state) in views) paparazzi.snapshot(id) {MaterialTheme(colorScheme=darkColorScheme()) {Signboard(state)}}
  paparazzi.snapshot("R18") {MaterialTheme(colorScheme=darkColorScheme()) {Signboard(ready,pairCode="482913")}}
  paparazzi.snapshot("R51") {MaterialTheme(colorScheme=darkColorScheme()) {Signboard(ready,pairExpired=true)}}
 }
}
