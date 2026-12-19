package com.anatero.cmp.probe

/** The app this is, for `appInfo`, and what probe's `pressBack` and `pressHome` do in it. */
public class ProbeApp(
    public val name: String,
    public val version: String = "",
    /** Where `pressHome` goes on the web, such as `#/`. */
    public val homeAddress: String? = null,
    /** What `pressBack` does on desktop and mobile: the app's own Back. */
    public val onBack: (() -> Unit)? = null,
    /** What `pressHome` does on desktop and mobile: show the home screen. */
    public val onHome: (() -> Unit)? = null,
    /** The port of the desktop app's probe server, on 127.0.0.1. */
    public val port: Int = 4251,
)

/** A place in the app: its [screen] name, its web [address] pattern (`/projects/{id}`), and whether it needs sign-in. */
public class ProbeScreen(public val screen: String, public val address: String? = null, public val signIn: Boolean = false)

/** A screen on the back stack, with its address filled in (`/projects/42`). */
public class ProbeRoute(public val screen: String, public val address: String? = null)

/** Probe inside the app. In release builds, with `probe-noop`, everything does nothing. Debug builds take `com.anatero.cmp:probe`. */
public interface Probe {
    /** False here: this is `probe-noop`. */
    public val enabled: Boolean

    /** Where the app reports what its ViewModels do. */
    public val viewModels: ProbeViewModels

    public fun reportScreens(screens: List<ProbeScreen>)

    public fun reportNavigation(backStack: List<ProbeRoute>)

    public fun reportEvent(name: String, params: Map<String, Any?>, sent: Boolean)

    public fun log(line: String)
}

/** A [Probe] that does nothing, in release builds. */
public fun Probe(app: ProbeApp): Probe = NoProbe()

/** Where the app reports its ViewModels. In release builds, everything does nothing. */
public interface ProbeViewModels {
    public fun created(viewModel: Any, state: Any?)

    public fun state(viewModel: Any, old: Any?, new: Any?)

    public fun loadStarted(viewModel: Any)

    public fun loadStopped(viewModel: Any, cause: Throwable?)

    public fun cleared(viewModel: Any)
}

private class NoProbe : Probe, ProbeViewModels {
    override val enabled: Boolean = false
    override val viewModels: ProbeViewModels get() = this

    override fun reportScreens(screens: List<ProbeScreen>) {}

    override fun reportNavigation(backStack: List<ProbeRoute>) {}

    override fun reportEvent(name: String, params: Map<String, Any?>, sent: Boolean) {}

    override fun log(line: String) {}

    override fun created(viewModel: Any, state: Any?) {}

    override fun state(viewModel: Any, old: Any?, new: Any?) {}

    override fun loadStarted(viewModel: Any) {}

    override fun loadStopped(viewModel: Any, cause: Throwable?) {}

    override fun cleared(viewModel: Any) {}
}
