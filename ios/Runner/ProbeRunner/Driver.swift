import XCTest
import AnateroProbeKit

/// Answers probe's tools for one app: the UI through XCUITest, what the app reported through its own server.
/// Calls come from the server's threads; every XCUITest call runs on the main thread, one call at a time.
final class Driver {
    let bundleId: String
    let appPort: UInt16
    /// The run's token: the runner's own, which it hands the app it launches and sends to the app's server.
    let token: String
    private(set) var app: XCUIApplication
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
    private let map = NavigationMap()
    private let serial = NSLock()
    private var logs: [String] = []
    /// What XCUITest reported wrong during the current call (main thread only).
    var issues: [String] = []
    private(set) var stopped = false

    init(bundleId: String, appPort: UInt16, token: String) {
        self.bundleId = bundleId
        self.appPort = appPort
        self.token = token
        self.app = XCUIApplication(bundleIdentifier: bundleId)
    }

    // MARK: Calls

    func handle(_ request: HTTPRequest) -> HTTPResponse {
        let tool = String(request.path.dropFirst())
        let body = request.json
        serial.lock()
        defer { serial.unlock() }
        do {
            if let own = try runnerCall(tool, body) { return own }
            if ProbeTools.fromTheApp.contains(tool), !["pressBack", "pressHome", "hideSoftKeyboard", "logs"].contains(tool) {
                return try forward(tool, request)
            }
            let expected = ProbeTools.method(tool)
            guard request.method == expected else { return .error("Use \(expected) for /\(tool)", status: 405) }
            let result = try run(tool, body)
            if let png = result as? Data { return .png(png) }
            return .json(result ?? ["ok": true])
        } catch let e as ProbeError {
            return .error(e.message, status: e.status)
        } catch {
            return .error("\(error)", status: 500)
        }
    }

    /// The runner's own paths, which aren't tools: launching the app between cases, and stopping.
    private func runnerCall(_ path: String, _ body: [String: Any]) throws -> HTTPResponse? {
        switch path {
        case "launchApp":
            let arguments = body["arguments"] as? [String] ?? []
            let environment = body["environment"] as? [String: String] ?? [:]
            launch(arguments: arguments, environment: environment)
            return .json(["launched": bundleId])
        case "terminateApp":
            try ui { app.terminate() }
            return .ok
        case "shutdown":
            stopped = true
            return .ok
        default:
            return nil
        }
    }

    func launch(arguments: [String], environment: [String: String]) {
        onMain {
            let app = XCUIApplication(bundleIdentifier: bundleId)
            app.launchArguments = arguments
            app.launchEnvironment = environment.merging([ProbeTools.appPortVariable: String(appPort), ProbeAccess.tokenVariable: token]) { a, _ in a }
            if app.state != .notRunning { app.terminate() }
            app.launch()
            self.app = app
        }
        waitForAppServer()
        log("launched \(bundleId)")
    }

    /// Whether the app's own probe answers on [appPort]: nil until known. Another app's debug build can hold the
    /// port, and a suspended one never answers, so it is checked by bundle id, with short timeouts.
    private var appServer: Bool?
    private var appServerNote = ""

    /// Gives the app's probe a moment to start listening, when it has one.
    private func waitForAppServer() {
        appServer = nil
        let until = Date().addingTimeInterval(5)
        while Date() < until, checkAppServer() == nil { Thread.sleep(forTimeInterval: 0.2) }
    }

    @discardableResult
    private func checkAppServer() -> Bool? {
        if let known = appServer { return known }
        guard let answer = HTTPClient.call(port: appPort, token: token, method: "GET", path: "/appInfo", body: Data(), timeout: 2) else { return nil }
        let owner = JSON.object(answer.body).string("bundleId")
        if owner == bundleId {
            appServer = true
        } else {
            appServer = false
            appServerNote = "port \(appPort) answers for \(owner ?? "another program"), not \(bundleId): close it, or give this app another port (--app-port)"
            log(appServerNote)
        }
        return appServer
    }

    private var appUnreachable: String {
        appServerNote.isEmpty
            ? "the app doesn't answer probe on 127.0.0.1:\(appPort). Add AnateroProbe to its debug build (ProbeRoot), or check ANATERO_PROBE_APP_PORT"
            : appServerNote
    }

    // MARK: The app's own server

    private func askApp(_ tool: String, _ body: [String: Any] = [:]) -> [String: Any]? {
        guard checkAppServer() == true,
              let answer = HTTPClient.call(port: appPort, token: token, method: ProbeTools.method(tool), path: "/\(tool)", body: JSON.data(body), timeout: 5),
              answer.status < 400 else { return nil }
        return JSON.object(answer.body)
    }

    private func forward(_ tool: String, _ request: HTTPRequest) throws -> HTTPResponse {
        // A wait takes as long as it asks for; anything else answers at once.
        let waits = Double(request.json.int("timeoutMs") ?? 5000) / 1000
        guard checkAppServer() == true,
              let answer = HTTPClient.call(port: appPort, token: token, method: ProbeTools.method(tool), path: "/\(tool)", body: request.body, timeout: waits + 10) else {
            throw ProbeError.unsupported(tool, appUnreachable)
        }
        return HTTPResponse(status: answer.status, contentType: answer.contentType, body: answer.body)
    }

    private var currentScreen: String {
        ((askApp("getCurrentRoute")?["route"] as? [String: Any])?.string("screen")) ?? "(unknown)"
    }

    // MARK: Tools

    private func run(_ tool: String, _ body: [String: Any]) throws -> Any? {
        func target() throws -> Target {
            guard let t = Target.from(body["target"] ?? body) else { throw ProbeError("\(tool) needs a target: id, role and name, text, or x and y") }
            return t
        }
        func timeout(_ fallback: Int) -> Int { body.int("timeoutMs") ?? fallback }

        switch tool {
        case "appInfo":
            var info: [String: Any?] = askApp("appInfo") ?? ["name": bundleId, "platform": "ios", "probe": nil,
                                                              "note": "The UI tools work; what the app reports doesn't: \(appUnreachable)"]
            info["bundleId"] = bundleId
            info["runner"] = ["appPort": Int(appPort), "device": try ui { UIDevice.current.name }, "os": try ui { UIDevice.current.systemVersion }]
            return info
        case "logs":
            let lines = (askApp("logs")?["lines"] as? [String]) ?? []
            return ["lines": lines + logs.map { "runner: \($0)" }]

        case "dumpUiTree":
            let nodes = try tree()
            let route = askApp("getCurrentRoute")?["route"] as? [String: Any]
            if let screen = route?.string("screen") { map.seen(screen, nodes) }
            // The app's frame in points, the nodes' units: a report scales them to its pictures (pixels) with it.
            let frame = try ui { app.frame }
            return ["screen": route, "window": ["width": Double(frame.width), "height": Double(frame.height)], "nodes": nodes.map(\.dictionary)]
        case "getScreenshot":
            return try ui { XCUIScreen.main.screenshot().pngRepresentation }

        case "tap", "doubleTap", "longPress":
            let t = try target()
            let before = currentScreen
            let at = try point(t, waitMs: 5000)
            try ui {
                let c = coordinate(at)
                switch tool {
                case "doubleTap": c.doubleTap()
                case "longPress": c.press(forDuration: 0.6)
                default: c.tap()
                }
            }
            settle()
            if tool == "tap", let id = t.id { map.led(before, id, currentScreen) }
            return nil
        case "setText":
            guard let text = body.string("text") else { throw ProbeError("setText needs text") }
            try setText(try find(try target(), waitMs: 5000), text)
            settle()
            return nil
        case "showSoftKeyboard":
            let node = try find(try target(), waitMs: 5000)
            try ui { coordinate(CGPoint(x: node.centerX, y: node.centerY)).tap() }
            settle()
            return ["softKeyboard": try ui { app.keyboards.count > 0 }, "focused": true]
        case "hideSoftKeyboard":
            if askApp("hideSoftKeyboard") == nil { throw ProbeError.unsupported(tool, "the app doesn't answer probe, and only the app can take the focus away") }
            settle()
            return ["softKeyboard": try ui { app.keyboards.count > 0 }]
        case "pressKey":
            guard let key = body.string("key") else { throw ProbeError("pressKey needs a key") }
            try ui { app.typeText(try keyText(key)) }
            settle()
            return nil

        case "scroll":
            let from = try Target.from(body["target"]).map { try point($0, waitMs: 5000) } ?? screenCenter()
            let dy = body.double("dy") ?? 400
            try drag(from: from, to: CGPoint(x: from.x, y: from.y - dy), velocity: 600, hold: 0.15)
            return nil
        case "swipe", "fling", "drag":
            guard let fromTarget = Target.from(body["from"]), let toTarget = Target.from(body["to"]) else {
                throw ProbeError("\(tool) needs from and to: an id, or x and y")
            }
            let from = try point(fromTarget, waitMs: 5000)
            let to = try point(toTarget, waitMs: 5000)
            switch tool {
            case "swipe": try drag(from: from, to: to, velocity: 1500, hold: 0)
            case "fling": try drag(from: from, to: to, velocity: 5000, hold: 0)
            default: try drag(from: from, to: to, velocity: 300, hold: 0.3, press: 0.3)
            }
            return nil

        case "waitForElement":
            return ["node": try find(try target(), waitMs: timeout(10_000)).dictionary]
        case "assertVisible":
            return ["node": try find(try target(), waitMs: 0).dictionary]
        case "assertNotVisible":
            if let n = try target().pick(try tree()) { throw ProbeError("\(n.label) is on screen") }
            return nil
        case "getToggleState":
            let n = try find(try target(), waitMs: 5000)
            guard let state = n.checked ?? n.selected.map({ $0 ? "on" : "off" }) else { throw ProbeError("\(n.label) can't be toggled or selected") }
            return ["checked": state, "node": n.dictionary]

        case "getNavigationMap":
            if let declared = askApp("getNavigationMap")?["screens"] as? [[String: Any]] { map.declare(declared) }
            return map.dictionary
        case "pressBack":
            if (askApp("pressBack")?["handled"] as? Bool) == true { settle(); return nil }
            try ui {
                let back = app.navigationBars.buttons.element(boundBy: 0)
                guard back.exists, back.isHittable else { throw ProbeError("Nothing to go back to: no back button, and the app gave probe no onBack (ProbeApp)") }
                back.tap()
            }
            settle()
            return nil
        case "pressHome":
            guard (askApp("pressHome")?["handled"] as? Bool) == true else { throw ProbeError("The app gave probe no onHome (ProbeApp)") }
            settle()
            return nil
        case "navigate":
            guard let address = body.string("address") else { throw ProbeError("navigate needs an address") }
            guard let url = URL(string: address), url.scheme != nil else {
                throw ProbeError("An iOS app has no addresses: navigate takes a deep link with its scheme, like lantern://lamps/2, not \(address)")
            }
            try ui { app.open(url) }
            settle()
            return nil

        case "systemAccessStatus", "armSystemAccess", "disarmSystemAccess":
            return ["platform": "ios", "armed": true,
                    "reaches": ["the springboard's alerts and permission prompts", "the app's own alerts"],
                    "note": "iOS alerts wait until they are answered, so there's nothing to arm."]
        case "systemDumpTree":
            return ["nodes": try systemTree().map(\.dictionary)]
        case "systemTap":
            let n = try findSystem(try target(), waitMs: 5000)
            try ui { coordinate(CGPoint(x: n.centerX, y: n.centerY)).tap() }
            settle()
            return nil
        case "systemSetText":
            guard let text = body.string("text") else { throw ProbeError("systemSetText needs text") }
            let n = try findSystem(try target(), waitMs: 5000)
            try ui {
                coordinate(CGPoint(x: n.centerX, y: n.centerY)).tap()
                springboard.typeText(text)
            }
            return nil
        case "systemWaitFor", "systemAssertVisible":
            return ["element": try findSystem(try target(), waitMs: tool == "systemWaitFor" ? timeout(10_000) : 0).dictionary]
        case "systemBack":
            throw ProbeError.unsupported(tool, "iOS has no system Back. Use pressBack, or answer the alert with systemAcceptDialog or systemDismissDialog")
        case "systemAcceptDialog", "systemDismissDialog":
            try answerAlert(accept: tool == "systemAcceptDialog")
            settle()
            return nil

        default:
            throw ProbeError("Unknown tool \(tool). Run `probe help`.")
        }
    }

    // MARK: Reading

    /// The app's elements, read in one snapshot: those with an id, words, a value, or a role a person acts on.
    func tree() throws -> [UiNode] {
        try ui { try Driver.nodes(try app.snapshot()) }
    }

    /// What's on screen outside the app: the springboard's alerts, and the app's own alerts.
    private func systemTree() throws -> [UiNode] {
        try ui {
            var nodes = (try? Driver.nodes(try springboard.snapshot(), alertsOnly: true)) ?? []
            if app.alerts.count > 0 { nodes += (try? Driver.nodes(try app.alerts.firstMatch.snapshot())) ?? [] }
            for i in nodes.indices { nodes[i].index = i }
            return nodes
        }
    }

    static func nodes(_ root: XCUIElementSnapshot, alertsOnly: Bool = false) throws -> [UiNode] {
        var out: [UiNode] = []
        // Only what is on screen: a popped or pushed screen can stay in the snapshot, off to one side.
        let bounds = root.frame
        func carries(_ id: String, _ s: XCUIElementSnapshot) -> Bool {
            s.children.contains { $0.identifier == id || carries(id, $0) }
        }
        func walk(_ s: XCUIElementSnapshot, inAlert: Bool) {
            if s.elementType == .keyboard { return }
            let alert = inAlert || s.elementType == .alert
            // A container that only wraps an element with the same id (a toolbar item's glass) is that element.
            let wrapper = s.elementType == .other && !s.identifier.isEmpty && carries(s.identifier, s)
            if (!alertsOnly || alert), !wrapper, s.frame.intersects(bounds), let n = node(s, index: out.count) { out.append(n) }
            s.children.forEach { walk($0, inAlert: alert) }
        }
        walk(root, inAlert: false)
        return out
    }

    static func node(_ s: XCUIElementSnapshot, index: Int) -> UiNode? {
        let f = s.frame
        guard f.width > 0, f.height > 0, f.maxX > 0, f.maxY > 0 else { return nil }
        let type = s.elementType
        if type == .application || type == .window { return nil }
        let id = s.identifier.isEmpty ? nil : s.identifier
        let label = s.label.isEmpty ? nil : s.label
        let placeholder: String? = (s.placeholderValue ?? "").isEmpty ? nil : s.placeholderValue
        var value: String? = nil
        if let raw = s.value { value = "\(raw)" }
        if value?.isEmpty == true { value = nil }
        let role = Driver.role(type)
        let isField = role == "textbox"
        let toggles = type == .switch || type == .toggle || type == .checkBox
        guard id != nil || label != nil || value != nil || (role != nil && role != "other") else { return nil }
        // Containers with no id are layout, or system parts such as scroll bars.
        if type == .other && id == nil { return nil }
        let text: String?
        if isField {
            text = value == placeholder ? "" : (value ?? "")
        } else if toggles || value == label {
            text = nil
        } else {
            text = value
        }
        return UiNode(
            index: index, id: id, role: role, name: label ?? (isField ? placeholder : nil),
            text: text,
            x: f.minX, y: f.minY, width: f.width, height: f.height,
            focused: s.hasFocus, enabled: s.isEnabled,
            checked: toggles ? (value == "1" ? "on" : value == "0" ? "off" : value.map { _ in "mixed" }) : nil,
            selected: s.isSelected ? true : nil
        )
    }

    static func role(_ type: XCUIElement.ElementType) -> String? {
        switch type {
        case .button: return "button"
        case .textField, .secureTextField, .searchField, .textView: return "textbox"
        case .staticText: return "text"
        case .switch, .toggle: return "switch"
        case .checkBox: return "checkbox"
        case .cell: return "cell"
        case .link: return "link"
        case .image, .icon: return "image"
        case .slider: return "slider"
        case .tab: return "tab"
        case .segmentedControl: return "tablist"
        case .picker, .pickerWheel: return "combobox"
        case .menuItem: return "menuitem"
        case .alert: return "alert"
        case .navigationBar: return "navigationbar"
        case .tabBar: return "tablist"
        case .progressIndicator, .activityIndicator: return "progressbar"
        case .scrollView, .table, .collectionView: return "list"
        default: return "other"
        }
    }

    /// The element [target] names, waiting up to [waitMs] for it.
    private func find(_ target: Target, waitMs: Int) throws -> UiNode {
        if target.isPoint {
            return UiNode(x: target.x!, y: target.y!, width: 0, height: 0)
        }
        let until = Date().addingTimeInterval(Double(waitMs) / 1000)
        while true {
            let nodes = try tree()
            if let n = target.pick(nodes) { return n }
            if Date() >= until {
                let seen = nodes.compactMap(\.id).prefix(30).joined(separator: ", ")
                throw ProbeError("Nothing matches \(target) on screen\(waitMs > 0 ? " after \(waitMs) ms" : ""). Ids on screen: \(seen.isEmpty ? "none" : seen)")
            }
            Thread.sleep(forTimeInterval: 0.2)
        }
    }

    private func findSystem(_ target: Target, waitMs: Int) throws -> UiNode {
        if target.isPoint { return UiNode(x: target.x!, y: target.y!, width: 0, height: 0) }
        let until = Date().addingTimeInterval(Double(waitMs) / 1000)
        while true {
            let nodes = try systemTree()
            if let n = target.pick(nodes) { return n }
            if Date() >= until { throw ProbeError("No alert shows \(target)\(nodes.isEmpty ? ": no alert is on screen" : ". On screen: \(nodes.map(\.label).joined(separator: "; "))")") }
            Thread.sleep(forTimeInterval: 0.2)
        }
    }

    private func point(_ target: Target, waitMs: Int) throws -> CGPoint {
        Driver.aim(try find(target, waitMs: waitMs))
    }

    /// Where to touch [node]: its center, except a switch with its label, whose element is the whole row while only
    /// the switch at its trailing end flips it.
    static func aim(_ node: UiNode) -> CGPoint {
        if node.role == "switch", node.width > 80 { return CGPoint(x: node.x + node.width - 30, y: node.centerY) }
        return CGPoint(x: node.centerX, y: node.centerY)
    }

    private func screenCenter() throws -> CGPoint {
        try ui {
            let f = app.frame
            return CGPoint(x: f.midX, y: f.midY)
        }
    }

    // MARK: Acting

    /// A point on screen, in points from the app's top left.
    private func coordinate(_ p: CGPoint) -> XCUICoordinate {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0)).withOffset(CGVector(dx: p.x, dy: p.y))
    }

    private func drag(from: CGPoint, to: CGPoint, velocity: CGFloat, hold: TimeInterval, press: TimeInterval = 0.05) throws {
        try ui {
            coordinate(from).press(forDuration: press, thenDragTo: coordinate(to), withVelocity: XCUIGestureVelocity(velocity), thenHoldForDuration: hold)
        }
        settle()
    }

    private func setText(_ node: UiNode, _ text: String) throws {
        try ui {
            // Tap at the end of the field, so deleting removes everything before the cursor.
            let end = CGPoint(x: node.x + max(node.width - 8, node.width / 2), y: node.centerY)
            coordinate(end).tap()
            let field: XCUIElement? = node.id.map { id in
                app.descendants(matching: .any).matching(identifier: id).element(boundBy: 0)
            }
            let current = (field?.value as? String) ?? node.text ?? ""
            let placeholder = field?.placeholderValue
            if !current.isEmpty, current != placeholder {
                app.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: current.count))
            }
            app.typeText(text)
        }
    }

    private func keyText(_ key: String) throws -> String {
        switch key.lowercased() {
        case "enter", "return": return "\n"
        case "tab": return "\t"
        case "backspace", "delete": return XCUIKeyboardKey.delete.rawValue
        case "space": return " "
        default:
            if key.count == 1 { return key }
            throw ProbeError.unsupported("pressKey \(key)", "iOS types characters, Enter, Tab, Backspace and Space")
        }
    }

    /// Answers the alert on screen: a permission prompt or other springboard alert first, else the app's own.
    private func answerAlert(accept: Bool) throws {
        try ui {
            let alert = springboard.alerts.firstMatch.exists ? springboard.alerts.firstMatch : app.alerts.firstMatch
            guard alert.waitForExistence(timeout: 3) else { throw ProbeError("No alert is on screen") }
            let buttons = alert.buttons.allElementsBoundByIndex
            guard !buttons.isEmpty else { throw ProbeError("The alert has no buttons") }
            let yes = ["Allow", "Allow While Using App", "Allow Once", "OK", "Continue", "Open", "Yes"]
            let no = ["Don’t Allow", "Don't Allow", "Cancel", "Not Now", "No", "Close"]
            let words = accept ? yes : no
            let pick = buttons.first { words.contains($0.label) } ?? (accept ? buttons.last! : buttons.first!)
            pick.tap()
        }
    }

    // MARK: Threads

    /// Runs [block] on the main thread, where XCUITest works, and turns what XCUITest reported wrong into an error.
    @discardableResult
    private func ui<T>(_ block: () throws -> T) throws -> T {
        try onMain {
            issues.removeAll()
            let result = try block()
            if !issues.isEmpty { throw ProbeError(issues.joined(separator: "; ")) }
            return result
        }
    }

    private func onMain<T>(_ block: () throws -> T) rethrows -> T {
        if Thread.isMainThread { return try block() }
        return try DispatchQueue.main.sync { try block() }
    }

    /// Gives the app a moment to react before the next read.
    private func settle() { Thread.sleep(forTimeInterval: 0.3) }

    private func log(_ line: String) {
        logs.append(line)
        if logs.count > 200 { logs.removeFirst(logs.count - 200) }
    }
}
