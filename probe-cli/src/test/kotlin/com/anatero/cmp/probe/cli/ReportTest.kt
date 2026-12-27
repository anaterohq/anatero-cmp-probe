package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Tool
import com.anatero.cmp.probe.model.parseJsonObject
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportTest {
    /** An app whose screen is [screen]: taps on `next` change it, a tap on `broken` fails, and it has no ViewModel trace. */
    private class FakeApp : ProbeCalls {
        var screen = "start"
        val calls = mutableListOf<Tool>()

        override fun call(tool: Tool, body: Map<String, Any?>): Any? {
            calls += tool
            return when (tool) {
                Tool.getScreenshot -> "png:$screen".encodeToByteArray()
                Tool.tap -> when ((body["target"] as Map<*, *>?)?.get("id")) {
                    "next" -> { screen += "+"; null }
                    "broken" -> throw ProbeException("No element matches id=broken")
                    else -> null
                }
                Tool.dumpUiTree -> mapOf("nodes" to emptyList<Any?>())
                Tool.dumpTrace -> throw ProbeException("The page reports no ViewModels")
                Tool.logs -> mapOf("lines" to listOf("error: boom"))
                else -> null
            }
        }
    }

    private fun flow(yaml: String) = Flow.load(File.createTempFile("flow", ".yaml").apply { writeText(yaml); deleteOnExit() })

    @Test
    fun keepsAPicturePerScreenChangeAndNeverTheSameTwice() {
        val dir = Files.createTempDirectory("report").toFile()
        val run = FlowRunner(FakeApp(), dir, pictures = true, log = {}).run(
            flow("open: /\nsteps:\n  - tap: { id: next }\n    name: Tap next\n  - pressKey: Tab\n  - assertVisible: Hello\n  - getCurrentRoute: { }\n    screenshot: true\n  - tap: { id: next }\n    screenshot: false\n"),
        )
        val pictures = run.steps.map { it.picture?.name }
        assertEquals(listOf("step-0.png", "step-1.png", "step-1.png", null, "step-1.png", null), pictures)
        assertTrue(run.passed)
        assertEquals(listOf("step-0.png", "step-1.png"), dir.list()!!.sorted())
    }

    @Test
    fun aFailedStepKeepsItsPictureTreeAndLogAndStopsTheFlow() {
        val dir = Files.createTempDirectory("report").toFile()
        val run = FlowRunner(FakeApp(), File(dir, "x/wide"), pictures = true, log = {}).run(
            flow("steps:\n  - assertVisible: Hello\n  - tap: { id: broken }\n  - pressBack\n"),
        )
        assertEquals(listOf(StepStatus.passed, StepStatus.failed, StepStatus.notRun), run.steps.map { it.status })
        assertEquals(1, run.failedStep?.index)
        assertEquals("step-1.png", run.steps[1].picture?.name)
        assertEquals("ui-tree.json", run.failure?.uiTree?.name)
        assertNull(run.failure?.trace)
        assertEquals("error: boom\n", run.failure?.logs?.readText())
    }

    @Test
    fun withoutAReportOnlyTheFailedStepIsSaved() {
        val dir = Files.createTempDirectory("out").toFile()
        val app = FakeApp()
        FlowRunner(app, dir, log = {}).run(flow("steps:\n  - tap: { id: next }\n  - tap: { id: broken }\n"))
        assertEquals(listOf("failed-step-2.png"), dir.list()!!.toList())
        assertEquals(1, app.calls.count { it == Tool.getScreenshot })
    }

    @Test
    fun seedNeedsTheWebDriverAndOpensTheFlowsAddress() {
        val dir = Files.createTempDirectory("seed").toFile()
        val f = flow("open: '#/projects'\nsteps:\n  - seed: { fixture: project-with-tasks }\n")
        val alone = FlowRunner(FakeApp(), dir, log = {}).run(f)
        assertTrue(alone.steps[1].message!!.startsWith("seed needs the web driver"))
        var seeded: Pair<String, String?>? = null
        val run = FlowRunner(FakeApp(), dir, seeder = { fixture, open -> seeded = fixture to open }, log = {}).run(f)
        assertTrue(run.passed)
        assertEquals("project-with-tasks" to "#/projects", seeded)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun writesTheReport() {
        val root = Files.createTempDirectory("report").toFile()
        val file = File("probe/flows/tasks/create.yaml")
        val f = flow("name: Create a task\ntask: TID-16\nsteps:\n  - tap: { id: next }\n    name: Tap next\n  - tap: { id: broken }\n  - pressKey: Enter\n")
        val dir = File(root, "${flowSlug(file)}/wide")
        val run = FlowRunner(FakeApp(), dir, pictures = true, log = {}).run(f)
        val video = File(dir, "video.webm").apply { writeText("") }
        val skipped = CaseResult(file, f, null, CaseStatus.skipped, 0, null)
        val written = writeReport(root, Instant.EPOCH, Instant.EPOCH, listOf(CaseResult(file, f, Size.WIDE, CaseStatus.failed, 2, run, video), skipped))

        val json = parseJsonObject(written.readText())
        assertEquals(2L, json["version"])
        assertEquals("1970-01-01T00:00:00Z", json["startedAt"])
        val case = (json["flows"] as List<Map<String, Any?>>)[0]
        assertEquals("probe/flows/tasks/create.yaml", case["file"])
        assertEquals("TID-16", case["task"])
        assertEquals("wide", case["size"])
        assertEquals(1280L, case["width"])
        assertEquals("failed", case["status"])
        assertEquals(2L, case["attempts"])
        assertEquals(1L, case["failedStep"])
        assertEquals("tasks-create/wide/video.webm", case["video"])
        val steps = case["steps"] as List<Map<String, Any?>>
        assertEquals(
            mapOf(
                "index" to 0L, "name" to "Tap next", "tool" to "tap", "args" to mapOf("id" to "next"), "status" to "passed",
                "durationMs" to steps[0]["durationMs"], "message" to null, "picture" to "tasks-create/wide/step-0.png",
                "screen" to null, "buttons" to emptyList<Any?>(),
                "pressed" to mapOf("id" to "next", "screen" to null, "picture" to null, "bounds" to null),
                "videoMs" to null, "press" to null,
            ),
            steps[0],
        )
        assertEquals("No element matches id=broken", steps[1]["message"])
        assertEquals(mapOf("value" to "Enter"), steps[2]["args"])
        assertEquals("notRun", steps[2]["status"])
        assertEquals(mapOf("uiTree" to "tasks-create/wide/ui-tree.json", "trace" to null, "logs" to "tasks-create/wide/logs.txt"), case["failure"])

        val other = (json["flows"] as List<Map<String, Any?>>)[1]
        assertEquals("skipped", other["status"])
        assertNull(other["size"])
        assertEquals(listOf("notRun", "notRun", "notRun"), (other["steps"] as List<Map<String, Any?>>).map { it["status"] })
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun aPassingCaseKeepsItsVideoWithEachStepsMomentInIt() {
        val root = Files.createTempDirectory("report").toFile()
        val file = File("probe/flows/tasks/create.yaml")
        val f = flow("name: Create a task\nsteps:\n  - tap: { id: next }\n  - assertVisible: { id: next }\n")
        val dir = File(root, "${flowSlug(file)}/phone")
        val presses = ArrayDeque(listOf(null, PressPoint(170.4, 44.6, 5_065), null, null))
        val run = FlowRunner(FakeApp(), dir, pictures = true, takePress = { presses.removeFirst() }, log = {}).run(f)
        val timed = run.copy(steps = run.steps.mapIndexed { i, s -> s.copy(startedAt = 5_000L + i * 100) })
        val video = File(dir, "video.webm").apply { writeText("") }
        val written = writeReport(root, Instant.EPOCH, Instant.EPOCH, listOf(CaseResult(file, f, Size.PHONE, CaseStatus.passed, 1, timed, video, videoStartedAt = 4_000)))

        val case = (parseJsonObject(written.readText())["flows"] as List<Map<String, Any?>>)[0]
        assertEquals("tasks-create/phone/video.webm", case["video"])
        val steps = case["steps"] as List<Map<String, Any?>>
        assertEquals(listOf<Any?>(1_000L, 1_100L), steps.map { it["videoMs"] })
        assertEquals(mapOf("x" to 170L, "y" to 45L, "videoMs" to 1_065L), steps[0]["press"])
        assertNull(steps[1]["press"])
    }

    /**
     * Tidepool on a phone: Alert settings has two buttons and Quiet hours one. The app's tree is in points and its
     * window 390 wide, while its pictures are 780 pixels wide, so every bound doubles.
     */
    private class MapApp : ProbeCalls {
        var screen = "alert_settings"

        private fun png(width: Int): ByteArray {
            val head = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0, 0, 0, 13) +
                "IHDR".encodeToByteArray()
            val w = byteArrayOf((width shr 24).toByte(), (width shr 16).toByte(), (width shr 8).toByte(), width.toByte())
            return head + w + byteArrayOf(0, 0, 6, 0) + screen.encodeToByteArray()
        }

        private fun node(i: Int, id: String?, role: String, y: Int) =
            mapOf("index" to i, "id" to id, "role" to role, "name" to id, "x" to 16.0, "y" to y.toDouble(), "width" to 358.0, "height" to 64.0)

        override fun call(tool: Tool, body: Map<String, Any?>): Any? = when (tool) {
            Tool.getScreenshot -> png(780)
            Tool.dumpUiTree -> mapOf(
                "screen" to mapOf("screen" to screen),
                "window" to mapOf("width" to 390, "height" to 844),
                "nodes" to when (screen) {
                    "alert_settings" -> listOf(node(0, null, "text", 10), node(1, "quiet_hours_row", "button", 100), node(2, "sound_row", "button", 170), node(3, "sound_row", "button", 240))
                    else -> listOf(node(0, "skip_tonight_button", "button", 300), node(1, "disabled_button", "text", 400).plus("enabled" to false))
                },
            )
            Tool.tap -> { if ((body["target"] as Map<*, *>)["id"] == "quiet_hours_row") screen = "quiet_hours"; null }
            Tool.getNavigationMap -> mapOf(
                "screens" to listOf(
                    mapOf("screen" to "alert_settings", "address" to "#/alerts", "visited" to true, "actions" to listOf(mapOf("id" to "quiet_hours_row"))),
                    mapOf("screen" to "account", "address" to "#/account", "visited" to false, "actions" to emptyList<Any?>()),
                ),
            )
            else -> null
        }
    }

    @Test
    fun picturesNameTheirScreenAndButtonsInTheirOwnPixels() {
        val dir = Files.createTempDirectory("map").toFile()
        val run = FlowRunner(MapApp(), dir, pictures = true, log = {}).run(
            flow("open: /\nsteps:\n  - tap: { id: quiet_hours_row }\n  - tap: { id: skip_tonight_button }\n  - tap: { text: Skip }\n"),
        )
        val first = run.steps[0].shot!!
        assertEquals("alert_settings", first.screen)
        // The text with no id isn't a button, and the second sound row keeps the first one's place.
        assertEquals(listOf(Placed("quiet_hours_row", 32, 200, 716, 128), Placed("sound_row", 32, 340, 716, 128)), first.buttons)
        // Disabled buttons aren't counted.
        assertEquals(listOf("skip_tonight_button"), run.steps[1].shot!!.buttons.map { it.id })
        // A press is read on the picture before it: the screen it was pressed on.
        assertEquals(Press("quiet_hours_row", "alert_settings", first.picture, Placed("quiet_hours_row", 32, 200, 716, 128)), run.steps[1].pressed)
        assertEquals("quiet_hours", run.steps[2].pressed?.screen)
        // A press by text names no button.
        assertNull(run.steps[3].pressed)
        assertEquals("account", ((run.navigationMap!!["screens"] as List<*>)[1] as Map<*, *>)["screen"])
    }

    @Test
    fun theReportMergesTheMapPerSize() {
        val root = Files.createTempDirectory("map").toFile()
        val file = File("probe/flows/alerts/quiet-hours.yaml")
        val f = flow("open: /\nsteps:\n  - tap: { id: quiet_hours_row }\n  - tap: { id: skip_tonight_button }\n")
        val run = FlowRunner(MapApp(), File(root, "${flowSlug(file)}/phone"), pictures = true, log = {}).run(f)
        val json = parseJsonObject(writeReport(root, Instant.EPOCH, Instant.EPOCH, listOf(CaseResult(file, f, Size.PHONE, CaseStatus.passed, 1, run))).readText())

        @Suppress("UNCHECKED_CAST")
        val screens = (json["screens"] as List<Map<String, Any?>>).associateBy { it["screen"] }
        assertEquals(setOf("alert_settings", "account", "quiet_hours"), screens.keys)
        val alerts = screens["alert_settings"]!!
        assertEquals("phone", alerts["size"])
        assertEquals("#/alerts", alerts["address"])
        assertEquals(true, alerts["visited"])
        assertEquals("alerts-quiet-hours/phone/step-0.png", alerts["picture"])
        assertEquals(
            listOf(
                mapOf("id" to "quiet_hours_row", "bounds" to mapOf("x" to 32L, "y" to 200L, "width" to 716L, "height" to 128L), "pressedBy" to listOf("probe/flows/alerts/quiet-hours.yaml")),
                mapOf("id" to "sound_row", "bounds" to mapOf("x" to 32L, "y" to 340L, "width" to 716L, "height" to 128L), "pressedBy" to emptyList<Any?>()),
            ),
            alerts["buttons"],
        )
        assertEquals(mapOf("size" to "phone", "screen" to "account", "address" to "#/account", "visited" to false, "picture" to null, "buttons" to emptyList<Any?>()), screens["account"])

        @Suppress("UNCHECKED_CAST")
        val steps = ((json["flows"] as List<Map<String, Any?>>)[0]["steps"] as List<Map<String, Any?>>)
        assertEquals(listOf("quiet_hours_row", "sound_row"), (steps[0]["buttons"] as List<Map<String, Any?>>).map { it["id"] })
        assertEquals(
            mapOf("id" to "quiet_hours_row", "screen" to "alert_settings", "picture" to "alerts-quiet-hours/phone/step-0.png", "bounds" to mapOf("x" to 32L, "y" to 200L, "width" to 716L, "height" to 128L)),
            steps[1]["pressed"],
        )
    }

    @Test
    fun aTreeWithNoWindowIsInThePicturesPixels() {
        val tree = mapOf("nodes" to listOf(mapOf("index" to 0, "id" to "save_button", "role" to "button", "x" to 10.4, "y" to 20.6, "width" to 100.0, "height" to 40.0)))
        assertEquals(listOf(Placed("save_button", 10, 21, 100, 40)), FlowRunner.buttons(tree, 1280))
        assertNull(FlowRunner.pngWidth("not a png at all, just text".encodeToByteArray()))
    }

    @Test
    fun slugsFollowThePathUnderFlows() {
        assertEquals("tasks-create", flowSlug(File("probe/flows/tasks/create.yaml")))
        assertEquals("sign-in", flowSlug(File("/work/app/probe/flows/sign-in.yaml")))
        assertEquals("elsewhere", flowSlug(File("/tmp/elsewhere.yaml")))
    }
}
