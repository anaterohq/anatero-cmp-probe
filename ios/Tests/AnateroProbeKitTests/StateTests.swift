import XCTest
@testable import AnateroProbeKit

private struct Lamp { let id: String; var on: Bool }
private struct LampsState { var lamps: [Lamp]; var filter: Filter; var error: String? }
private enum Filter { case all, lit }
private enum Load { case loading, failed(reason: String) }

final class StateTests: XCTestCase {
    func testFieldsAreDottedPathsAsText() {
        let fields = StateFields.of(LampsState(lamps: [Lamp(id: "porch", on: true)], filter: .lit, error: nil))
        XCTAssertEqual(fields["lamps.count"], "1")
        XCTAssertEqual(fields["filter"], "lit")
        XCTAssertEqual(fields["error"], "null")
        XCTAssertNotNil(fields["lamps"])
    }

    func testPlainValuesAndEnumsWithPayloads() {
        XCTAssertEqual(StateFields.of(true), ["value": "true"])
        XCTAssertEqual(StateFields.of("Garden"), ["value": "Garden"])
        let failed = StateFields.of(Load.failed(reason: "offline"))
        XCTAssertEqual(failed["value"], "failed")
        XCTAssertEqual(failed["failed.reason"], "offline")
    }

    func testRecorderNamesOwnersAndTracesChanges() throws {
        let recorder = StateRecorder()
        let a = NSObject(), b = NSObject()
        recorder.report(a, name: "Lamps", value: LampsState(lamps: [], filter: .all, error: nil))
        recorder.report(b, name: "Lamps", value: LampsState(lamps: [], filter: .all, error: nil))
        recorder.report(a, name: "Lamps", value: LampsState(lamps: [], filter: .all, error: nil))
        recorder.report(a, name: "Lamps", value: LampsState(lamps: [], filter: .lit, error: nil))
        XCTAssertEqual(recorder.viewModels().map { $0["id"] as? String }, ["Lamps#1", "Lamps#2"])
        XCTAssertEqual(try recorder.stateOf("Lamps#1")["id"] as? String, "Lamps#1")
        XCTAssertEqual(try recorder.stateOf("Lamps")["id"] as? String, "Lamps#2")

        let entries = recorder.trace()["entries"] as! [[String: Any?]]
        XCTAssertEqual(entries.map { $0["kind"] as? String }, ["created", "created", "state"])
        let changes = entries[2]["changes"] as! [String: [String: String?]]
        XCTAssertEqual(changes["filter"]?["to"], "lit")

        recorder.cleared(b)
        XCTAssertEqual(recorder.viewModels().count, 1)
        XCTAssertThrowsError(try recorder.stateOf("Nope"))
    }

    func testStateMatchComparesAsText() throws {
        let recorder = StateRecorder()
        let owner = NSObject()
        recorder.report(owner, name: "Lamps", value: LampsState(lamps: [Lamp(id: "a", on: false)], filter: .all, error: nil))
        let state = try recorder.stateOf(nil)
        let expected = StateMatch.expected(["fields": ["lamps.count": NSNumber(value: 1), "error": NSNull()], "field": "filter", "is": "all"])
        XCTAssertEqual(StateMatch.mismatches(state, expected), [])
        XCTAssertEqual(StateMatch.mismatches(state, ["lamps.count": "2"]), ["lamps.count is 1, not 2"])
        XCTAssertThrowsError(try StateMatch.waitFor(["lamps.count": "2"], timeoutMs: 150) { try recorder.stateOf(nil) })
    }

    func testBooleansFromJsonAreTrueAndFalse() {
        let body = JSON.object(Data(#"{"fields": {"lamp.on": true, "n": 3}}"#.utf8))
        XCTAssertEqual(StateMatch.expected(body), ["lamp.on": "true", "n": "3"])
    }
}

final class StackTests: XCTestCase {
    func testPushPushPopFollowsWhatIsAlive() {
        let stack = ScreenStack()
        let lamps = NSObject(), lamp = NSObject(), add = NSObject()
        stack.appeared(lamps, .init(screen: "Lamps"))
        stack.appeared(lamp, .init(screen: "Lamp"))
        XCTAssertEqual(stack.stack.map(\.screen), ["Lamps", "Lamp"])
        stack.appeared(add, .init(screen: "AddLamp"))
        XCTAssertEqual(stack.top?.screen, "AddLamp")
        stack.removed(add)
        XCTAssertEqual(stack.top?.screen, "Lamp")
        stack.removed(lamp)
        stack.appeared(lamps, .init(screen: "Lamps"))
        XCTAssertEqual(stack.stack.map(\.screen), ["Lamps"])
    }

    func testReportedNavigationWins() {
        let stack = ScreenStack()
        stack.appeared(NSObject(), .init(screen: "Lamps"))
        stack.report([.init(screen: "Lamps"), .init(screen: "Lamp", address: "lantern://lamps/porch")])
        XCTAssertEqual(stack.top, .init(screen: "Lamp", address: "lantern://lamps/porch"))
    }
}

final class TargetTests: XCTestCase {
    private let nodes = [
        UiNode(index: 0, id: "lamps_screen_porch_row", role: "button", name: "Porch, Off", x: 0, y: 100, width: 300, height: 44),
        UiNode(index: 1, id: nil, role: "text", name: "Porch", x: 16, y: 110, width: 60, height: 20),
        UiNode(index: 2, id: "lamp_screen_power_switch", role: "switch", name: "Power", x: 0, y: 200, width: 360, height: 44, checked: "off"),
    ]

    func testPicksByIdTextRoleAndIndex() {
        XCTAssertEqual(Target.from(["id": "lamps_screen_porch_row"])?.pick(nodes)?.index, 0)
        XCTAssertEqual(Target.from("Porch")?.pick(nodes)?.index, 0)
        XCTAssertEqual(Target.from(["text": "Porch", "index": NSNumber(value: 1)])?.pick(nodes)?.index, 1)
        XCTAssertEqual(Target.from(["role": "switch", "name": "Power"])?.pick(nodes)?.checked, "off")
        XCTAssertNil(Target.from([:] as [String: Any]))
        XCTAssertEqual(Target.from(["x": NSNumber(value: 10), "y": NSNumber(value: 20)])?.isPoint, true)
    }

    func testNavigationMapRecordsWhereActionsLed() {
        let map = NavigationMap()
        map.declare([["screen": "Lamps", "address": "lantern://lamps"], ["screen": "Lamp"]])
        map.seen("Lamps", nodes)
        map.led("Lamps", "lamps_screen_porch_row", "Lamp")
        let screens = map.dictionary["screens"] as! [[String: Any?]]
        XCTAssertEqual(screens.map { $0["screen"] as? String }, ["Lamps", "Lamp"])
        let actions = screens[0]["actions"] as! [[String: Any?]]
        XCTAssertEqual(actions.first?["id"] as? String, "lamps_screen_porch_row")
        XCTAssertEqual(actions.first?["leadsTo"] as? [String], ["Lamp"])
    }
}

final class HTTPTests: XCTestCase {
    func testParsesHeadAndBody() {
        let request = HTTPServer.parse(head: "POST /tap HTTP/1.1\r\nHost: x\r\nContent-Length: 14", rest: Data(#"{"target":"#.utf8)) { n in
            XCTAssertEqual(n, 4)
            return Data(#""a"}xx"#.utf8).prefix(n)
        }
        XCTAssertEqual(request?.method, "POST")
        XCTAssertEqual(request?.path, "/tap")
        XCTAssertEqual(request?.json["target"] as? String, "a")
    }

    func testRefusesANegativeOrHugeLength() {
        for length in ["-5", "\(HTTPServer.maxBody + 1)"] {
            let request = HTTPServer.parse(head: "POST /tap HTTP/1.1\r\nContent-Length: \(length)", rest: Data("{}".utf8)) { _ in
                XCTFail("Read a body it should have refused")
                return Data()
            }
            XCTAssertNil(request)
        }
    }

    func testServesOnLoopback() throws {
        let server = try HTTPServer(port: 0, token: "t0ken") { request in
            .json(["path": request.path, "got": request.json["text"] ?? nil])
        }
        defer { server.stop() }
        let answer = HTTPClient.call(port: server.port, token: "t0ken", method: "POST", path: "/setText?x=1", body: JSON.data(["text": "Garden"]))
        XCTAssertEqual(answer?.status, 200)
        let body = JSON.object(answer!.body)
        XCTAssertEqual(body["path"] as? String, "/setText")
        XCTAssertEqual(body["got"] as? String, "Garden")
        XCTAssertThrowsError(try HTTPServer(port: server.port, token: "t0ken") { _ in .ok })
    }

    func testRefusesCallsWithoutTheRunsToken() throws {
        let server = try HTTPServer(port: 0, token: "t0ken") { _ in .ok }
        defer { server.stop() }
        XCTAssertEqual(HTTPClient.call(port: server.port, token: nil, method: "GET", path: "/appInfo", body: Data())?.status, 403)
        XCTAssertEqual(HTTPClient.call(port: server.port, token: "guess", method: "GET", path: "/appInfo", body: Data())?.status, 403)
        XCTAssertEqual(HTTPClient.call(port: server.port, token: "t0ken", method: "GET", path: "/appInfo", body: Data())?.status, 200)
    }

    func testRefusesAnotherHostOrAWebPage() {
        let port: UInt16 = 4250
        func status(_ headers: [String: String], token: String? = "t0ken") -> Int {
            HTTPServer.answer(HTTPRequest(method: "GET", path: "/appInfo", body: Data(), headers: headers), port: port, token: token) { _ in .ok }.status
        }
        let right = ["x-anatero-probe-token": "t0ken"]
        XCTAssertEqual(status(right.merging(["host": "127.0.0.1:4250"]) { a, _ in a }), 200)
        XCTAssertEqual(status(right.merging(["host": "localhost:4250"]) { a, _ in a }), 200)
        XCTAssertEqual(status(right.merging(["host": "rebound.example:4250"]) { a, _ in a }), 403)
        XCTAssertEqual(status(right), 403)
        XCTAssertEqual(status(right.merging(["host": "127.0.0.1:4250", "origin": "https://attacker.example"]) { a, _ in a }), 403)
        XCTAssertEqual(status(right.merging(["host": "127.0.0.1:4250"]) { a, _ in a }, token: nil), 403)
    }

    func testParsesHeadersByLowercasedName() {
        let request = HTTPServer.parse(head: "GET /logs HTTP/1.1\r\nHost: 127.0.0.1:4250\r\nX-Anatero-Probe-Token: abc", rest: Data()) { _ in Data() }
        XCTAssertEqual(request?.header("host"), "127.0.0.1:4250")
        XCTAssertEqual(request?.header(ProbeAccess.tokenHeader), "abc")
    }

    func testJsonWritesNullsAndNumbers() {
        XCTAssertEqual(JSON.string(["a": nil, "b": 1, "c": true] as [String: Any?]), #"{"a":null,"b":1,"c":true}"#)
        XCTAssertEqual(JSON.string(JSON.parse(Data("[1,true]".utf8))), "[1,true]")
    }
}
