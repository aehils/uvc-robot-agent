package com.expiation.robotagent

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import com.expiation.robotagent.core.Samples
import org.junit.Rule
import org.junit.Test

/**
 * Pictures of every robot-screen page at the head unit's 1024×600, so the signs can be
 * checked on the laptop: `./gradlew :app:recordPaparazziDebug`, images in app/src/test/snapshots.
 * Drawn at two densities because the head unit's isn't known yet.
 */
abstract class SignShots(density: Density, dpi: Int) {
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.NEXUS_7.copy(
            screenWidth = 1024, screenHeight = 600, xdpi = dpi, ydpi = dpi,
            density = density, orientation = ScreenOrientation.LANDSCAPE, softButtons = false,
        ),
        showSystemUi = false,
    )

    @Test fun allPages() {
        for ((page, st) in Samples.all) paparazzi.snapshot(page.name) { Signboard(st) }
        paparazzi.snapshot("PAIRING") { Signboard(Samples.ready, pairCode = "482913") }
    }
}

class SignShotsMdpi : SignShots(Density.MEDIUM, 160)
class SignShotsHdpi : SignShots(Density.HIGH, 240)
