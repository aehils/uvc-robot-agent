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

class LayoutMenuShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,
  xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 @Test fun selectedScreens() {
  val ready=Samples.ready;val states=Samples.all.toMap()
  val views=listOf("R54" to states[Page.UV_ON]!!.copy(lampLeftMs=12000),
   "R12" to states[Page.RUN_DONE],"R13" to states[Page.UV_OFF],
   "R15" to ready.copy(lastOffKind=OffKind.FAULT,lastOffReason="The power board has gone quiet",runEndedAgoMs=1000),
   "R16" to states[Page.NOT_READY])
  val completion=androidx.compose.ui.platform.ComposeView(paparazzi.context).apply {setContent {MaterialTheme(colorScheme=darkColorScheme()){Signboard(states[Page.RUN_DONE])}}}
  paparazzi.snapshot(completion,"R12",700L)
  for((id,state) in views.filter {it.first!="R12"}) paparazzi.snapshot(id) {MaterialTheme(colorScheme=darkColorScheme()) {Signboard(state)}}
  paparazzi.snapshot("R18") {MaterialTheme(colorScheme=darkColorScheme()) {Signboard(ready,pairCode="482913")}}
  paparazzi.snapshot("R51") {MaterialTheme(colorScheme=darkColorScheme()) {Signboard(ready,pairExpired=true)}}
  for((id,state) in listOf("R20" to ready.copy(lampsUnlocked=true,faults=emptyList()),"R21" to ready,"R22" to states[Page.NOT_READY]!!)) {
   paparazzi.snapshot(id) {MaterialTheme(colorScheme=darkColorScheme()) {androidx.compose.foundation.layout.Box {Signboard(state);RobotMenuLayer(state,Signage.of(state),onEngineering={},onExit={},onDismiss={})}}}
  }
 }
 @Test fun severity() {
  val good=Samples.ready.copy(lampsUnlocked=true,faults=emptyList())
  org.junit.Assert.assertEquals(MenuSeverity.NORMAL,menuSeverity(good))
  org.junit.Assert.assertEquals(MenuSeverity.NORMAL,menuSeverity(good.copy(moving=true)))
  org.junit.Assert.assertEquals(MenuSeverity.ATTENTION,menuSeverity(good.copy(battery=10)))
  org.junit.Assert.assertEquals(MenuSeverity.ATTENTION,menuSeverity(good.copy(estop=true)))
  org.junit.Assert.assertEquals(MenuSeverity.FAULT,menuSeverity(good.copy(serialOk=false,battery=10)))
  org.junit.Assert.assertEquals(MenuSeverity.FAULT,menuSeverity(good.copy(charge="failed")))
 }
}
