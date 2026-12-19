package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.parseJsonObject
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class IosRunnerTest {
    private val devices = parseJsonObject(
        """
        { "devices": {
            "com.apple.CoreSimulator.SimRuntime.iOS-18-3": [
              { "udid": "A", "name": "iPhone 16", "state": "Shutdown", "isAvailable": true },
              { "udid": "B", "name": "iPad Air", "state": "Booted", "isAvailable": true } ],
            "com.apple.CoreSimulator.SimRuntime.iOS-26-0": [
              { "udid": "C", "name": "iPhone 16", "state": "Shutdown", "isAvailable": true },
              { "udid": "D", "name": "iPhone 17", "state": "Booted", "isAvailable": true } ],
            "com.apple.CoreSimulator.SimRuntime.watchOS-11-0": [
              { "udid": "W", "name": "Apple Watch", "state": "Booted", "isAvailable": true } ] } }
        """.trimIndent(),
    )

    @Test
    fun picksABootedIPhoneByDefault() = assertEquals("D", IosRunner.pickSimulator(devices, null).udid)

    @Test
    fun picksByUdidOrByNameNewestRuntimeFirst() {
        assertEquals("B", IosRunner.pickSimulator(devices, "B").udid)
        val named = IosRunner.pickSimulator(devices, "iPhone 16")
        assertEquals("C", named.udid)
        assertEquals("iOS-26-0", named.runtime)
    }

    @Test
    fun anUnknownSimulatorSaysWhatThereIs() {
        val e = assertFailsWith<ProbeException> { IosRunner.pickSimulator(devices, "iPhone 3G") }
        assertEquals(true, e.message!!.contains("iPhone 17"))
    }

    @Test
    fun aBundleIdOrABuiltApp() {
        val id = IosApp.of("com.example.lantern")
        assertEquals("com.example.lantern", id.bundleId)
        assertNull(id.path)
        val dir = Files.createTempDirectory("probe").toFile()
        val app = File(dir, "Lantern.app").apply { mkdirs() }
        assertEquals(IosApp("com.example.lantern", app), IosApp.of(app.path) { "com.example.lantern" })
        assertFailsWith<ProbeException> { IosApp.of(File(dir, "Missing.app").path) }
    }

    @Test
    fun theRunnerGetsItsSettingsThroughXcodebuild() {
        val env = IosRunner.runnerEnvironment("com.example.lantern", 4250, 4252, "t0ken")
        assertEquals("com.example.lantern", env["TEST_RUNNER_PROBE_BUNDLE_ID"])
        assertEquals("4250", env["TEST_RUNNER_PROBE_PORT"])
        assertEquals("4252", env["TEST_RUNNER_PROBE_APP_PORT"])
        assertEquals("t0ken", env["TEST_RUNNER_PROBE_TOKEN"])
        assertEquals(
            listOf("xcodebuild", "test-without-building", "-xctestrun", "r.xctestrun", "-destination", "id=D"),
            IosRunner.testCommand(File("r.xctestrun"), "D"),
        )
        assertEquals("generic/platform=iOS Simulator", IosRunner.buildCommand(File("p"), File("d")).let { it[it.indexOf("-destination") + 1] })
    }
}
