package com.expiation.robotagent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import app.cash.paparazzi.*
import com.android.resources.*
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test
class UvEnabledShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 @Test fun changedScreens() {
  for((id,page) in listOf("R25" to ToolsPage.TESTS,"R57" to ToolsPage.DIAGNOSTICS)) paparazzi.snapshot(id) {
   MaterialTheme(colorScheme=darkColorScheme(primary=SignColors.CalmGreen,onPrimary=SignColors.Ink)) {
    Column(Modifier.fillMaxSize()){RobotStatusHeader(Samples.ready,{},{});Box(Modifier.weight(1f)){RobotToolsViewport{RobotSettings(ToolsData(Samples.ready,"open: ok","Serial port connected","Ready","1 paired phone"),ToolsActions(),{},{},page)}}}
   }
  }
 }
}
