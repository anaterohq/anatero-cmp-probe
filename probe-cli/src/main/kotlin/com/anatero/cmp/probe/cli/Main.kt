package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Tool
import com.anatero.cmp.probe.model.UiNode
import com.anatero.cmp.probe.model.waitForState
import com.anatero.cmp.probe.model.writeJson
import java.io.File
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlin.system.exitProcess

private val USAGE = """probe: see and drive a running app: Compose Multiplatform, SwiftUI and UIKit on iOS, or a web app with @anatero/probe-web.

Web: start the driver (it keeps running; put it in the background), then call tools on port 4250:
  probe web --url http://localhost:8080 [--port 4250] [--locale en-US] [--size 1280x800] [--headed] [--video DIR] [--dom]
--dom reads a web page's own elements (data-testid as ids) even without @anatero/probe-web in it.
--host-rules "MAP * ~NOTFOUND, EXCLUDE localhost" is Chromium's --host-resolver-rules, for web and run-flow: the run
reaches only the hosts it needs, so analytics never sees it.
Desktop: run the app's debug build with com.anatero.cmp:probe, then call tools with --port 4251.
Android: run the app's debug build, then call tools with --serial <device> (adb devices): probe forwards a port itself.

iOS (a Mac with Xcode): start the runner on a simulator (it keeps running), then call tools on port 4250:
  probe ios --app <bundle id | path/to/App.app> [--device <simulator name or UDID>] [--port 4250] [--app-port 4252]

  probe <tool> [<target>] [options]     every tool below
  probe watch                           prints screens, analytics events and ViewModel changes as they happen
  probe run-flow <file.yaml>… [--out probe/out] [--url <address>] [--sizes wide,phone] [--report DIR]
               [--server <test server>] [--parallel N] [--retry N]
               [--ios <bundle id | App.app> [--device <simulator>]]

A target is --id ID (an automation id), --role R --name N (exact), --text T (contained), --index I, or --x X --y Y.
Options: setText/systemSetText take the text first (probe setText "ada@example.com" --id email_text_field),
pressKey the key, navigate the address, scroll --dy, swipe/fling/drag --from and --to (an id, or x,y),
waitForElement --timeout ms, system tools --page (index or part of its address), getScreenshot -o file.png,
dumpUiTree --json, getState, waitForState and dumpTrace a ViewModel (an id or class name),
waitForState --field path --is value --timeout ms, dumpTrace --since seq --limit n.
Every command takes --port P (default 4250), or --serial S for an Android device (--port is then the app's, default 4251).

run-flow: --sizes wide,phone (each flow at each of its own sizes; --size WxH for one size), --parallel N cases at once,
--retry N times a failed case (passing on a retry is flaky), --server URL for seed steps, --report DIR for report.json,
pictures, failure details and videos. --ios runs every case on the iOS simulator, one by one, each from a fresh
launch (and a fresh install when given the .app).

Tools:
""" + Tool.entries.joinToString("\n") { "  %-20s %s".format(it.name, it.summary) }

fun main(args: Array<String>) {
    allowHostHeader()
    val a = Args(args.toList())
    try {
        when (a.command) {
            null, "help", "-h", "--help" -> println(USAGE)
            "web" -> web(a)
            "ios" -> ios(a)
            "run-flow" -> exitProcess(runFlows(a))
            "watch" -> watch(a)
            else -> tool(a)
        }
    } catch (e: ProbeException) {
        System.err.println("probe: ${e.message}")
        exitProcess(1)
    }
}

private fun web(a: Args) {
    val url = a.option("url") ?: throw ProbeException("probe web needs --url, the app's address")
    val driver = openDriver(a, url)
    val server = ProbeServer(driver::run, a.port(), probeTokenForPort(a.port(), fresh = true))
    server.start()
    Runtime.getRuntime().addShutdownHook(Thread { server.close(); driver.close() })
    println("probe: driving $url on http://127.0.0.1:${server.port}. Stop with Ctrl+C.")
    Thread.currentThread().join()
}

private fun ios(a: Args) {
    val app = IosApp.of(a.option("app") ?: a.positional.firstOrNull() ?: throw ProbeException("probe ios needs --app, the app's bundle id or its built .app"))
    val runner = iosRunner(a, app).start()
    println("probe: driving ${app.bundleId} on ${runner.simulator.name}, on http://127.0.0.1:${runner.port}. Stop with Ctrl+C.")
    Thread.currentThread().join()
}

private fun iosRunner(a: Args, app: IosApp) =
    IosRunner(app, a.option("device"), a.port(), a.option("app-port")?.toInt() ?: IosRunner.DEFAULT_APP_PORT)

private fun openDriver(a: Args, url: String, size: Size = Size.parse(a.option("size") ?: "wide"), video: Path? = a.option("video")?.let { Path.of(it) }): WebDriver =
    WebDriver(baseUrl = url, locale = a.option("locale") ?: "en-US", width = size.width, height = size.height, headed = a.flag("headed"), videoDir = video, dom = a.flag("dom"), hostRules = a.option("host-rules"))

private fun tool(a: Args) {
    val tool = Tool.of(a.command!!) ?: throw ProbeException("Unknown command `${a.command}`. Run `probe help`.")
    val first = a.positional.firstOrNull()
    val body = buildMap<String, Any?> {
        a.target()?.let { put("target", it) }
        when (tool) {
            Tool.setText, Tool.systemSetText -> put("text", first ?: throw ProbeException("${tool.name} needs the text: probe ${tool.name} \"…\" --id …"))
            Tool.pressKey -> put("key", first ?: throw ProbeException("pressKey needs a key, like Enter"))
            Tool.navigate -> put("address", first ?: throw ProbeException("navigate needs an address, like /projects"))
            Tool.getState -> (first ?: a.option("viewModel"))?.let { put("viewModel", it) }
            Tool.waitForState -> {
                (first ?: a.option("viewModel"))?.let { put("viewModel", it) }
                a.option("field")?.let { put("field", it) }
                put("is", a.option("is") ?: throw ProbeException("waitForState needs --is, and --field for one field: probe waitForState HomeViewModel --field busy --is false"))
            }
            Tool.dumpTrace -> {
                a.option("since")?.let { put("since", it.toLong()) }
                a.option("limit")?.let { put("limit", it.toInt()) }
                (first ?: a.option("viewModel"))?.let { put("viewModel", it) }
            }
            Tool.scroll -> a.option("dy")?.let { put("dy", it.toDouble()) }
            Tool.swipe, Tool.fling, Tool.drag -> {
                put("from", a.point("from") ?: throw ProbeException("${tool.name} needs --from (an id, or x,y)"))
                put("to", a.point("to") ?: throw ProbeException("${tool.name} needs --to (an id, or x,y)"))
            }
            else -> {}
        }
        a.option("timeout")?.let { put("timeoutMs", it.toLong()) }
        a.option("page")?.let { put("page", it.toIntOrNull() ?: it) }
    }
    val result = a.client().call(tool, body)
    when {
        result is ByteArray -> File(a.option("o") ?: "screenshot.png").also { it.writeBytes(result) }.let { println(it.path) }
        tool == Tool.dumpUiTree && !a.flag("json") -> printTree(result)
        else -> println(pretty(result))
    }
}

@Suppress("UNCHECKED_CAST")
private fun printTree(result: Any?) {
    val m = result as Map<String, Any?>
    (m["screen"] as Map<String, Any?>?)?.let { println("screen: ${it["screen"]}${it["address"]?.let { a -> " ($a)" } ?: ""}") }
    (m["nodes"] as List<Map<String, Any?>>).map(UiNode::fromMap).forEach { n ->
        println("%3d  %-64s  @%d,%d %dx%d%s".format(n.index, n.label(), n.x.toInt(), n.y.toInt(), n.width.toInt(), n.height.toInt(), if (n.focused) "  (focused)" else ""))
    }
}

/** Polls the app and prints what changed: the current screen, each analytics event, sent or dropped, and the ViewModels' trace. */
@Suppress("UNCHECKED_CAST")
private fun watch(a: Args) {
    val client = a.client()
    var route: Any? = Unit
    var seen = 0
    var since = -1L
    var traces = true
    println("probe: watching ${a.option("serial") ?: "127.0.0.1:${a.port()}"}. Stop with Ctrl+C.")
    while (true) {
        val now = (client.call(Tool.getCurrentRoute, emptyMap()) as Map<String, Any?>)["route"]
        if (now != route) {
            route = now
            println("→ screen: ${(now as Map<String, Any?>?)?.let { "${it["screen"]} ${it["address"] ?: ""}" } ?: "(none reported)"}")
        }
        val events = (client.call(Tool.dumpAnalyticsEvents, emptyMap()) as Map<String, Any?>)["events"] as List<Map<String, Any?>>
        if (events.size < seen) seen = 0
        events.drop(seen).forEach { e -> println("  ${if (e["sent"] == true) "sent   " else "dropped"} ${e["name"]} ${writeJson(e["params"])}") }
        seen = events.size
        if (traces) {
            val trace = runCatching { client.call(Tool.dumpTrace, mapOf("since" to since)) as Map<String, Any?> }
                .onFailure { println("  (no ViewModel trace: ${it.message})"); traces = false }.getOrNull()
            trace?.let {
                (it["entries"] as List<Map<String, Any?>>).filter { e -> e["kind"] != "screen" }.forEach { e -> println("  ${traceLine(e)}") }
                since = (it["next"] as Number).toLong()
            }
        }
        Thread.sleep(400)
    }
}

/** One trace entry, for people: `HomeViewModel#1 state projects.refreshing: false → true`. */
@Suppress("UNCHECKED_CAST")
internal fun traceLine(e: Map<String, Any?>): String {
    val head = "${e["viewModel"] ?: e["screen"]} ${e["kind"]}"
    val changes = e["changes"] as Map<String, Map<String, Any?>>?
    return when {
        changes != null -> head + changes.entries.joinToString(";", " ") { (k, v) -> " $k: ${v["from"]} → ${v["to"]}" }
        e["detail"] != null -> "$head (${e["detail"]})"
        else -> head
    }
}

/**
 * Runs every flow at each of its sizes, a case each. With --url every case gets a browser of its own, so storage and
 * state never leak between cases and they can run side by side; against a desktop app (--port) they run one by one.
 */
private fun runFlows(a: Args): Int {
    val files = a.positional.map(::File).ifEmpty { throw ProbeException("run-flow needs one or more .yaml files") }
    files.filterNot { it.isFile }.firstOrNull()?.let { throw ProbeException("No flow at ${it.path}") }
    val flows = files.map { it to Flow.load(it) }
    val url = a.option("url")
    val ios = a.option("ios")?.let { IosApp.of(it) }
    if (ios != null && url != null) throw ProbeException("run-flow takes --url (web) or --ios, not both")
    val server = a.option("server")
    if (server == null && flows.any { it.second.seeds }) throw ProbeException("A flow seeds data: run-flow needs --server <url>, the test server's address")
    val report = a.option("report")?.let(::File)
    val out = report ?: File(a.option("out") ?: "probe/out")
    val retries = a.option("retry")?.toInt() ?: 0
    val parallel = if (url == null) 1 else (a.option("parallel")?.toInt() ?: 1).coerceAtLeast(1)
    val sizes = a.option("size")?.let { listOf(Size.parse(it)) } ?: (a.option("sizes") ?: Size.WIDE.name).split(',').map(Size::parse)
    val explicit = a.option("size") != null

    class Case(val index: Int, val file: File, val flow: Flow, val size: Size?)
    val cases = mutableListOf<Case>()
    val skipped = mutableListOf<CaseResult>()
    flows.forEach { (file, flow) ->
        val at = if (url == null) listOf(null) else sizes.filter { explicit || !it.named || it.name in flow.sizes }
        if (at.isEmpty()) skipped += CaseResult(file, flow, null, CaseStatus.skipped, 0, null)
        at.forEach { cases += Case(cases.size, file, flow, it) }
    }
    val sizeDirs = cases.mapNotNull { it.size }.distinct().size > 1
    val iosRunner = ios?.let { iosRunner(a, it).start() }

    fun runCase(case: Case): CaseResult {
        val lines = mutableListOf<String>()
        val dir = when {
            report != null -> File(report, "${flowSlug(case.file)}/${case.size?.name ?: "app"}")
            sizeDirs -> File(out, "${case.file.nameWithoutExtension}/${case.size!!.name}")
            else -> File(out, case.file.nameWithoutExtension)
        }
        lines += "▶ ${case.flow.name} (${case.file.name}${case.size?.let { ", ${it.name}" } ?: ""})"
        var attempt = 0
        var result: RunResult
        var video: File? = null
        var videoStartedAt: Long? = null
        while (true) {
            attempt++
            if (attempt > 1) lines += "  ↻ attempt $attempt"
            if (report != null) dir.deleteRecursively()
            val videoDir = if (report != null) File(dir, ".video") else File(out, "video")
            val driver = if (url != null && case.size != null) openDriver(a, url, case.size, videoDir.toPath()) else null
            val token = randomProbeToken()
            val probe = driver?.let { ProbeServer(it::run, 0, token).also(ProbeServer::start) }
            try {
                val seeder = if (driver != null && server != null) {
                    val seeds = SeedServer(server)
                    Seeder { fixture, open -> seeds.seed(fixture).let { driver.seed(it.storage, it.cookies, it.open ?: open) } }
                } else null
                iosRunner?.relaunch()
                result = FlowRunner(probe?.let { ProbeClient(it.port, token) } ?: a.client(), dir, pictures = report != null, seeder = seeder, takePress = driver?.let { it::takePress }, log = { lines += it }).run(case.flow)
            } finally {
                probe?.close()
                driver?.close()
            }
            val recorded = driver?.videoPath()?.toFile()
            val last = result.passed || attempt > retries
            if (report != null) {
                // Every case keeps the video of the attempt that counts, passing or not: a person watches what was tested.
                if (last && recorded?.isFile == true) {
                    video = File(dir, "video.webm").takeIf { recorded.renameTo(it) }
                    videoStartedAt = driver.videoStartedAt
                }
                File(dir, ".video").deleteRecursively()
            } else if (recorded != null) {
                lines += "  Video: $recorded"
            }
            if (last) break
        }
        val status = when {
            !result.passed -> CaseStatus.failed
            attempt > 1 -> CaseStatus.flaky
            else -> CaseStatus.passed
        }
        synchronized(System.out) { lines.forEach(::println) }
        return CaseResult(case.file, case.flow, case.size, status, attempt, result, video, videoStartedAt)
    }

    val started = Instant.now()
    val pool = Executors.newFixedThreadPool(parallel)
    val results = try {
        cases.map { case -> pool.submit<CaseResult> { runCase(case) } }.map { future ->
            try {
                future.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    } finally {
        pool.shutdownNow()
        iosRunner?.close()
    }
    val finished = Instant.now()
    val all = (results + skipped).sortedBy { r -> files.indexOf(r.file) * 1000 + (sizes.indexOf(r.size).takeIf { it >= 0 } ?: 0) }
    skipped.forEach { println("· ${it.flow.name} (${it.file.name}) skipped: it runs at ${it.flow.sizes.joinToString()}, not ${sizes.joinToString { s -> s.name }}") }
    report?.let { println("Report: ${writeReport(it, started, finished, all).path}") }

    println()
    val failed = all.filter { it.status == CaseStatus.failed }
    val flaky = all.count { it.status == CaseStatus.flaky }
    val ran = all.count { it.status != CaseStatus.skipped }
    val notes = listOfNotNull(flaky.takeIf { it > 0 }?.let { "$it flaky" }, skipped.size.takeIf { it > 0 }?.let { "$it skipped" }).joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }
    return if (failed.isEmpty()) {
        println("All $ran case(s) passed$notes. Screenshots in ${out.path}")
        0
    } else {
        println("${failed.size} of $ran case(s) failed$notes:")
        failed.forEach { println("  - ${it.problem}") }
        1
    }
}

/** JSON, indented, for people. */
internal fun pretty(value: Any?, indent: String = ""): String = when (value) {
    is Map<*, *> -> if (value.isEmpty()) "{}" else value.entries.joinToString(",\n", "{\n", "\n$indent}") { (k, v) -> "$indent  ${writeJson(k.toString())}: ${pretty(v, "$indent  ")}" }
    is List<*> -> if (value.isEmpty()) "[]" else value.joinToString(",\n", "[\n", "\n$indent]") { "$indent  ${pretty(it, "$indent  ")}" }
    else -> writeJson(value)
}

/** `command positional… --option value --flag`. */
private class Args(val raw: List<String>) {
    val command: String? = raw.firstOrNull()?.takeUnless { it.startsWith("-") }
    private val options = mutableMapOf<String, String>()
    private val flags = mutableSetOf<String>()
    val positional = mutableListOf<String>()

    init {
        val rest = if (command != null) raw.drop(1) else raw
        var i = 0
        while (i < rest.size) {
            val arg = rest[i]
            if (arg.startsWith("-") && arg.length > 1 && !arg[1].isDigit()) {
                val key = arg.trimStart('-')
                val next = rest.getOrNull(i + 1)
                if (next != null && key !in BOOLEAN && !(next.startsWith("--"))) { options[key] = next; i++ } else flags += key
            } else {
                positional += arg
            }
            i++
        }
    }

    fun option(key: String) = options[key]
    fun flag(key: String) = key in flags
    fun port() = option("port")?.toInt() ?: 4250

    /** The app's probe: on --port, or on an Android device's own port through adb with --serial. */
    fun client(): ProbeCalls = connect(port(), option("serial"), option("port")?.toInt())

    fun target(): Map<String, Any?>? = mapOf(
        "id" to option("id"), "role" to option("role"), "name" to option("name"), "text" to option("text"),
        "index" to option("index")?.toInt(), "x" to option("x")?.toDouble(), "y" to option("y")?.toDouble(),
    ).filterValues { it != null }.takeIf { it.isNotEmpty() }

    /** `--from 120,300` or `--from settings_screen_volume_slider`. */
    fun point(key: String): Map<String, Any?>? = option(key)?.let { v ->
        val xy = v.split(',').mapNotNull { it.trim().toDoubleOrNull() }
        if (xy.size == 2) mapOf("x" to xy[0], "y" to xy[1]) else mapOf("id" to v)
    }

    private companion object {
        val BOOLEAN = setOf("headed", "json", "dom")
    }
}
