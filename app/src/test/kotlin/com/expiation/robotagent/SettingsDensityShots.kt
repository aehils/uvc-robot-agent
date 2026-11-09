package com.expiation.robotagent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import app.cash.paparazzi.*
import com.android.resources.*
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test
class SettingsDensityShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,xdpi=240,ydpi=240,density=Density.HIGH,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 @Test fun scaledTools() {
  for(page in listOf(ToolsPage.OVERVIEW,ToolsPage.TESTS)) paparazzi.snapshot(page.name) {
   MaterialTheme(colorScheme=darkColorScheme(primary=SignColors.CalmGreen,onPrimary=SignColors.Ink)) {
    Column(Modifier.fillMaxSize()) {RobotStatusHeader(Samples.ready,{},{});Box(Modifier.weight(1f)){RobotToolsViewport{RobotSettings(ToolsData(Samples.ready),ToolsActions(),{},{},page)}}}
   }
  }
  paparazzi.snapshot("WIFI") {MaterialTheme(colorScheme=darkColorScheme()) {
   Column(Modifier.fillMaxSize()){RobotStatusHeader(Samples.ready,{},{});Box(Modifier.weight(1f)){RobotToolsViewport{WifiFrame(){WifiNetworkContent(networks=listOf("Robot network"),ssid="Robot network")}}}}
  }}
 }
}
