package com.expiation.robotagent
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import app.cash.paparazzi.*
import com.android.resources.*
import com.expiation.robotagent.core.*
import org.junit.Rule
import org.junit.Test
class MenuGridShots {
 @get:Rule val paparazzi=Paparazzi(deviceConfig=DeviceConfig.NEXUS_7.copy(screenWidth=1024,screenHeight=600,xdpi=160,ydpi=160,density=Density.MEDIUM,orientation=ScreenOrientation.LANDSCAPE,softButtons=false),showSystemUi=false)
 @Test fun selectedMenus() {
  for((id,state) in listOf("R20" to Samples.ready,"R21" to Samples.ready.copy(battery=19,charging=false),"R22" to Samples.ready.copy(serialOk=false,faults=listOf("SERIAL_DOWN","NO_CORE_DATA")))) paparazzi.snapshot(id) {
   MaterialTheme(colorScheme=darkColorScheme()) {Box {Signboard(state);RobotMenuLayer(state,Signage.of(state),onEngineering={},onExit={},onDismiss={})}}
  }
 }
}
