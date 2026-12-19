package com.anatero.cmp.probe.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AndroidTest {
    private val mine = "com.example.tidepool/com.anatero.cmp.probe.ProbeAccessibilityService"
    private val talkBack = "com.google.android.marvin.talkback/.TalkBackService"

    @Test
    fun armingAddsProbeAndKeepsTheOthers() {
        assertEquals(listOf(talkBack, mine), enabledServices("$talkBack\n", mine, on = true))
        assertEquals(listOf(mine), enabledServices("null", mine, on = true))
        assertEquals(listOf(talkBack, mine), enabledServices("$talkBack:$mine", mine, on = true))
    }

    @Test
    fun disarmingTakesOnlyProbeOut() {
        assertEquals(listOf(talkBack), enabledServices("$talkBack:$mine", mine, on = false))
        assertEquals(emptyList(), enabledServices(mine, mine, on = false))
    }

    @Test
    fun aForwardToTheSameDeviceAndPortIsReused() {
        val list = "emulator-5554 tcp:50123 tcp:4251\nemulator-5566 tcp:50200 tcp:9000\nemulator-5566 tcp:50201 tcp:4251\n"
        assertEquals(50201, forwardedPort(list, "emulator-5566", 4251))
        assertNull(forwardedPort(list, "emulator-5566", 4252))
        assertNull(forwardedPort("", "emulator-5566", 4251))
    }
}
