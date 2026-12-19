package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.ProbeException
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FlowTest {
    private fun file(yaml: String) = File.createTempFile("flow", ".yaml").apply { writeText(yaml); deleteOnExit() }

    @Test
    fun readsNameStartAndSteps() {
        val flow = Flow.load(file("name: Sign in\nopen: /\nsteps:\n  - assertVisible: Welcome\n  - tap: { id: submit_button }\n  - pressBack\n  - wait: 200\n"))
        assertEquals("Sign in", flow.name)
        assertEquals("/", flow.open)
        assertEquals(listOf("assertVisible", "tap", "pressBack", "wait"), flow.steps.map { it.tool })
        assertEquals(mapOf("id" to "submit_button"), flow.steps[1].arg)
        assertNull(flow.task)
        assertEquals(listOf("wide"), flow.sizes)
    }

    @Test
    fun theFileNameIsTheDefaultName() {
        val f = file("steps:\n  - pressBack\n")
        assertEquals(f.nameWithoutExtension, Flow.load(f).name)
    }

    @Test
    fun aStepThatIsNotAToolIsRefused() {
        assertFailsWith<ProbeException> { Flow.load(file("steps:\n  - clickIt: Save\n")) }
    }

    @Test
    fun aFlowWithoutStepsIsRefused() {
        assertFailsWith<ProbeException> { Flow.load(file("name: Empty\n")) }
    }

    @Test
    fun readsTaskAndSizes() {
        val flow = Flow.load(file("task: TID-16\nsizes: [wide, phone]\nsteps:\n  - pressBack\n"))
        assertEquals("TID-16", flow.task)
        assertEquals(listOf("wide", "phone"), flow.sizes)
    }

    @Test
    fun anUnknownSizeIsRefused() {
        assertFailsWith<ProbeException> { Flow.load(file("sizes: [tablet]\nsteps:\n  - pressBack\n")) }
    }

    @Test
    fun aStepCarriesANameAndAScreenshotChoice() {
        val flow = Flow.load(file("steps:\n  - tap: { id: save_button }\n    name: Tap Save\n    screenshot: false\n  - getCurrentRoute: { is: Home }\n    screenshot: true\n"))
        assertEquals(Flow.Step("tap", mapOf("id" to "save_button"), "Tap Save", false), flow.steps[0])
        assertEquals(Flow.Step("getCurrentRoute", mapOf("is" to "Home"), null, true), flow.steps[1])
    }

    @Test
    fun aStepWithTwoToolsIsRefused() {
        assertFailsWith<ProbeException> { Flow.load(file("steps:\n  - tap: Save\n    pressBack: null\n")) }
        assertFailsWith<ProbeException> { Flow.load(file("steps:\n  - name: Only a name\n")) }
        assertFailsWith<ProbeException> { Flow.load(file("steps:\n  - tap: Save\n    screenshot: sometimes\n")) }
    }

    @Test
    fun readsASeedStep() {
        val flow = Flow.load(file("steps:\n  - seed: { fixture: project-with-tasks }\n  - tap: Save\n"))
        assertEquals(Flow.Step("seed", mapOf("fixture" to "project-with-tasks")), flow.steps[0])
        assertTrue(flow.seeds)
        assertFalse(Flow.load(file("steps:\n  - tap: Save\n")).seeds)
    }

    @Test
    fun picturesFollowActionsNotReads() {
        listOf("tap", "setText", "seed", "open", "waitForElement", "waitForState", "pressBack", "systemTap").forEach { assertTrue(FlowRunner.changesScreen(it), it) }
        listOf("dumpUiTree", "getState", "assertVisible", "appInfo", "logs", "wait").forEach { assertFalse(FlowRunner.changesScreen(it), it) }
    }

    @Test
    fun readsSizes() {
        assertEquals(Size.PHONE, Size.parse("phone"))
        assertEquals(Size("1024x768", 1024, 768), Size.parse("1024x768"))
        assertFailsWith<ProbeException> { Size.parse("huge") }
    }
}
