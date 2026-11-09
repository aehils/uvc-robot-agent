package com.expiation.robotagent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.expiation.robotagent.core.Samples
import org.junit.Rule
import org.junit.Test

/** All pages on one sheet, each at 1024×600, for reviewing them side by side. */
class SignSheet {
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.NEXUS_7.copy(
            screenWidth = 3 * 1024 + 4 * 24, screenHeight = 4 * (600 + 44) + 5 * 24, xdpi = 160, ydpi = 160,
            density = Density.MEDIUM, orientation = ScreenOrientation.LANDSCAPE, softButtons = false,
        ),
        showSystemUi = false,
        maxPercentDifference = 0.1,
    )

    @Test fun sheet() = paparazzi.snapshot {
        Column(Modifier.fillMaxSize().background(Color(0xFF2A2F35)).padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            for (row in Samples.all.chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                for ((page, st) in row) Column {
                    Text(page.name, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.height(44.dp))
                    Box(Modifier.size(1024.dp, 600.dp)) { Signboard(st) }
                }
            }
        }
    }
}
