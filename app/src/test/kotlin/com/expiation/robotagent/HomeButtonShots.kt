package com.expiation.robotagent

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.*
import com.android.resources.*
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test

/** The header's logo + Robot + home icon, on a tools screen; the home page itself shows no home icon. */
class HomeButtonShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 @Test fun toolsHeaderHasHome() {
  paparazzi.snapshot("tools-with-home") {
   MaterialTheme(colorScheme=darkColorScheme()) {
    Column(Modifier.fillMaxSize()) {
     CompositionLocalProvider(LocalGoHome provides {}) {RobotStatusHeader(Samples.ready,{},{})}
     Box(Modifier.weight(1f)) {RobotToolsViewport {RobotSettings(ToolsData(Samples.ready),ToolsActions(),{},{},ToolsPage.CONNECTIONS)}}
    }
   }
  }
  paparazzi.snapshot("home-without-home") {MaterialTheme(colorScheme=darkColorScheme()) {Signboard(Samples.ready)}}
 }
}
