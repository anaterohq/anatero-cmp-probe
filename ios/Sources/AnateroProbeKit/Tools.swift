import Foundation

/// Probe's tools, by the names every platform uses (`probe-model`'s `Tool`). The path is `/` + the name; reads are GET.
public enum ProbeTools {
    public static let reads: Set<String> = [
        "dumpUiTree", "getScreenshot", "getCurrentRoute", "getBackStack", "getNavigationMap", "dumpAnalyticsEvents",
        "dumpScreenViews", "systemAccessStatus", "systemDumpTree", "dumpViewModels", "appInfo", "logs",
    ]

    /// The tools the app answers itself, from what it reported: the runner hands these to the app's own server.
    public static let fromTheApp: Set<String> = [
        "getCurrentRoute", "getBackStack", "pressBack", "pressHome", "hideSoftKeyboard",
        "dumpAnalyticsEvents", "dumpScreenViews", "clearScreenViews",
        "dumpViewModels", "getState", "waitForState", "dumpTrace", "logs",
    ]

    public static func method(_ tool: String) -> String { reads.contains(tool) ? "GET" : "POST" }

    /// The port an app's debug build listens on, unless `ANATERO_PROBE_APP_PORT` says otherwise.
    public static let defaultAppPort: UInt16 = 4252

    /// The runner's port, the one `probe` calls, unless `PROBE_PORT` says otherwise (the same default as `probe web`).
    public static let defaultRunnerPort: UInt16 = 4250

    /// The environment variable the runner passes the app's port in.
    public static let appPortVariable = "ANATERO_PROBE_APP_PORT"
}

/// Who may call a probe server (`probe-model`'s `ProbeAccess`): the runner's and the app's both listen on 127.0.0.1
/// only, and answer a call only when its `Host` is `127.0.0.1:<port>` or `localhost:<port>`, it carries no `Origin`
/// (browsers add one to the calls pages make), and it brings the run's token, a random one the CLI makes. The CLI
/// hands it to the runner (`TEST_RUNNER_PROBE_TOKEN`), and the runner to the app it launches ([tokenVariable]).
public enum ProbeAccess {
    /// The header that carries the token.
    public static let tokenHeader = "X-Anatero-Probe-Token"

    /// The environment variable that gives the app its token.
    public static let tokenVariable = "ANATERO_PROBE_TOKEN"

    /// The status a refused call gets.
    public static let refusedStatus = 403

    /// The token in [tokenVariable], nil when it is missing or empty.
    public static var environmentToken: String? {
        guard let value = getenv(tokenVariable).map({ String(cString: $0) }), !value.isEmpty else { return nil }
        return value
    }

    /// Why a call must be refused, or nil when it may be answered. [expected] is the run's token: nil refuses all.
    public static func refusal(port: UInt16, host: String?, origin: String?, token: String?, expected: String?) -> String? {
        let allowed = ["127.0.0.1:\(port)", "localhost:\(port)"]
        guard let host, allowed.contains(host.trimmingCharacters(in: .whitespaces).lowercased()) else {
            return "probe answers only calls to 127.0.0.1:\(port) or localhost:\(port), not to \(host ?? "no host")"
        }
        if let origin { return "probe answers no call from a web page (this one came from \(origin))" }
        guard let expected, !expected.isEmpty else {
            return "probe has no token for this run, so it answers nothing: launch the app through probe ios, or give it \(tokenVariable)"
        }
        guard let token, sameToken(token, expected) else {
            return "probe answers only calls with this run's token. Call it with the probe command, which sends it"
        }
        return nil
    }

    private static func sameToken(_ given: String, _ expected: String) -> Bool {
        let a = Array(given.utf8), b = Array(expected.utf8)
        var difference = a.count ^ b.count
        for i in 0..<b.count { difference |= Int(b[i] ^ (i < a.count ? a[i] : 0)) }
        return difference == 0
    }
}

/// One analytics event the app logged, and whether its analytics sent it. Screen views are named `screen_view`, with
/// the screen in `screen_name`.
public struct LoggedEvent {
    public static let screenView = "screen_view"
    public static let screenName = "screen_name"

    public let name: String
    public let params: [String: Any?]
    public let sent: Bool
    public let atMillis: Int64

    public init(name: String, params: [String: Any?], sent: Bool, atMillis: Int64) {
        self.name = name
        self.params = params
        self.sent = sent
        self.atMillis = atMillis
    }

    public var dictionary: [String: Any?] { ["name": name, "params": params, "sent": sent, "atMillis": atMillis] }
}

public func nowMillis() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
