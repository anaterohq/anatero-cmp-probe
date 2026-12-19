package com.anatero.cmp.probe

import androidx.compose.ui.geometry.Offset
import com.anatero.cmp.probe.model.LoggedEvent
import com.anatero.cmp.probe.model.PROBE_REFUSED_STATUS
import com.anatero.cmp.probe.model.PROBE_TOKEN_HEADER
import com.anatero.cmp.probe.model.probeRefusal
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.Target
import com.anatero.cmp.probe.model.Tool
import com.anatero.cmp.probe.model.UnsupportedTool
import com.anatero.cmp.probe.model.expectedFields
import com.anatero.cmp.probe.model.parseJsonObject
import com.anatero.cmp.probe.model.waitForState
import com.anatero.cmp.probe.model.writeJson

/** An answer to one call: its status and its body, JSON or a PNG. */
internal class ToolAnswer(val status: Int, val body: ByteArray, val contentType: String)

/**
 * Probe's tools over a [ComposeDriver], as the app's own server answers them on desktop and Android. What reads and
 * acts on Compose is shared; what lies outside it (Back, Home, the keyboard, other windows) is each platform's.
 */
internal abstract class ComposeTools(protected val state: ProbeState, protected val driver: ComposeDriver) {

    protected val app: ProbeApp get() = state.app


    /** The tools only this platform answers: [Tool.appInfo], navigation, the keyboard and everything outside the app. */
    protected abstract fun platformTool(tool: Tool, body: Map<String, Any?>): Any?

    /**
     * The answer that refuses a call ([probeRefusal]), or null when it may be answered. [header] reads one of its
     * headers, null when missing; [token] is this run's, null when there is none.
     */
    fun refusal(header: (String) -> String?, token: String?): ToolAnswer? =
        probeRefusal(app.port, header("Host"), header("Origin"), header(PROBE_TOKEN_HEADER), token)
            ?.let { json(PROBE_REFUSED_STATUS, mapOf("error" to it)) }

    /** Answers one HTTP call: [method] and [body] as they came. Never throws. */
    fun answer(tool: Tool, method: String, body: String): ToolAnswer = try {
        if (method != tool.method) json(405, mapOf("error" to "Use ${tool.method} for ${tool.path}"))
        else when (val result = run(tool, parseJsonObject(body))) {
            is ByteArray -> ToolAnswer(200, result, "image/png")
            else -> json(200, result ?: mapOf("ok" to true))
        }
    } catch (e: ProbeException) {
        json(404, mapOf("error" to e.message))
    } catch (e: UnsupportedTool) {
        json(501, mapOf("error" to e.message))
    } catch (e: Exception) {
        json(500, mapOf("error" to (e.message ?: e.toString())))
    }

    private fun json(status: Int, value: Any?) = ToolAnswer(status, writeJson(value).encodeToByteArray(), "application/json; charset=utf-8")

    protected fun target(tool: Tool, body: Map<String, Any?>): Target =
        Target.from(body["target"] ?: body) ?: throw ProbeException("${tool.name} needs a target: id, role and name, text, or x and y")

    protected fun timeout(body: Map<String, Any?>, default: Long) = (body["timeoutMs"] as Number?)?.toLong() ?: default

    private fun run(tool: Tool, body: Map<String, Any?>): Any? {
        fun target() = target(tool, body)
        fun point(key: String): Pair<Any, Offset> = Target.from(body[key])?.let(driver::aim) ?: throw ProbeException("${tool.name} needs $key")
        val screen = { state.current?.screen ?: "(unknown)" }

        return when (tool) {
            Tool.logs -> mapOf("lines" to state.logs())
            Tool.dumpUiTree -> driver.tree().also { state.map.seen(screen(), it) }.let { nodes -> mapOf("screen" to state.current?.toMap(), "nodes" to nodes.map { it.toMap() }) }
            Tool.getScreenshot -> driver.screenshot()

            Tool.tap -> {
                val t = target()
                val before = screen()
                driver.aim(t).let { (root, at) -> driver.tap(root, at) }
                settle()
                t.id?.let { state.map.led(before, it, screen()) }
                null
            }
            Tool.doubleTap -> driver.aim(target()).let { (root, at) -> driver.tap(root, at, times = 2); settle(); null }
            Tool.longPress -> driver.aim(target()).let { (root, at) -> driver.longPress(root, at); settle(); null }
            Tool.setText -> {
                driver.setText(driver.reach(target()), body["text"] as String? ?: throw ProbeException("setText needs text"))
                settle()
                null
            }
            Tool.scroll -> {
                val at = Target.from(body["target"])?.let { driver.aim(it).second } ?: Offset(-1f, -1f)
                driver.scroll(at, ((body["dy"] as Number?)?.toFloat() ?: 400f))
                settle()
                null
            }
            Tool.swipe, Tool.fling, Tool.drag -> {
                val (root, from) = point("from")
                val to = point("to").second
                when (tool) {
                    Tool.swipe -> driver.drag(root, from, to, steps = 10, durationMs = 300)
                    Tool.fling -> driver.drag(root, from, to, steps = 4, durationMs = 60)
                    else -> driver.drag(root, from, to, steps = 20, durationMs = 800, holdMs = 300)
                }
                settle()
                null
            }
            Tool.pressKey -> driver.pressKey(body["key"] as String? ?: throw ProbeException("pressKey needs a key")).let { settle(); null }
            Tool.waitForElement -> mapOf("node" to driver.find(target(), timeout(body, 10_000)).node.toMap())
            Tool.assertVisible -> mapOf("node" to driver.find(target(), timeout(body, 0)).node.toMap())
            Tool.assertNotVisible -> {
                target().pick(driver.tree())?.let { throw ProbeException("${it.label()} is on screen") }
                null
            }
            Tool.getToggleState -> driver.reach(target()).node.let { n ->
                val state = n.checked?.name ?: n.selected?.let { if (it) "on" else "off" } ?: throw ProbeException("${n.label()} can't be toggled or selected")
                mapOf("checked" to state, "node" to n.toMap())
            }

            Tool.getCurrentRoute -> mapOf("route" to state.current?.toMap())
            Tool.getBackStack -> mapOf("backStack" to state.backStack.map { it.toMap() }, "source" to "app")
            Tool.getNavigationMap -> state.map.toMap()

            Tool.dumpAnalyticsEvents -> mapOf("events" to state.events().map { it.toMap() })
            Tool.dumpScreenViews -> mapOf("screenViews" to state.events().filter { it.name == LoggedEvent.SCREEN_VIEW }.map { it.toMap() })
            Tool.clearScreenViews -> state.clearEvents().let { null }

            Tool.dumpViewModels -> mapOf("viewModels" to state.viewModels { viewModels() })
            Tool.getState -> state.viewModels { stateOf(body["viewModel"] as String?) }
            Tool.waitForState -> waitForState(expectedFields(body), timeout(body, 5_000), sleep = Thread::sleep) {
                state.viewModels { stateOf(body["viewModel"] as String?) }
            }
            Tool.dumpTrace -> state.viewModels {
                trace((body["since"] as Number?)?.toLong() ?: -1, (body["limit"] as Number?)?.toInt() ?: 200, body["viewModel"] as String?)
            }

            else -> platformTool(tool, body)
        }
    }

    /** Runs the app's own Back or Home, from [ProbeApp], on the UI thread. */
    protected fun appAction(action: (() -> Unit)?, name: String) {
        val run = action ?: throw ProbeException("The app gave probe no $name (ProbeApp)")
        driver.ui { run() }
        settle()
    }

    /** Gives Compose a frame or two to react before the next read. */
    protected fun settle() = Thread.sleep(SETTLE_MS)

    private companion object {
        const val SETTLE_MS = 300L
    }
}
