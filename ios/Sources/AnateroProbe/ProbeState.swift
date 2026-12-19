#if ANATERO_PROBE
import Foundation
import AnateroProbeKit
#if canImport(UIKit)
import UIKit
#endif

/// What the app reported, and the server that answers the runner with it. Debug builds only.
final class ProbeState {
    static let shared = ProbeState()

    private(set) var app: ProbeApp?
    let stack = ScreenStack()
    let states = StateRecorder()
    private var server: HTTPServer?
    private var events: [LoggedEvent] = []
    private var logs: [String] = []
    private var lastTop: ScreenStack.Route?
    private var _screens: [ProbeScreen] = []
    private let lock = NSLock()
    private static let max = 1000

    var screens: [ProbeScreen] {
        get { locked { _screens } }
        set { locked { _screens = newValue } }
    }

    func start(_ app: ProbeApp) {
        let fresh: Bool = locked {
            guard self.app == nil else { return false }
            self.app = app
            return true
        }
        guard fresh else { return }
        do {
            let token = ProbeAccess.environmentToken
            server = try HTTPServer(port: app.port, token: token) { [weak self] request in
                self?.answer(request) ?? .error("probe stopped", status: 500)
            }
            if token == nil {
                print("probe: no \(ProbeAccess.tokenVariable), so probe answers nothing. The runner (probe ios) launches the app with it")
            }
            addLog("probe: listening on http://127.0.0.1:\(app.port)")
            print("probe: listening on http://127.0.0.1:\(app.port)")
        } catch {
            // Never take the app down, and never move to another port silently: the runner would look in the wrong place.
            print("probe: port \(app.port) is taken, so probe is off for this run. Close what holds it, or pick another port in ProbeApp.")
        }
    }

    /// The top of the stack may have changed: record it in the trace, and log a screen view when the app asked.
    func stackChanged() {
        let top = stack.top
        let changed: Bool = locked {
            guard top != lastTop else { return false }
            lastTop = top
            return true
        }
        guard changed, let top else { return }
        states.screen(top.screen, address: top.address)
        if app?.screenViewsFromScreens == true {
            addEvent(LoggedEvent(name: LoggedEvent.screenView, params: [LoggedEvent.screenName: top.screen], sent: false, atMillis: nowMillis()))
        }
    }

    func addEvent(_ event: LoggedEvent) {
        locked {
            events.append(event)
            if events.count > Self.max { events.removeFirst(events.count - Self.max) }
        }
    }

    func addLog(_ line: String) {
        locked {
            logs.append(line)
            if logs.count > Self.max { logs.removeFirst(logs.count - Self.max) }
        }
    }

    private func locked<T>(_ block: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return block()
    }

    // MARK: The app's half of probe's tools

    private func answer(_ request: HTTPRequest) -> HTTPResponse {
        let tool = String(request.path.dropFirst())
        let body = request.json
        do {
            return .json(try run(tool, body))
        } catch let e as ProbeError {
            return .error(e.message, status: e.status)
        } catch {
            return .error("\(error)", status: 500)
        }
    }

    private func run(_ tool: String, _ body: [String: Any]) throws -> Any? {
        switch tool {
        case "appInfo":
            let app = self.app
            return ["name": app?.name, "version": app?.version, "platform": "ios", "port": app.map { Int($0.port) },
                    "bundleId": Bundle.main.bundleIdentifier, "probe": "AnateroProbe", "onBack": app?.onBack != nil, "onHome": app?.onHome != nil]
        case "logs":
            return ["lines": locked { logs }]
        case "getCurrentRoute":
            return ["route": stack.top?.dictionary]
        case "getBackStack":
            return ["backStack": stack.stack.map(\.dictionary), "source": "app"]
        case "getNavigationMap":
            return ["screens": screens.map { ["screen": $0.screen, "address": $0.address, "signIn": $0.signIn] as [String: Any?] }]
        case "pressBack", "pressHome":
            guard let action = tool == "pressBack" ? app?.onBack : app?.onHome else { return ["handled": false] }
            DispatchQueue.main.sync { action() }
            return ["handled": true]
        case "hideSoftKeyboard":
            #if canImport(UIKit)
            DispatchQueue.main.sync { _ = UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) }
            #endif
            return ["softKeyboard": false]
        case "dumpAnalyticsEvents":
            return ["events": locked { events }.map(\.dictionary)]
        case "dumpScreenViews":
            return ["screenViews": locked { events }.filter { $0.name == LoggedEvent.screenView }.map(\.dictionary)]
        case "clearScreenViews":
            locked { events.removeAll() }
            return nil
        case "dumpViewModels":
            return ["viewModels": states.viewModels()]
        case "getState":
            return try states.stateOf(body.string("viewModel"))
        case "waitForState":
            return try StateMatch.waitFor(StateMatch.expected(body), timeoutMs: body.int("timeoutMs") ?? 5000) {
                try states.stateOf(body.string("viewModel"))
            }
        case "dumpTrace":
            return states.trace(since: Int64(body.int("since") ?? -1), limit: body.int("limit") ?? 200, which: body.string("viewModel"))
        default:
            throw ProbeError("The app doesn't answer \(tool): the runner does", status: 404)
        }
    }
}
#endif
