import XCTest
import AnateroProbeKit

/// Probe's iOS runner, the twin of Appium's WebDriverAgent: one UI test that never ends, serving probe's HTTP calls
/// on 127.0.0.1 (the simulator shares the Mac's) and turning them into XCUITest taps, typing, swipes and reads, the
/// springboard's alerts included. What the app reports itself (screens, events, state) it asks the app's own server.
///
/// Started by `probe ios` and `probe run-flow --ios`, which pass, as `TEST_RUNNER_` variables:
/// `PROBE_BUNDLE_ID` (the app to drive), `PROBE_PORT` (4250), `PROBE_APP_PORT` (4252), `PROBE_LAUNCH` (0: don't), and
/// `PROBE_TOKEN`, the run's token ([ProbeAccess]): the runner answers only calls that bring it, and launches the app
/// with it in `ANATERO_PROBE_TOKEN`. An app launched some other way needs that variable set to the same token.
final class ProbeRunner: XCTestCase {
    private var driver: Driver!

    override func setUp() {
        continueAfterFailure = true
    }

    /// XCUITest reports a failed interaction as an issue: keep it as the call's error instead of failing the run.
    override func record(_ issue: XCTIssue) {
        if let driver {
            driver.issues.append(issue.compactDescription)
        } else {
            super.record(issue)
        }
    }

    func testServe() throws {
        let env = ProcessInfo.processInfo.environment
        let port = env["PROBE_PORT"].flatMap(UInt16.init) ?? ProbeTools.defaultRunnerPort
        let appPort = env["PROBE_APP_PORT"].flatMap(UInt16.init) ?? ProbeTools.defaultAppPort
        guard let bundleId = env["PROBE_BUNDLE_ID"], !bundleId.isEmpty else {
            XCTFail("probe-runner needs the app's bundle id: TEST_RUNNER_PROBE_BUNDLE_ID=com.example.app")
            return
        }
        guard let token = env["PROBE_TOKEN"], !token.isEmpty else {
            XCTFail("probe-runner needs the run's token: TEST_RUNNER_PROBE_TOKEN, which probe ios passes")
            return
        }
        driver = Driver(bundleId: bundleId, appPort: appPort, token: token)
        if env["PROBE_LAUNCH"] != "0" { driver.launch(arguments: [], environment: [:]) }
        let server = try HTTPServer(port: port, token: token) { [driver] request in driver!.handle(request) }
        print("probe-runner: driving \(bundleId) on http://127.0.0.1:\(server.port)")
        // Keep the main run loop turning: XCUITest calls run on it, sent there from the server's threads.
        while !driver.stopped {
            RunLoop.current.run(mode: .default, before: Date().addingTimeInterval(0.2))
        }
        server.stop()
    }
}
