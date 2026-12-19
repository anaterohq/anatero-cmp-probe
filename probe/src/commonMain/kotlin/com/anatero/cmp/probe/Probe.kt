package com.anatero.cmp.probe

import com.anatero.cmp.probe.model.LoggedEvent
import com.anatero.cmp.probe.model.NavigationMapRecorder
import com.anatero.cmp.probe.model.Route
import com.anatero.cmp.probe.model.Screen
import com.anatero.cmp.probe.model.ViewModelRecorder
import kotlin.time.Clock

/**
 * Probe inside the app: what it reports to the probe CLI, and on desktop, the server the CLI talks to.
 *
 * The app makes one with [Probe] at startup, gives it to its dependency injection, and passes it to [ProbeRoot].
 * This is the debug artifact, `com.anatero.cmp:probe`. Release builds take `com.anatero.cmp:probe-noop`, which has the
 * same API and does nothing, so the app's code is the same in both:
 *
 * ```
 * val probe = Probe(ProbeApp("Tidepool", version, homeAddress = "#/", onBack = navigator::back))
 * probe.reportScreens(listOf(ProbeScreen("Tides", "/tides"), ProbeScreen("Tide", "/tides/{id}", signIn = true)))
 * LaunchedEffect(backStack.toList()) { probe.reportNavigation(backStack.map { ProbeRoute(it.name, it.address) }) }
 * analytics.observe { event, sent -> probe.reportEvent(event.name, event.params, sent) }
 * ```
 */
public interface Probe {

    /** True in debug builds, with this artifact; false with `probe-noop`. */
    public val enabled: Boolean

    /** Where the app reports what its ViewModels do. */
    public val viewModels: ProbeViewModels

    /** Every place in the app, for `getNavigationMap`. */
    public fun reportScreens(screens: List<ProbeScreen>)

    /** The back stack, bottom first, each time it changes. Its last entry is the current screen. */
    public fun reportNavigation(backStack: List<ProbeRoute>)

    /**
     * An analytics event the app logged, and whether its analytics sent it (`AnalyticsReporter.observe` gives both).
     * Screen views are the events named `screen_view`.
     */
    public fun reportEvent(name: String, params: Map<String, Any?>, sent: Boolean)

    /** A line for probe's `logs`. */
    public fun log(line: String)
}

/**
 * Starts probe for [app]: the server on desktop and Android, the page's `__anateroProbe` on the web. Call it once per
 * process and keep what it returns in your dependency injection: a second one can't take the port the first holds,
 * so nothing would serve it. Never call it from a composable or an activity, which Android makes again on rotation.
 */
public fun Probe(app: ProbeApp): Probe = AppProbe(app).also { startPlatform(app, it.state) }

internal class AppProbe(app: ProbeApp) : Probe {
    val state = ProbeState(app)

    override val enabled: Boolean = true

    override val viewModels: ProbeViewModels = RecordingViewModels(state)

    override fun reportScreens(screens: List<ProbeScreen>) {
        val list = screens.map { Screen(it.screen, it.address, it.signIn) }
        state.screens = list
        state.map.declare(list)
        published(state)
    }

    override fun reportNavigation(backStack: List<ProbeRoute>) {
        val before = state.current
        state.backStack = backStack.map { Route(it.screen, it.address) }
        state.current?.takeIf { it != before }?.let { top ->
            state.viewModels { screen(top.screen, top.address, Clock.System.now().toEpochMilliseconds()) }
        }
        published(state)
    }

    override fun reportEvent(name: String, params: Map<String, Any?>, sent: Boolean) {
        state.addEvent(LoggedEvent(name, params, sent, Clock.System.now().toEpochMilliseconds()))
        published(state)
    }

    override fun log(line: String) {
        state.addLog(line)
    }
}

/** What the app reported, kept for the tools, and what [ProbeRoot] hands the platform. */
internal class ProbeState(val app: ProbeApp) {
    var screens: List<Screen> = emptyList()
    var backStack: List<Route> = emptyList()
    val map = NavigationMapRecorder()
    val host = ProbeHost()
    private val events = ArrayDeque<LoggedEvent>()
    private val logs = ArrayDeque<String>()
    private val viewModelLock = SpinLock()
    private val viewModelRecorder = ViewModelRecorder()

    val current: Route? get() = backStack.lastOrNull()

    /** Reads or changes what the ViewModels reported, under its lock. */
    fun <T> viewModels(block: ViewModelRecorder.() -> T): T = viewModelLock.locked { viewModelRecorder.block() }

    fun events(): List<LoggedEvent> = events.toList()
    fun logs(): List<String> = logs.toList()

    fun addEvent(event: LoggedEvent) {
        events.addLast(event)
        while (events.size > MAX) events.removeFirst()
    }

    fun addLog(line: String) {
        logs.addLast(line)
        while (logs.size > MAX) logs.removeFirst()
    }

    fun clearEvents() = events.clear()

    private companion object {
        const val MAX = 1000
    }
}

/** Starts what this platform has: the server on desktop and Android, the page object on the web. */
internal expect fun startPlatform(app: ProbeApp, state: ProbeState)

/** Tells the platform the state changed (the web copies it into the page). */
internal expect fun published(state: ProbeState)
