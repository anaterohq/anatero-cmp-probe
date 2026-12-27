package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.LoggedEvent
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Target
import com.anatero.cmp.probe.model.Tool
import com.anatero.cmp.probe.model.UiNode
import com.anatero.cmp.probe.model.expectedFields
import com.anatero.cmp.probe.model.isAction
import com.anatero.cmp.probe.model.stateMismatches
import com.anatero.cmp.probe.model.waitForState
import java.io.File
import kotlin.math.roundToInt
import org.yaml.snakeyaml.Yaml

/**
 * A flow: steps and checks in YAML, run against a probe server. Each step is a probe tool, so a flow reads like the
 * calls an agent makes by hand. Elements are named by automation id (or role and name, or text), never by pixels,
 * so the same flow runs at any size and on every platform.
 *
 * ```yaml
 * name: Sign in
 * task: TID-16                     # optional: the task this case belongs to
 * sizes: [wide, phone]             # optional, default [wide]: the sizes it runs at on the web
 * open: /                          # optional, web: where to start
 * steps:
 *   - seed: { fixture: project-with-tasks }      # web: signed in on fresh data from the test server
 *   - assertVisible: { id: welcome_screen_sign_in_tab_button }
 *   - tap: { id: welcome_screen_sign_in_tab_button }
 *     name: Open sign in                           # optional, shown to people
 *     screenshot: false                            # optional: overrides whether the report keeps a picture
 *   - setText: { into: { id: welcome_screen_email_text_field }, text: ada@example.com }
 *   - pressKey: Enter
 *   - waitForElement: Your projects
 *   - getCurrentRoute: { is: Home }
 *   - dumpScreenViews: { last: Home }
 *   - getToggleState: { id: settings_screen_dark_switch, is: on }
 *   - getState: { viewModel: HomeViewModel, field: projects.refreshing, is: false }
 *   - waitForState: { viewModel: HomeViewModel, fields: { projects.refreshing: false, error: null }, timeoutMs: 5000 }
 *   - getScreenshot: signed-in
 * ```
 *
 * A target is `{ id, role, name, text, index }`, or a plain string, the same as `{ text: … }`. Besides the tools,
 * `wait: <milliseconds>` pauses and `seed:` asks the test server for data and a session.
 */
class Flow(
    val name: String,
    val open: String?,
    val steps: List<Step>,
    val task: String? = null,
    val sizes: List<String> = listOf(Size.WIDE.name),
) {
    /** One step: a tool (or `wait`, `seed`) and its argument, with an optional [name] for people and a [screenshot] override. */
    data class Step(val tool: String, val arg: Any?, val name: String? = null, val screenshot: Boolean? = null)

    /** Whether any step asks the test server for data. */
    val seeds: Boolean get() = steps.any { it.tool == SEED }

    companion object {
        const val WAIT = "wait"
        const val SEED = "seed"
        private val META = setOf("name", "screenshot")

        fun load(file: File): Flow {
            @Suppress("UNCHECKED_CAST")
            val doc = Yaml().load<Map<String, Any?>>(file.readText()) ?: throw ProbeException("${file.name} is empty")
            val steps = (doc["steps"] as? List<Any?>)?.map { step(file, it) } ?: throw ProbeException("${file.name} has no steps")
            steps.map { it.tool }.firstOrNull { it != WAIT && it != SEED && Tool.of(it) == null }?.let {
                throw ProbeException("${file.name}: unknown step `$it`. Steps are probe's tools (probe help), wait and seed")
            }
            val sizes = when (val s = doc["sizes"]) {
                null -> listOf(Size.WIDE.name)
                is String -> listOf(s)
                is List<*> -> s.map { it.toString() }
                else -> throw ProbeException("${file.name}: sizes is a list, like [wide, phone]")
            }
            sizes.firstOrNull { it !in Size.NAMED.map(Size::name) }?.let {
                throw ProbeException("${file.name}: unknown size `$it`. Sizes are ${Size.NAMED.joinToString { s -> s.name }}")
            }
            return Flow(
                name = doc["name"] as? String ?: file.nameWithoutExtension,
                open = doc["open"] as? String,
                steps = steps,
                task = doc["task"]?.toString(),
                sizes = sizes.distinct(),
            )
        }

        private fun step(file: File, step: Any?): Step = when (step) {
            is String -> Step(step, null)
            is Map<*, *> -> {
                val tools = step.keys.map { it.toString() }.filter { it !in META }
                if (tools.size != 1) throw ProbeException("${file.name}: a step has one tool, besides name and screenshot, not ${tools.ifEmpty { listOf("none") }.joinToString()}")
                val screenshot = step["screenshot"]?.let { it as? Boolean ?: throw ProbeException("${file.name}: screenshot is true or false, not $it") }
                Step(tools.single(), step[tools.single()], step["name"]?.toString(), screenshot)
            }
            else -> throw ProbeException("${file.name}: a step must be a tool, like `tap: …`, not $step")
        }
    }
}

/** A browser window size for web runs: `wide` (1280×800), `phone` (390×844), or any `<width>x<height>`. */
data class Size(val name: String, val width: Int, val height: Int) {
    /** Whether flows declare this size by name; a custom size runs every flow. */
    val named: Boolean get() = this in NAMED

    companion object {
        val WIDE = Size("wide", 1280, 800)
        val PHONE = Size("phone", 390, 844)
        val NAMED = listOf(WIDE, PHONE)

        fun parse(text: String): Size = NAMED.firstOrNull { it.name == text.trim() } ?: text.trim().split("x").let { wh ->
            val w = wh.getOrNull(0)?.toIntOrNull()
            val h = wh.getOrNull(1)?.toIntOrNull()
            if (wh.size != 2 || w == null || h == null) throw ProbeException("Unknown size `$text`: wide, phone, or <width>x<height>")
            Size(text.trim(), w, h)
        }
    }
}

/** What the runner calls: a [ProbeClient], or a fake in tests. */
fun interface ProbeCalls {
    fun call(tool: Tool, body: Map<String, Any?>): Any?
}

/** Hands the test server's data to the app, then opens it: [open] is the flow's own `open:`, when it has one. */
fun interface Seeder {
    fun seed(fixture: String, open: String?)
}

/** A button on a picture: its automation id, and where it is in the picture's own pixels. */
data class Placed(val id: String, val x: Int, val y: Int, val width: Int, val height: Int) {
    fun toMap(): Map<String, Any?> = mapOf("id" to id, "x" to x, "y" to y, "width" to width, "height" to height)
}

/**
 * A picture a run kept, and what it shows: the [screen] the app said it was on and the [buttons] on it (the navigation
 * map's actions), read from the UI tree when the picture was taken. A button that moves afterwards keeps these bounds.
 */
data class Shot(val picture: File, val screen: String?, val buttons: List<Placed>)

/**
 * A step that pressed a button by its automation id: the [screen] it was pressed on, that screen's last [picture]
 * before the press, and where the button was on it ([bounds], null when the picture didn't show it).
 */
data class Press(val id: String, val screen: String?, val picture: File?, val bounds: Placed?)

/**
 * How one step of one run went. [picture] is the screen after it, when the run keeps pictures, with what it shows in
 * [shot]. [pressed] is the button it pressed, when it pressed one by id. [startedAt] is when it started, null when it
 * never did, and [press] where and when it pressed the page, by id or not (the web only): a report places both in the video.
 */
data class StepResult(
    val index: Int,
    val step: Flow.Step,
    val status: StepStatus,
    val durationMs: Long = 0,
    val message: String? = null,
    val shot: Shot? = null,
    val pressed: Press? = null,
    val startedAt: Long? = null,
    val press: PressPoint? = null,
) {
    val picture: File? get() = shot?.picture
}

/** A press at [x], [y] in the page's CSS pixels, at the time [at]. */
data class PressPoint(val x: Double, val y: Double, val at: Long)

enum class StepStatus { passed, failed, notRun }

/** What a failed run left to read: the UI tree, the ViewModel trace and the app's log, each null when it couldn't be read. */
data class FailureBundle(val uiTree: File?, val trace: File?, val logs: File?)

/**
 * One run of a flow: every step, in order, the `open:` first when the flow has one. [navigationMap] is the app's
 * `getNavigationMap` after the run, when the run keeps pictures and the app answers it.
 */
data class RunResult(
    val steps: List<StepResult>,
    val durationMs: Long,
    val failure: FailureBundle?,
    val navigationMap: Map<String, Any?>? = null,
) {
    val failedStep: StepResult? get() = steps.firstOrNull { it.status == StepStatus.failed }
    val passed: Boolean get() = failedStep == null
}

/**
 * Runs flows step by step, and stops a flow at its first failure with a screenshot of that moment. Each run writes
 * into its own [dir]. With [pictures], it also keeps a picture after every step that changes the screen (a step's
 * `screenshot:` decides otherwise), never the same picture twice in a row, and on failure the UI tree, trace and log.
 */
class FlowRunner(
    private val client: ProbeCalls,
    private val dir: File,
    private val pictures: Boolean = false,
    private val seeder: Seeder? = null,
    /** The driver's last press, taken once ([WebDriver.takePress]); null for a driver that doesn't tell. */
    private val takePress: (() -> PressPoint?)? = null,
    private val log: (String) -> Unit = ::println,
) {
    private var lastBytes: ByteArray? = null
    private var lastShot: Shot? = null

    /** Runs [flow] and returns how each step went. */
    fun run(flow: Flow): RunResult {
        dir.mkdirs()
        lastBytes = null
        lastShot = null
        val started = System.currentTimeMillis()
        val steps = buildList {
            flow.open?.let { add(Flow.Step(OPEN, it)) }
            addAll(flow.steps)
        }
        val results = mutableListOf<StepResult>()
        var failed = false
        var failure: FailureBundle? = null
        for ((i, step) in steps.withIndex()) {
            if (failed) {
                results += StepResult(i, step, StepStatus.notRun)
                continue
            }
            val stepStarted = System.currentTimeMillis()
            if (step.tool == OPEN) {
                // A desktop or mobile app has no addresses: there the flow starts where the app is.
                val skipped = runCatching { client.call(Tool.navigate, mapOf("address" to step.arg)) }.exceptionOrNull()
                if (skipped != null) log("  · open ${step.arg} skipped: ${skipped.message}")
                val shot = if (skipped == null) shot(i) else null
                results += StepResult(i, step, StepStatus.passed, System.currentTimeMillis() - stepStarted, skipped?.let { "skipped: ${it.message}" }, shot, startedAt = stepStarted)
                continue
            }
            val n = if (flow.open != null) i else i + 1
            val label = "$n. ${step.name ?: step.tool}${step.arg?.let { ": ${describe(it)}" } ?: ""}"
            val pressed = press(step)
            takePress?.invoke()
            try {
                runStep(step.tool, step.arg, flow.open)
                val shot = if (step.screenshot ?: changesScreen(step.tool)) shot(i) else null
                results += StepResult(i, step, StepStatus.passed, System.currentTimeMillis() - stepStarted, shot = shot, pressed = pressed, startedAt = stepStarted, press = takePress?.invoke())
                log("  ✓ $label")
            } catch (e: Exception) {
                val took = System.currentTimeMillis() - stepStarted
                val shot = if (pictures) shot(i) else failedShot(n)
                results += StepResult(i, step, StepStatus.failed, took, e.message ?: e.toString(), shot, pressed, stepStarted, takePress?.invoke())
                log("  ✗ $label")
                log("    ${e.message}")
                shot?.let { log("    Screenshot: ${it.picture.path}") }
                if (pictures) failure = bundle()
                failed = true
            }
        }
        @Suppress("UNCHECKED_CAST")
        val map = if (pictures) runCatching { client.call(Tool.getNavigationMap, emptyMap()) as Map<String, Any?>? }.getOrNull() else null
        return RunResult(results, System.currentTimeMillis() - started, failure, map)
    }

    private fun failedShot(n: Int): Shot? = runCatching {
        File(dir, "failed-step-$n.png").also { it.writeBytes(client.call(Tool.getScreenshot, emptyMap()) as ByteArray) }
    }.getOrNull()?.let { Shot(it, null, emptyList()) }

    /**
     * The screen now and what it shows, or the previous picture when nothing changed. Null when the app can't take
     * one. The UI tree is read right after the picture, so the buttons' bounds are the ones the picture shows.
     */
    private fun shot(index: Int): Shot? {
        if (!pictures) return null
        val bytes = runCatching { client.call(Tool.getScreenshot, emptyMap()) as ByteArray }.getOrNull() ?: return null
        lastBytes?.let { if (it.contentEquals(bytes)) return lastShot }
        val file = File(dir, "step-$index.png").apply { writeBytes(bytes) }
        @Suppress("UNCHECKED_CAST")
        val tree = runCatching { client.call(Tool.dumpUiTree, emptyMap()) as Map<String, Any?>? }.getOrNull()
        val shot = Shot(file, (tree?.get("screen") as Map<*, *>?)?.get("screen") as String?, buttons(tree, pngWidth(bytes)))
        lastBytes = bytes
        lastShot = shot
        return shot
    }

    /**
     * The button [step] presses by its automation id, on the last picture before it: null for a step that presses
     * nothing, or presses a point or a text. Read before the step runs, since pressing may leave the screen.
     */
    @Suppress("UNCHECKED_CAST")
    private fun press(step: Flow.Step): Press? {
        if (!pictures || Tool.of(step.tool) !in PRESSES) return null
        val target = if (Tool.of(step.tool) == Tool.setText) (step.arg as? Map<String, Any?>)?.get("into") else step.arg
        val id = Target.from(target)?.id ?: return null
        val last = lastShot
        return Press(id, last?.screen, last?.picture, last?.buttons?.firstOrNull { it.id == id })
    }

    private fun bundle(): FailureBundle {
        val uiTree = runCatching { File(dir, "ui-tree.json").apply { writeText(pretty(client.call(Tool.dumpUiTree, emptyMap()))) } }.getOrNull()
        val trace = runCatching { File(dir, "trace.json").apply { writeText(pretty(client.call(Tool.dumpTrace, mapOf("limit" to TRACE_ENTRIES)))) } }.getOrNull()
        val logs = runCatching {
            val lines = (client.call(Tool.logs, emptyMap()) as Map<*, *>)["lines"] as List<*>
            File(dir, "logs.txt").apply { writeText(lines.joinToString("\n", postfix = "\n")) }
        }.getOrNull()
        return FailureBundle(uiTree, trace, logs)
    }

    @Suppress("UNCHECKED_CAST")
    private fun runStep(kind: String, arg: Any?, open: String?) {
        if (kind == Flow.WAIT) return Thread.sleep((arg as Number).toLong())
        if (kind == Flow.SEED) {
            val fixture = ((arg as? Map<String, Any?>)?.get("fixture") ?: arg as? String)?.toString()
                ?: throw ProbeException("seed needs a fixture: seed: { fixture: project-with-tasks }")
            val seeder = seeder ?: throw ProbeException("seed needs the web driver: run the flow with --url (501: this app can't take a seeded session yet)")
            return seeder.seed(fixture, open)
        }
        val tool = Tool.of(kind)!!
        val m = arg as? Map<String, Any?> ?: emptyMap()
        val expect = m["is"] ?: m["last"]
        val target = (Target.from(arg)?.toMap())
        val result = when (tool) {
            Tool.setText, Tool.systemSetText ->
                client.call(tool, mapOf("text" to (m["text"] ?: throw ProbeException("$kind needs text")).toString(), "target" to Target.from(m["into"])?.toMap()))
            Tool.pressKey -> client.call(tool, mapOf("key" to arg as String))
            Tool.navigate -> client.call(tool, mapOf("address" to arg as String))
            Tool.scroll -> client.call(tool, mapOf("dy" to ((m["dy"] ?: arg) as? Number ?: 400), "target" to Target.from(m["over"])?.toMap()))
            Tool.swipe, Tool.fling, Tool.drag -> client.call(tool, mapOf("from" to point(m["from"]), "to" to point(m["to"])))
            Tool.waitForElement, Tool.systemWaitFor -> client.call(tool, mapOf("target" to target, "timeoutMs" to m["timeoutMs"]))
            Tool.getState -> client.call(tool, mapOf("viewModel" to m["viewModel"]))
            Tool.waitForState -> client.call(tool, m)
            Tool.dumpTrace -> client.call(tool, mapOf("viewModel" to m["viewModel"], "limit" to m["limit"]))
            Tool.getScreenshot -> File(dir, "${arg ?: "screenshot"}.png").writeBytes(client.call(tool, emptyMap()) as ByteArray)
            Tool.getCurrentRoute, Tool.getBackStack, Tool.dumpScreenViews, Tool.dumpAnalyticsEvents, Tool.getNavigationMap,
            Tool.dumpUiTree, Tool.dumpViewModels, Tool.appInfo, Tool.logs, Tool.systemAccessStatus, Tool.systemDumpTree -> client.call(tool, emptyMap())
            Tool.systemTap, Tool.systemAssertVisible -> client.call(tool, mapOf("target" to target, "page" to m["page"]))
            else -> client.call(tool, if (target != null) mapOf("target" to target) else emptyMap())
        }
        // YAML reads on and off as booleans.
        if (tool == Tool.getState) return checkState(result as Map<String, Any?>, m)
        if (expect != null) check(tool, result as Map<String, Any?>, when (expect) { true -> "on"; false -> "off"; else -> expect.toString() })
    }

    /** The `is:` and `last:` checks a step can carry. */
    @Suppress("UNCHECKED_CAST")
    private fun check(tool: Tool, result: Map<String, Any?>, expected: String) {
        val actual: String? = when (tool) {
            Tool.getToggleState -> result["checked"] as String?
            Tool.getCurrentRoute -> (result["route"] as Map<String, Any?>?)?.get("screen") as String?
            Tool.dumpScreenViews -> (result["screenViews"] as List<Map<String, Any?>>).lastOrNull()
                ?.let { (it["params"] as Map<String, Any?>?)?.get(LoggedEvent.SCREEN_NAME) as String? }
            else -> throw ProbeException("${tool.name} has no check: `is`/`last` work on getToggleState, getCurrentRoute, dumpScreenViews and getState")
        }
        if (actual != expected) throw ProbeException("Expected $expected, got ${actual ?: "nothing"}")
    }

    /** `getState`'s check, the same fields as `waitForState` but read once: `fields`, or `field` and `is`. */
    private fun checkState(result: Map<String, Any?>, step: Map<String, Any?>) {
        val wrong = stateMismatches(result, expectedFields(step))
        if (wrong.isNotEmpty()) throw ProbeException("${result["id"]}: ${wrong.joinToString("; ")}")
    }

    private fun point(value: Any?): Map<String, Any?> = Target.from(value)?.toMap() ?: throw ProbeException("Expected a point: { id } or { x, y }")

    private fun describe(arg: Any?): String = when (arg) {
        is Map<*, *> -> arg.entries.joinToString(", ") { "${it.key}=${it.value}" }
        else -> arg.toString()
    }

    companion object {
        /** The report's name for a flow's `open:`, listed as its first step. */
        const val OPEN = "open"
        private const val TRACE_ENTRIES = 100

        private val SCREEN_CHANGING = setOf(
            Tool.tap, Tool.longPress, Tool.doubleTap, Tool.setText, Tool.scroll, Tool.swipe, Tool.fling, Tool.drag,
            Tool.pressKey, Tool.pressBack, Tool.pressHome, Tool.navigate, Tool.hideSoftKeyboard, Tool.showSoftKeyboard,
            Tool.waitForElement, Tool.waitForState, Tool.systemTap, Tool.systemSetText, Tool.systemWaitFor, Tool.systemBack,
            Tool.systemAcceptDialog, Tool.systemDismissDialog,
        )

        /** Whether the report keeps a picture after [step] by default: actions and waits do, reads and checks don't. */
        fun changesScreen(step: String): Boolean = step == Flow.SEED || step == OPEN || Tool.of(step) in SCREEN_CHANGING

        /** The tools that press a button in the app, the presses the navigation map counts. */
        private val PRESSES = setOf(Tool.tap, Tool.doubleTap, Tool.longPress, Tool.setText)

        /**
         * The navigation map's actions in a `dumpUiTree` answer, in the pixels of a picture [pictureWidth] wide. The tree
         * is in the app's own units; its `window` (web: CSS pixels, iOS: points) gives the scale. Without a `window`
         * the tree is in the picture's pixels already, as on Android and desktop. An id seen twice keeps its first place.
         */
        @Suppress("UNCHECKED_CAST")
        fun buttons(tree: Map<String, Any?>?, pictureWidth: Int?): List<Placed> {
            val nodes = (tree?.get("nodes") as List<Map<String, Any?>>?)?.mapNotNull { runCatching { UiNode.fromMap(it) }.getOrNull() } ?: return emptyList()
            val window = ((tree["window"] as Map<String, Any?>?)?.get("width") as Number?)?.toDouble()
            val k = if (pictureWidth != null && window != null && window > 0) pictureWidth / window else 1.0
            return nodes.filter { it.isAction() }.distinctBy { it.id }.map {
                Placed(it.id!!, (it.x * k).roundToInt(), (it.y * k).roundToInt(), (it.width * k).roundToInt(), (it.height * k).roundToInt())
            }
        }

        /** A PNG's width in pixels, from its header; null for anything else. */
        fun pngWidth(bytes: ByteArray): Int? {
            if (bytes.size < 24 || bytes[0] != 0x89.toByte() || bytes[1] != 'P'.code.toByte()) return null
            return (16..19).fold(0) { w, i -> (w shl 8) or (bytes[i].toInt() and 0xff) }
        }
    }
}
