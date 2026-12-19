#if canImport(SwiftUI)
import SwiftUI
import AnateroProbeKit

/// Wraps the app's UI and starts probe once, in debug builds. Elsewhere it is its content and nothing more.
///
/// ```swift
/// WindowGroup { ProbeRoot(ProbeApp("Lantern", onBack: router.back)) { ContentView() } }
/// ```
public struct ProbeRoot<Content: View>: View {
    private let content: Content

    public init(_ app: ProbeApp, @ViewBuilder content: () -> Content) {
        Probe.start(app)
        self.content = content()
    }

    /// The app named after its bundle, with no `onBack` or `onHome`: `pressBack` then taps the navigation bar's back.
    public init(@ViewBuilder content: () -> Content) {
        self.init(ProbeApp(ProbeApp.bundleName), content: content)
    }

    public var body: some View { content }
}

extension View {
    /// Names this view as a screen: it joins the back stack while it is in the hierarchy, and is on top from the time
    /// it appears until another screen appears or it leaves. Give each screen's root view one.
    public func probeScreen(_ name: String, address: String? = nil) -> some View {
        #if ANATERO_PROBE
        return modifier(ProbeScreenModifier(name: name, address: address))
        #else
        return self
        #endif
    }

    /// Reports [value] under [name] for as long as this view lives, and each change of it: `getState`, `waitForState`
    /// and `dumpTrace` read it by dotted path (`lamps.count`, `filter`, `error`). Pass a struct, an enum or a value.
    public func probeState(_ name: String, _ value: Any) -> some View {
        #if ANATERO_PROBE
        return modifier(ProbeStateModifier(name: name, snapshot: StateSnapshot(value)))
        #else
        return self
        #endif
    }
}

#if ANATERO_PROBE
/// Lives as long as the screen's view: its end takes the screen off the stack.
final class ProbeScreenToken: ObservableObject {
    deinit {
        let me = ObjectIdentifier(self)
        ProbeState.shared.stack.removed(ownerKey: me)
        DispatchQueue.main.async { ProbeState.shared.stackChanged() }
    }
}

struct ProbeScreenModifier: ViewModifier {
    let name: String
    let address: String?
    @StateObject private var token = ProbeScreenToken()

    func body(content: Content) -> some View {
        content.onAppear {
            ProbeState.shared.stack.appeared(token, ScreenStack.Route(screen: name, address: address))
            ProbeState.shared.stackChanged()
        }
    }
}

/// Lives as long as the view that reports the state: its end clears the state.
final class ProbeStateToken: ObservableObject {
    deinit { ProbeState.shared.states.cleared(ownerKey: ObjectIdentifier(self)) }
}

struct ProbeStateModifier: ViewModifier {
    let name: String
    /// Taken when the parent draws, as text: SwiftUI compares it to know the state changed, which it can't do with
    /// `Any`, and the value needn't be `Equatable`.
    let snapshot: StateSnapshot
    @StateObject private var token = ProbeStateToken()

    func body(content: Content) -> some View {
        content
            .onAppear { ProbeState.shared.states.report(token, name: name, snapshot: snapshot) }
            // The new snapshot comes as the argument: the closure's own copy is the previous one.
            .onChange(of: snapshot) { new in ProbeState.shared.states.report(token, name: name, snapshot: new) }
    }
}
#endif
#endif
