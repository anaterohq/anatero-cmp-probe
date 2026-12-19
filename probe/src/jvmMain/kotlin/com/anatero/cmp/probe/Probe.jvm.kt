package com.anatero.cmp.probe

import com.anatero.cmp.probe.model.PROBE_TOKEN_VARIABLE
import com.anatero.cmp.probe.model.probeRefusal
import com.anatero.cmp.probe.model.probeTokenFile
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Tool
import com.anatero.cmp.probe.model.UnsupportedTool
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.BindException
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * On desktop the app answers probe's HTTP calls itself, on 127.0.0.1 only, and only the CLI's ([probeRefusal]): the
 * token is [desktopToken].
 */
internal actual fun startPlatform(app: ProbeApp, state: ProbeState) {
    val server = try {
        HttpServer.create(InetSocketAddress("127.0.0.1", app.port), 0)
    } catch (e: BindException) {
        // Never take the app down, and never move to another port silently: the CLI would look in the wrong place.
        System.getLogger("probe").log(System.Logger.Level.WARNING, "port ${app.port} is taken, so probe is off for this run. Close what holds it, or pick another port in ProbeApp.")
        return
    }
    val tools = DesktopTools(state, DesktopDriver(state.host))
    Tool.entries.forEach { tool -> server.createContext(tool.path) { ex -> tools.handle(tool, ex) } }
    // One call at a time: input and reading both go through the window.
    server.executor = Executors.newSingleThreadExecutor { r -> Thread(r, "probe").apply { isDaemon = true } }
    server.start()
    state.addLog("probe: listening on http://127.0.0.1:${app.port}")
    System.getLogger("probe").log(System.Logger.Level.INFO, "listening on http://127.0.0.1:${app.port}")
}

internal actual fun published(state: ProbeState) {}

/**
 * This run's token: [PROBE_TOKEN_VARIABLE] when the app was started with it, else the one the CLI keeps in
 * [probeTokenFile], read again on every call so a new one takes effect at once. Null when there is neither.
 */
internal fun desktopToken(port: Int): String? =
    System.getenv(PROBE_TOKEN_VARIABLE)?.takeIf { it.isNotEmpty() }
        ?: runCatching { File(probeTokenFile(System.getProperty("user.home"), port)).readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

private class DesktopTools(state: ProbeState, private val desktop: DesktopDriver) : ComposeTools(state, desktop) {

    private val systemWindows = SystemWindows()


    fun handle(tool: Tool, ex: HttpExchange) {
        try {
            val body = ex.requestBody.readAllBytes().decodeToString()
            val answer = refusal(ex.requestHeaders::getFirst, desktopToken(app.port)) ?: answer(tool, ex.requestMethod, body)
            ex.responseHeaders.add("Content-Type", answer.contentType)
            ex.sendResponseHeaders(answer.status, answer.body.size.toLong())
            ex.responseBody.use { it.write(answer.body) }
        } finally {
            ex.close()
        }
    }

    override fun platformTool(tool: Tool, body: Map<String, Any?>): Any? = when (tool) {
        Tool.appInfo -> mapOf("name" to app.name, "version" to app.version, "platform" to "desktop", "port" to app.port, "homeAddress" to app.homeAddress, "composeRoots" to desktop.rootCount(), "rootsFoundThrough" to desktop.rootsDiagnosis())
        Tool.showSoftKeyboard -> driver.requestFocus(driver.reach(target(tool, body))).let { mapOf("softKeyboard" to false, "focused" to true, "note" to "A desktop has no soft keyboard: the field has the focus") }
        Tool.hideSoftKeyboard -> driver.pressKey("Escape").let { mapOf("softKeyboard" to false) }
        Tool.navigate -> throw UnsupportedTool(tool, "desktop", "a desktop app has no addresses. Use pressHome, or tap through the screens")
        Tool.pressBack -> appAction(app.onBack, "onBack")
        Tool.pressHome -> appAction(app.onHome, "onHome")

        Tool.systemAccessStatus, Tool.armSystemAccess, Tool.disarmSystemAccess -> mapOf(
            "platform" to "desktop",
            "armed" to true,
            "reaches" to listOf("the app's own AWT windows and Swing dialogs, through Java's accessibility"),
            "note" to "Desktop dialogs never close by themselves, so there's nothing to arm. The OS's own dialogs and native (Nucleus) windows other than the app's can't be reached.",
            "windows" to systemWindows.list(),
        )
        Tool.systemDumpTree -> mapOf("windows" to systemWindows.dump())
        Tool.systemTap -> systemWindows.tap(target(tool, body)).let { settle(); null }
        Tool.systemSetText -> systemWindows.setText(target(tool, body), body["text"] as String? ?: throw ProbeException("systemSetText needs text")).let { null }
        Tool.systemWaitFor, Tool.systemAssertVisible -> mapOf("element" to systemWindows.waitFor(target(tool, body), if (tool == Tool.systemWaitFor) timeout(body, 10_000) else 0))
        Tool.systemBack -> driver.pressKey("Escape").let { null }
        Tool.systemAcceptDialog, Tool.systemDismissDialog -> systemWindows.answerDialog(accept = tool == Tool.systemAcceptDialog).let { null }
        else -> throw UnsupportedTool(tool, "desktop", "not built")
    }
}

/** Test tags carry the ids here, read from the semantics tree: no listener needed. */
internal actual fun platformIdListener(): com.anatero.cmp.automationcontext.AutomationIdListener? = null
