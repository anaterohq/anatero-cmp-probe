package com.anatero.cmp.probe.cli

import java.io.File
import java.time.Instant
import kotlin.math.roundToInt

enum class CaseStatus { passed, failed, flaky, skipped }

/**
 * One case of a run: a flow at one size. [run] is the attempt that counts (the passing one for a flaky case), null
 * when it was skipped. [size] is null when the flow ran against an app probe can't resize (desktop), or was skipped.
 */
data class CaseResult(
    val file: File,
    val flow: Flow,
    val size: Size?,
    val status: CaseStatus,
    val attempts: Int,
    val run: RunResult?,
    val video: File? = null,
    /** When [video]'s first frame was taken: each step's moments in it are counted from here. */
    val videoStartedAt: Long? = null,
) {
    /** What went wrong, for the summary. */
    val problem: String?
        get() = run?.failedStep?.takeIf { status == CaseStatus.failed }?.let {
            val n = if (flow.open != null) it.index else it.index + 1
            "${flow.name}${size?.let { s -> " (${s.name})" } ?: ""}, step $n (${it.step.tool}): ${it.message}"
        }
}

/** The version of `report.json`'s shape. 2 added the navigation map: `screens`, and each step's `buttons` and `pressed`. */
const val REPORT_VERSION = 2

/** probe's own version, from the jar. */
val probeVersion: String get() = CaseResult::class.java.`package`?.implementationVersion ?: "dev"

/** Writes `report.json`: every case, every step, and the pictures, trees, traces, logs and videos it names, relative to [dir]. */
fun writeReport(dir: File, startedAt: Instant, finishedAt: Instant, cases: List<CaseResult>): File =
    File(dir, "report.json").apply {
        dir.mkdirs()
        writeText(pretty(reportMap(dir, startedAt, finishedAt, cases)) + "\n")
    }

fun reportMap(dir: File, startedAt: Instant, finishedAt: Instant, cases: List<CaseResult>): Map<String, Any?> = mapOf(
    "version" to REPORT_VERSION,
    "probe" to probeVersion,
    "startedAt" to startedAt.toString(),
    "finishedAt" to finishedAt.toString(),
    "flows" to cases.map { caseMap(dir, it) },
    "screens" to screensMap(dir, cases),
)

private fun File.under(dir: File): String = relativeTo(dir).invariantSeparatorsPath

private fun Placed.bounds(): Map<String, Any?> = mapOf("x" to x, "y" to y, "width" to width, "height" to height)

/**
 * The navigation map of the run, per size: every screen the app declared or showed, whether a flow reached it, and its
 * buttons, each with where it is on the screen's `picture` (the one of its pictures that shows the most buttons) and
 * the flows that pressed it. A button seen only elsewhere, or pressed where no picture showed it, has null bounds.
 */
@Suppress("UNCHECKED_CAST")
fun screensMap(dir: File, cases: List<CaseResult>): List<Map<String, Any?>> {
    class Seen(val size: String?, val screen: String) {
        var address: String? = null
        var visited = false
        var shot: Shot? = null
        val ids = LinkedHashSet<String>()
        val pressedBy = linkedMapOf<String, LinkedHashSet<String>>()
    }
    val all = linkedMapOf<Pair<String?, String>, Seen>()
    fun seen(size: String?, screen: String) = all.getOrPut(size to screen) { Seen(size, screen) }

    for (c in cases) {
        val run = c.run ?: continue
        val size = c.size?.name
        (run.navigationMap?.get("screens") as List<Map<String, Any?>>?)?.forEach { s ->
            val e = seen(size, s["screen"] as String? ?: return@forEach)
            e.address = e.address ?: s["address"] as String?
            if (s["visited"] == true) e.visited = true
            (s["actions"] as List<Map<String, Any?>>?)?.forEach { a -> (a["id"] as String?)?.let(e.ids::add) }
        }
        for (step in run.steps) {
            val shot = step.shot
            if (shot?.screen != null) {
                val e = seen(size, shot.screen)
                e.visited = true
                if (shot.buttons.size > (e.shot?.buttons?.size ?: -1)) e.shot = shot
                shot.buttons.forEach { b -> e.ids += b.id }
            }
            val p = step.pressed
            if (p?.screen != null) {
                val e = seen(size, p.screen)
                e.ids += p.id
                e.pressedBy.getOrPut(p.id) { LinkedHashSet() } += relativePath(c.file)
            }
        }
    }
    return all.values.map { s ->
        mapOf(
            "size" to s.size,
            "screen" to s.screen,
            "address" to s.address,
            "visited" to s.visited,
            "picture" to s.shot?.picture?.under(dir),
            "buttons" to s.ids.map { id ->
                mapOf(
                    "id" to id,
                    "bounds" to s.shot?.buttons?.firstOrNull { it.id == id }?.bounds(),
                    "pressedBy" to s.pressedBy[id]?.toList().orEmpty(),
                )
            },
        )
    }
}

private fun caseMap(dir: File, c: CaseResult): Map<String, Any?> {
    fun rel(f: File?): String? = f?.under(dir)
    val listed = HashSet<File>()
    fun inVideo(at: Long?): Long? = c.videoStartedAt?.takeIf { c.video != null }?.let { start -> at?.let { (it - start).coerceAtLeast(0) } }
    val steps = c.run?.steps ?: buildList {
        c.flow.open?.let { add(StepResult(0, Flow.Step(FlowRunner.OPEN, it), StepStatus.notRun)) }
        c.flow.steps.forEach { add(StepResult(this.size, it, StepStatus.notRun)) }
    }
    return mapOf(
        "file" to relativePath(c.file),
        "name" to c.flow.name,
        "task" to c.flow.task,
        "size" to c.size?.name,
        "width" to c.size?.width,
        "height" to c.size?.height,
        "status" to c.status,
        "attempts" to c.attempts,
        "durationMs" to (c.run?.durationMs ?: 0L),
        "failedStep" to c.run?.failedStep?.index,
        "video" to rel(c.video),
        "steps" to steps.map { s ->
            mapOf(
                "index" to s.index,
                "name" to s.step.name,
                "tool" to s.step.tool,
                "args" to stepArgs(s.step),
                "status" to s.status,
                "durationMs" to s.durationMs,
                "message" to s.message,
                "picture" to rel(s.picture),
                "screen" to s.shot?.screen,
                // A picture's buttons are listed once, on the first step that kept it.
                "buttons" to s.shot?.takeIf { listed.add(it.picture) }?.buttons?.map { it.toMap() },
                "pressed" to s.pressed?.let { p ->
                    mapOf("id" to p.id, "screen" to p.screen, "picture" to rel(p.picture), "bounds" to p.bounds?.bounds())
                },
                "videoMs" to inVideo(s.startedAt),
                "press" to s.press?.let { p -> mapOf("x" to p.x.roundToInt(), "y" to p.y.roundToInt(), "videoMs" to inVideo(p.at)) },
            )
        },
        "navigationMap" to c.run?.navigationMap,
        "failure" to c.run?.failure?.takeIf { c.status == CaseStatus.failed }?.let {
            mapOf("uiTree" to rel(it.uiTree), "trace" to rel(it.trace), "logs" to rel(it.logs))
        },
    )
}

/** A step's argument as an object: a map as written, `open:` as `address`, anything else as `value`. */
@Suppress("UNCHECKED_CAST")
fun stepArgs(step: Flow.Step): Map<String, Any?> = when (val a = step.arg) {
    null -> emptyMap()
    is Map<*, *> -> a as Map<String, Any?>
    else -> mapOf((if (step.tool == FlowRunner.OPEN) "address" else "value") to a)
}

/** The flow file's path from the working folder, or as given when it is elsewhere. */
fun relativePath(file: File): String {
    val here = File("").absoluteFile
    val f = file.absoluteFile.normalize()
    return if (f.startsWith(here)) f.relativeTo(here).invariantSeparatorsPath else file.invariantSeparatorsPath
}

/** `probe/flows/tasks/create.yaml` → `tasks-create`: the path under `probe/flows`, or the file's name elsewhere. */
fun flowSlug(file: File): String {
    val path = file.invariantSeparatorsPath
    val under = if ("probe/flows/" in path) path.substringAfterLast("probe/flows/") else file.name
    return under.substringBeforeLast('.').replace('/', '-')
}
