package com.anatero.cmp.probe

import com.anatero.cmp.automationcontext.AutomationIdListener
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.writeJson

/**
 * On the web the app can't serve anything, so it writes what it reports into `globalThis.__anateroProbe`, where the
 * probe CLI reads it through the browser: the app, its screens, the back stack, analytics events, and where each
 * automation id is. Only debug builds have this artifact, so release pages never carry it.
 */
internal actual fun startPlatform(app: ProbeApp, state: ProbeState) {
    createRegistry(
        writeJson(mapOf("name" to app.name, "version" to app.version, "homeAddress" to app.homeAddress, "platform" to "web")),
        clear = { state.clearEvents(); published(state) },
        back = app.onBack ?: {},
        home = app.onHome ?: {},
        hasBack = app.onBack != null,
        hasHome = app.onHome != null,
        viewModels = { writeJson(mapOf("viewModels" to state.viewModels { viewModels() })) },
        state = { which -> answer { state.viewModels { stateOf(which) } } },
        trace = { since, limit, which -> answer { state.viewModels { trace(since.toLong(), limit, which) } } },
    )
}

internal actual fun published(state: ProbeState) {
    if (!hasRegistry()) return
    setField("screens", writeJson(state.screens.map { it.toMap() }))
    setField("backStack", writeJson(state.backStack.map { it.toMap() }))
    setField("events", writeJson(state.events().map { it.toMap() }))
    setField("logs", writeJson(state.logs()))
}

/** A tool's answer as JSON, or `{"error": …}` for the CLI to report. */
private fun answer(block: () -> Any?): String = try {
    writeJson(block())
} catch (e: ProbeException) {
    writeJson(mapOf("error" to e.message))
}

private fun hasRegistry(): Boolean = js("typeof globalThis.__anateroProbe === 'object' && globalThis.__anateroProbe !== null")

private fun createRegistry(
    app: String,
    clear: () -> Unit,
    back: () -> Unit,
    home: () -> Unit,
    hasBack: Boolean,
    hasHome: Boolean,
    viewModels: () -> String,
    state: (String?) -> String,
    trace: (Int, Int, String?) -> String,
): Unit = js(
    """{
      globalThis.__anateroProbe = {
        app: JSON.parse(app), screens: [], backStack: [], events: [], logs: [], ids: {},
        clear: () => clear(),
        back: hasBack ? () => back() : null,
        home: hasHome ? () => home() : null,
        viewModels: () => viewModels(),
        state: (which) => state(which ?? null),
        trace: (since, limit, which) => trace(since, limit, which ?? null),
      };
    }""",
)

private fun setField(key: String, json: String): Unit = js("{ globalThis.__anateroProbe[key] = JSON.parse(json); }")

private fun setId(id: String, x: Double, y: Double, width: Double, height: Double): Unit =
    js("{ globalThis.__anateroProbe.ids[id] = { x: x, y: y, width: width, height: height }; }")

private fun removeId(id: String): Unit = js("{ delete globalThis.__anateroProbe.ids[id]; }")

/** Each automation id's bounds go into the page's `__anateroProbe.ids`, where the probe CLI matches them to the screen. */
internal actual fun platformIdListener(): AutomationIdListener? = AutomationIdListener { id, bounds ->
    if (!hasRegistry()) return@AutomationIdListener
    if (bounds == null) removeId(id)
    else setId(id, bounds.left.toDouble(), bounds.top.toDouble(), bounds.width.toDouble(), bounds.height.toDouble())
}
