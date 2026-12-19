import Foundation
import AnateroProbeKit

/// The app, as probe sees it. [onBack] and [onHome] are what `pressBack` and `pressHome` do; without [onBack], the
/// runner taps the navigation bar's back button instead.
public struct ProbeApp {
    public var name: String
    public var version: String
    public var port: UInt16
    public var onBack: (() -> Void)?
    public var onHome: (() -> Void)?
    /// Logs a `screen_view` each time the screen on top changes, for an app with no analytics of its own. An app with
    /// analytics reports its events with `Probe.reportEvent` instead, which is what `dumpScreenViews` should check.
    public var screenViewsFromScreens: Bool

    public init(_ name: String, version: String = ProbeApp.bundleVersion, port: UInt16? = nil,
                onBack: (() -> Void)? = nil, onHome: (() -> Void)? = nil, screenViewsFromScreens: Bool = false) {
        self.name = name
        self.version = version
        self.port = port ?? ProbeApp.portFromEnvironment ?? ProbeTools.defaultAppPort
        self.onBack = onBack
        self.onHome = onHome
        self.screenViewsFromScreens = screenViewsFromScreens
    }

    public static var bundleName: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String
            ?? Bundle.main.object(forInfoDictionaryKey: "CFBundleName") as? String ?? "App"
    }

    public static var bundleVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
    }

    /// The runner launches the app with the port it expects, so two simulators can each have their own.
    static var portFromEnvironment: UInt16? {
        ProcessInfo.processInfo.environment[ProbeTools.appPortVariable].flatMap(UInt16.init)
    }
}

/// A place in the app, for the navigation map: its name, its deep link pattern, and whether it needs sign-in.
public struct ProbeScreen {
    public var screen: String
    public var address: String?
    public var signIn: Bool

    public init(_ screen: String, address: String? = nil, signIn: Bool = false) {
        self.screen = screen
        self.address = address
        self.signIn = signIn
    }
}

/// A screen on the back stack: its name and its address with the arguments filled in.
public struct ProbeRoute {
    public var screen: String
    public var address: String?

    public init(_ screen: String, address: String? = nil) {
        self.screen = screen
        self.address = address
    }
}

/// Probe inside the app: what it reports to the probe CLI, served on 127.0.0.1 for the XCUITest runner.
///
/// In debug builds only: in any other configuration every call here does nothing and nothing listens, so the app's
/// code is the same in both.
///
/// ```swift
/// ProbeRoot(ProbeApp("Lantern")) { ContentView() }      // SwiftUI; UIKit: Probe.start(ProbeApp("Lantern"))
/// LampList().probeScreen("Lamps")                        // the screens, for the back stack
/// LampList().probeState("LampList", model.state)         // a state flows can wait for
/// analytics.observe { Probe.reportEvent($0.name, $0.params, sent: $1) }
/// ```
public enum Probe {
    /// True in debug builds, where probe works; false everywhere else.
    public static var enabled: Bool {
        #if ANATERO_PROBE
        return true
        #else
        return false
        #endif
    }

    /// Starts probe's server for [app]. Call it once, early; `ProbeRoot` does it for SwiftUI apps.
    public static func start(_ app: ProbeApp) {
        #if ANATERO_PROBE
        ProbeState.shared.start(app)
        #endif
    }

    /// Every place in the app, for `getNavigationMap`.
    public static func reportScreens(_ screens: [ProbeScreen]) {
        #if ANATERO_PROBE
        ProbeState.shared.screens = screens
        #endif
    }

    /// The whole back stack, bottom first, each time it changes: for an app whose navigation knows its own stack
    /// (a `NavigationPath`, a coordinator). Once called, it wins over what `.probeScreen` found.
    public static func reportNavigation(_ backStack: [ProbeRoute]) {
        #if ANATERO_PROBE
        ProbeState.shared.stack.report(backStack.map { ScreenStack.Route(screen: $0.screen, address: $0.address) })
        ProbeState.shared.stackChanged()
        #endif
    }

    /// An analytics event the app logged, and whether its analytics sent it. Screen views are named `screen_view`,
    /// with the screen's name in `screen_name`.
    public static func reportEvent(_ name: String, _ params: [String: Any?] = [:], sent: Bool) {
        #if ANATERO_PROBE
        ProbeState.shared.addEvent(LoggedEvent(name: name, params: params, sent: sent, atMillis: nowMillis()))
        #endif
    }

    /// [owner]'s state, named [name], each time it may have changed: for a view model in UIKit, or anything outside a
    /// SwiftUI view. Flows read it with `getState` and `waitForState`, by dotted path (`lamps.count`).
    public static func reportState(_ name: String, _ value: Any, owner: AnyObject) {
        #if ANATERO_PROBE
        ProbeState.shared.states.report(owner, name: name, value: value)
        #endif
    }

    /// [owner] is gone: its state leaves `dumpViewModels`.
    public static func stateCleared(owner: AnyObject) {
        #if ANATERO_PROBE
        ProbeState.shared.states.cleared(owner)
        #endif
    }

    /// For UIKit: [owner]'s screen is showing (call from `viewDidAppear`), named [name].
    public static func screenAppeared(_ name: String, address: String? = nil, owner: AnyObject) {
        #if ANATERO_PROBE
        ProbeState.shared.stack.appeared(owner, ScreenStack.Route(screen: name, address: address))
        ProbeState.shared.stackChanged()
        #endif
    }

    /// For UIKit: [owner]'s screen left for good (call from `deinit`, or when it is popped or dismissed).
    public static func screenRemoved(owner: AnyObject) {
        #if ANATERO_PROBE
        ProbeState.shared.stack.removed(owner)
        ProbeState.shared.stackChanged()
        #endif
    }

    /// A line for probe's `logs`.
    public static func log(_ line: String) {
        #if ANATERO_PROBE
        ProbeState.shared.addLog(line)
        #endif
    }
}
