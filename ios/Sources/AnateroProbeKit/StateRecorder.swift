import Foundation

/// A state's fields by dotted path, each as text, the way flows compare them: `lamps.count: 3`, `error: null`,
/// `filter: all`. Structs and classes give nested paths; an enum is its case name, with its payload under it;
/// collections are whole, with their `count` beside them. A value with no fields is one field, `value`.
public enum StateFields {
    public static func of(_ value: Any) -> [String: String] {
        var out: [String: String] = [:]
        flatten("", value, &out, depth: 0)
        return out
    }

    /// A value as flows write it: `true`, `null`, `3`, a string as it is.
    public static func text(_ value: Any?) -> String {
        guard let value = JSON.unwrap(value) else { return "null" }
        switch value {
        case let b as Bool: return b ? "true" : "false"
        case let s as String: return s
        case let d as Double where d.rounded() == d && abs(d) < 1e15: return String(Int64(d))
        default:
            let mirror = Mirror(reflecting: value)
            if mirror.displayStyle == .enum, mirror.children.isEmpty { return "\(value)" }
            return String(describing: value)
        }
    }

    private static func flatten(_ prefix: String, _ value: Any, _ out: inout [String: String], depth: Int) {
        let key = prefix.isEmpty ? "value" : prefix
        func path(_ label: String) -> String { prefix.isEmpty ? label : "\(prefix).\(label)" }
        let mirror = Mirror(reflecting: value)
        switch mirror.displayStyle {
        case .optional:
            if let inner = mirror.children.first?.value { flatten(prefix, inner, &out, depth: depth) } else { out[key] = "null" }
        case .enum:
            guard let payload = mirror.children.first else {
                out[key] = "\(value)"
                return
            }
            let name = payload.label ?? "\(value)"
            out[key] = name
            if depth < maxDepth { flatten(path(name), payload.value, &out, depth: depth + 1) }
        case .struct, .class, .tuple:
            let children = Array(mirror.children)
            if children.isEmpty || depth >= maxDepth {
                out[key] = String(describing: value)
                return
            }
            for (i, child) in children.enumerated() {
                var label = child.label ?? "\(i)"
                if label.hasPrefix(".") { label.removeFirst() }
                // A property wrapper (@Published, @State) keeps its value one level down.
                if label.hasPrefix("_") { label.removeFirst() }
                flatten(path(label), wrapped(child.value), &out, depth: depth + 1)
            }
        case .collection, .set, .dictionary:
            out[key] = String(describing: value)
            out[path("count")] = String(mirror.children.count)
        default:
            out[key] = text(value)
        }
    }

    private static func wrapped(_ value: Any) -> Any {
        let mirror = Mirror(reflecting: value)
        if let inner = mirror.children.first(where: { $0.label == "wrappedValue" || $0.label == "_value" }) { return inner.value }
        return value
    }

    private static let maxDepth = 8

    /// `{ "lamps.count": { "from": "2", "to": "3" } }`: the fields that differ between two states.
    public static func diff(_ old: [String: String], _ new: [String: String]) -> [String: [String: String?]] {
        var out: [String: [String: String?]] = [:]
        for key in Set(old.keys).union(new.keys) where old[key] != new[key] {
            out[key] = ["from": old[key], "to": new[key]]
        }
        return out
    }
}

/// A state as probe keeps it: its text and its fields, taken once.
public struct StateSnapshot: Equatable {
    public let state: String
    public let fields: [String: String]

    public init(_ value: Any) {
        state = String(describing: value)
        fields = StateFields.of(value)
    }
}

/// What the app's states did, for `dumpViewModels`, `getState`, `waitForState` and `dumpTrace`: the states alive
/// now (each `.probeState` or `Probe.reportState` owner, named `LampList#1`), and one numbered trace of their changes
/// mixed with the screens the app showed. The same answers as the Compose probe's ViewModels. Thread-safe.
public final class StateRecorder {
    private final class Live {
        let id: String
        let name: String
        var state: String
        var fields: [String: String]
        let since: Int64

        init(id: String, name: String, state: String, fields: [String: String], since: Int64) {
            self.id = id
            self.name = name
            self.state = state
            self.fields = fields
            self.since = since
        }
    }

    private let capacity: Int
    private var live: [(owner: ObjectIdentifier, entry: Live)] = []
    private var counters: [String: Int] = [:]
    private var trace: [[String: Any?]] = []
    private var seq: Int64 = 0
    private let lock = NSLock()

    public init(capacity: Int = 1000) { self.capacity = capacity }

    /// [owner] reports [value] under [name]: the first time it appears, after that a change when it differs.
    public func report(_ owner: AnyObject, name: String, value: Any, at: Int64 = nowMillis()) {
        report(owner, name: name, snapshot: StateSnapshot(value), at: at)
    }

    public func report(_ owner: AnyObject, name: String, snapshot: StateSnapshot, at: Int64 = nowMillis()) {
        let state = snapshot.state
        let fields = snapshot.fields
        lock.lock()
        defer { lock.unlock() }
        let key = ObjectIdentifier(owner)
        if let entry = live.first(where: { $0.owner == key })?.entry {
            guard entry.state != state || entry.fields != fields else { return }
            let changes = StateFields.diff(entry.fields, fields)
            entry.state = state
            entry.fields = fields
            add(["kind": "state", "viewModel": entry.id, "changes": changes], at)
        } else {
            let n = (counters[name] ?? 0) + 1
            counters[name] = n
            let entry = Live(id: "\(name)#\(n)", name: name, state: state, fields: fields, since: at)
            live.append((key, entry))
            add(["kind": "created", "viewModel": entry.id, "state": state], at)
        }
    }

    /// [owner] is gone.
    public func cleared(_ owner: AnyObject, at: Int64 = nowMillis()) { cleared(ownerKey: ObjectIdentifier(owner), at: at) }

    /// The same, from the owner's `deinit`.
    public func cleared(ownerKey key: ObjectIdentifier, at: Int64 = nowMillis()) {
        lock.lock()
        defer { lock.unlock() }
        guard let i = live.firstIndex(where: { $0.owner == key }) else { return }
        let entry = live.remove(at: i).entry
        add(["kind": "cleared", "viewModel": entry.id], at)
    }

    /// The app showed [screen].
    public func screen(_ screen: String, address: String?, at: Int64 = nowMillis()) {
        lock.lock()
        defer { lock.unlock() }
        add(["kind": "screen", "screen": screen, "address": address], at)
    }

    public func viewModels() -> [[String: Any?]] {
        lock.lock()
        defer { lock.unlock() }
        return live.map { ["id": $0.entry.id, "name": $0.entry.name, "loading": false, "sinceMillis": $0.entry.since, "state": $0.entry.state] }
    }

    /// The state [which] names, by id (`LampList#2`) or name, the newest when several share it; nil picks the newest.
    public func stateOf(_ which: String?) throws -> [String: Any?] {
        lock.lock()
        defer { lock.unlock() }
        guard !live.isEmpty else { throw ProbeError("No state is reported. Is the app reporting it (.probeState or Probe.reportState)?") }
        let entry: Live
        if let which {
            guard let found = live.last(where: { $0.entry.id == which || $0.entry.name == which })?.entry else {
                throw ProbeError("No state named \(which). Alive: \(live.map(\.entry.id).joined(separator: ", "))")
            }
            entry = found
        } else {
            entry = live.last!.entry
        }
        return ["id": entry.id, "name": entry.name, "loading": false, "state": entry.state, "fields": entry.fields]
    }

    /// The trace after [since], at most the last [limit] entries, only [which]'s when set (screens always stay).
    public func trace(since: Int64 = -1, limit: Int = 200, which: String? = nil) -> [String: Any?] {
        lock.lock()
        defer { lock.unlock() }
        let picked = trace.filter { e in
            guard let s = e["seq"] as? Int64, s > since else { return false }
            guard let which, e["kind"] as? String != "screen" else { return true }
            let id = e["viewModel"] as? String ?? ""
            return id == which || id.split(separator: "#").first.map(String.init) == which
        }
        return ["entries": Array(picked.suffix(limit)), "next": seq - 1]
    }

    private func add(_ entry: [String: Any?], _ at: Int64) {
        var e = entry
        e["seq"] = seq
        e["atMillis"] = at
        seq += 1
        trace.append(e)
        if trace.count > capacity { trace.removeFirst(trace.count - capacity) }
    }
}

/// What `getState` checks and `waitForState` waits for: fields by dotted path, compared as text. `@state` is the
/// whole state. From a call's `fields`, or `field` and `is`.
public enum StateMatch {
    public static let whole = "@state"

    public static func expected(_ body: [String: Any]) -> [String: String] {
        var out: [String: String] = [:]
        (body["fields"] as? [String: Any])?.forEach { out[$0.key] = text($0.value) }
        if body.keys.contains("is") { out[body.string("field") ?? whole] = text(body["is"]) }
        return out
    }

    public static func mismatches(_ state: [String: Any?], _ expected: [String: String]) -> [String] {
        let fields = (state["fields"] ?? nil) as? [String: String] ?? [:]
        return expected.sorted { $0.key < $1.key }.compactMap { path, want in
            let actual = path == whole ? (state["state"] ?? nil).map { "\($0)" } : fields[path]
            guard let actual else { return "\(path): no such field. It has: \(fields.keys.sorted().joined(separator: ", "))" }
            return actual == want ? nil : "\(path) is \(actual), not \(want)"
        }
    }

    /// Reads with [read] every 100 ms until [expected] matches, and returns that state; fails after [timeoutMs].
    public static func waitFor(_ expected: [String: String], timeoutMs: Int, read: () throws -> [String: Any?]) throws -> [String: Any?] {
        guard !expected.isEmpty else { throw ProbeError("waitForState needs fields, or field and is") }
        let start = Date()
        while true {
            let why: String
            do {
                let state = try read()
                let wrong = mismatches(state, expected)
                if wrong.isEmpty { return state }
                why = "\((state["id"] ?? nil).map { "\($0)" } ?? "?"): \(wrong.joined(separator: "; "))"
            } catch let e as ProbeError {
                why = e.message
            }
            if Date().timeIntervalSince(start) * 1000 >= Double(timeoutMs) { throw ProbeError("After \(timeoutMs) ms, \(why)") }
            Thread.sleep(forTimeInterval: 0.1)
        }
    }

    private static func text(_ v: Any?) -> String {
        guard let v = JSON.unwrap(v), !(v is NSNull) else { return "null" }
        if type(of: v) is NSNumber.Type, let n = v as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return n.boolValue ? "true" : "false" }
            let d = n.doubleValue
            return d.rounded() == d ? String(Int64(d)) : "\(d)"
        }
        return StateFields.text(v)
    }
}
