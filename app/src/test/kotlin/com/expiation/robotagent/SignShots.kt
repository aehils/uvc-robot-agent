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
        paparazzi.snapshot("WIFI_SETUP") { androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = SignColors.CalmGreen, onPrimary = SignColors.Ink)) { WifiFrame { WifiNetworkContent() } } }
        paparazzi.snapshot("ENGINEERING") { androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = SignColors.CalmGreen, onPrimary = SignColors.Ink)) { Screen({}, {}, {}) } }
        paparazzi.snapshot("BATTERY_NORMAL") { Signboard(Samples.ready.copy(battery = 87, charging = false)) }
        paparazzi.snapshot("BATTERY_CHARGING_LOW") { Signboard(Samples.ready.copy(battery = 19, charging = true)) }
        paparazzi.snapshot("BATTERY_AMBER") { Signboard(Samples.ready.copy(battery = 40, charging = false, lowBattery = 25)) }
        paparazzi.snapshot("BATTERY_LOW") { Signboard(Samples.ready.copy(battery = 25, charging = false, lowBattery = 25)) }
        paparazzi.snapshot("BATTERY_UNKNOWN") { Signboard(Samples.ready.copy(battery = null, charging = null)) }
        paparazzi.snapshot("STARTING") { Signboard(null) }
        for ((page, st) in Samples.all) paparazzi.snapshot(page.name) { Signboard(st) }
        paparazzi.snapshot("CHARGING_TRIP") { Signboard(Samples.ready.copy(charge = "going", battery = 19)) }
        paparazzi.snapshot("RESUME") { Signboard(Samples.ready.copy(lamp = com.expiation.robotagent.core.LampState.Countdown(0, 300_000, resume = true), countdownLeftMs = 12_000)) }
        paparazzi.snapshot("PAIRING") { Signboard(Samples.ready, pairCode = "482913") }
        paparazzi.snapshot("PAIRING_EXPIRED") { Signboard(Samples.ready, pairExpired = true) }
    }
}

class SignShotsMdpi : SignShots(Density.MEDIUM, 160)
class SignShotsHdpi : SignShots(Density.HIGH, 240)
