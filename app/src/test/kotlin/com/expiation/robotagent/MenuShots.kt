package com.expiation.robotagent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.expiation.robotagent.core.AgentState
import com.expiation.robotagent.core.Fault
import com.expiation.robotagent.core.Samples
import com.expiation.robotagent.core.Signage
import org.junit.Rule
import org.junit.Test

/** Render the exact menu content over the robot sign, at both head-unit densities. */
abstract class MenuShots(density: Density, dpi: Int) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.NEXUS_7.copy(
        screenWidth = 1024, screenHeight = 600, xdpi = dpi, ydpi = dpi,
        density = density, orientation = ScreenOrientation.LANDSCAPE, softButtons = false,
    ), showSystemUi = false)

    private fun snapshot(name: String, state: AgentState) = paparazzi.snapshot(name) {
        MaterialTheme(colorScheme = darkColorScheme()) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val scale = minOf(maxWidth.value / 1024f, maxHeight.value / 600f)
                CompositionLocalProvider(LocalU provides scale) {
                    Signboard(state)
                    Surface(shape = RoundedCornerShape((20 * scale).dp),
                        color = Color(0xFFF4F8FC), shadowElevation = 16.dp,
                        border = BorderStroke(1.dp, Color(0xFFD5E1EA)),
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = (68 * scale).dp, end = (32 * scale).dp)
                            .width((380 * scale).dp).heightIn(max = (520 * scale).dp)) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                            RobotMenuContent(state, Signage.of(state), {}, {}, {})
                        }
                    }
                }
            }
        }
    }
    @Test fun readyMenu() = snapshot("MENU_READY", Samples.ready)
    @Test fun longRobotAndFaultMenu() = snapshot("MENU_LONG_ROBOT", Samples.ready.copy(
        rosHostname = "wbot11u-250101-003-007-navigation", serialOk = false,
        faults = listOf(Fault.SERIAL_DOWN.name, Fault.NO_CORE_DATA.name)))
    @Test fun warningMenu() = snapshot("MENU_WARNING", Samples.ready.copy(moving = true))
}
class MenuShotsMdpi : MenuShots(Density.MEDIUM, 160)
class MenuShotsHdpi : MenuShots(Density.HIGH, 240)
