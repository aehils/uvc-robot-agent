package com.expiation.robotagent

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.*
import com.android.resources.*
import com.expiation.robotagent.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WifiVisibilityTest {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 private val connected=WifiConnection(enabled=true,connected=true,ssid="Robot network",ip="192.168.50.10")
 @Test fun unavailableNamesDoNotHideAnEstablishedConnection() {
  val hidden=connected.copy(ssid=null)
  assertEquals("Connected",hidden.status)
  assertEquals("Network name unavailable",hidden.network)
  assertTrue(hidden.hint!!.contains("Manage Wi-Fi"))
  assertEquals("Wi-Fi off",WifiConnection(enabled=false).status)
  assertEquals("Not connected",WifiConnection(enabled=true).status)
  assertEquals("Checking Wi-Fi…",WifiConnection().status)
 }
 @Test fun connectedAndDisconnectedViews() {
  for ((name,wifi) in listOf("connected" to connected,"disconnected" to WifiConnection(enabled=true))) {
   paparazzi.snapshot("menu-$name") {
    MaterialTheme(colorScheme=darkColorScheme()) {
     CompositionLocalProvider(LocalWifiConnection provides wifi) {
      Box {Signboard(Samples.ready);RobotMenuLayer(Samples.ready,Signage.of(Samples.ready),onEngineering={},onExit={},onDismiss={})}
     }
    }
   }
  }
  for(page in listOf(ToolsPage.OVERVIEW,ToolsPage.CONNECTIONS)) paparazzi.snapshot("settings-${page.name.lowercase()}") {
   MaterialTheme(colorScheme=darkColorScheme()) {
    Column(Modifier.fillMaxSize()) {
     RobotStatusHeader(Samples.ready,{},{})
     Box(Modifier.weight(1f)) {RobotToolsViewport {
      RobotSettings(ToolsData(Samples.ready,wifi=connected),ToolsActions(),{},{},page)
     }}
    }
   }
  }
 }
}
