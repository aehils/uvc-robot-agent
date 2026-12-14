package com.expiation.robotagent

import com.expiation.robotagent.core.Samples
import org.junit.Assert.assertEquals
import org.junit.Test

/** The robot menu's colour: motion is normal, missing data or a real fault is not. */
class MenuSeverityTest {
    @Test fun severity() {
        val good = Samples.ready.copy(faults = emptyList())
        assertEquals(MenuSeverity.NORMAL, menuSeverity(good))
        assertEquals(MenuSeverity.NORMAL, menuSeverity(good.copy(moving = true)))
        assertEquals(MenuSeverity.ATTENTION, menuSeverity(good.copy(battery = 10)))
        assertEquals(MenuSeverity.ATTENTION, menuSeverity(good.copy(estop = true)))
        assertEquals(MenuSeverity.ATTENTION, menuSeverity(null))
        assertEquals(MenuSeverity.FAULT, menuSeverity(good.copy(serialOk = false, battery = 10)))
        assertEquals(MenuSeverity.FAULT, menuSeverity(good.copy(charge = "failed")))
    }
}
