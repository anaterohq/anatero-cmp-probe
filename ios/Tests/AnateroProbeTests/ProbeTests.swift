import XCTest
import AnateroProbeKit
@testable import AnateroProbe

/// The in-app half the way a UIKit app uses it: start, report screens, state and events, and read them back over
/// HTTP as the runner does.
final class ProbeTests: XCTestCase {
    private struct ListState { var lamps: [String]; var busy: Bool }
    private final class Screen {}

    private static let port: UInt16 = 4299
    private static let token = "app-test-token"
    private var backs = 0

    private func get(_ tool: String, _ body: [String: Any] = [:]) -> (Int, [String: Any]) {
        let answer = HTTPClient.call(port: Self.port, token: Self.token, method: ProbeTools.method(tool), path: "/\(tool)", body: JSON.data(body))
        return (answer?.status ?? 0, answer.map { JSON.object($0.body) } ?? [:])
    }

    func testReportsWhatTheAppTellsIt() throws {
        XCTAssertTrue(Probe.enabled)
        setenv(ProbeAccess.tokenVariable, Self.token, 1)
        Probe.start(ProbeApp("Lantern", version: "1.0", port: Self.port, onBack: { self.backs += 1 }))
        Probe.reportScreens([ProbeScreen("Lamps", address: "lantern://lamps"), ProbeScreen("Lamp")])

        let list = Screen(), detail = Screen()
        Probe.screenAppeared("Lamps", owner: list)
        Probe.screenAppeared("Lamp", address: "lantern://lamps/porch", owner: detail)
        XCTAssertEqual((get("getCurrentRoute").1["route"] as? [String: Any])?.string("screen"), "Lamp")
        Probe.screenRemoved(owner: detail)
        Probe.screenAppeared("Lamps", owner: list)
        XCTAssertEqual((get("getBackStack").1["backStack"] as? [[String: Any]])?.map { $0.string("screen") }, ["Lamps"])

        let model = Screen()
        Probe.reportState("Lamps", ListState(lamps: ["porch"], busy: true), owner: model)
        DispatchQueue.global().asyncAfter(deadline: .now() + 0.3) {
            Probe.reportState("Lamps", ListState(lamps: ["porch", "desk"], busy: false), owner: model)
        }
        let (status, state) = get("waitForState", ["viewModel": "Lamps", "fields": ["busy": false, "lamps.count": 2], "timeoutMs": 3000])
        XCTAssertEqual(status, 200)
        XCTAssertEqual(state.string("id"), "Lamps#1")
        let (missing, error) = get("getState", ["viewModel": "Nope"])
        XCTAssertEqual(missing, 404)
        XCTAssertNotNil(error.string("error"))

        Probe.reportEvent("screen_view", ["screen_name": "Lamps"], sent: true)
        Probe.reportEvent("lamp_switched", ["on": true], sent: false)
        XCTAssertEqual((get("dumpScreenViews").1["screenViews"] as? [Any])?.count, 1)
        XCTAssertEqual((get("dumpAnalyticsEvents").1["events"] as? [Any])?.count, 2)

        let back = expectation(description: "onBack runs on the main thread")
        DispatchQueue.global().async {
            XCTAssertEqual(self.get("pressBack").1["handled"] as? Bool, true)
            back.fulfill()
        }
        wait(for: [back], timeout: 5)
        XCTAssertEqual(backs, 1)
        XCTAssertEqual(get("pressHome").1["handled"] as? Bool, false)

        let trace = get("dumpTrace").1["entries"] as? [[String: Any]] ?? []
        XCTAssertEqual(trace.compactMap { $0.string("kind") }, ["screen", "screen", "screen", "created", "state"])
        XCTAssertEqual((get("appInfo").1).string("platform"), "ios")
    }
}
