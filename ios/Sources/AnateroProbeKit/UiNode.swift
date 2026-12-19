import Foundation

/// One element on screen, the same shape as probe's other platforms: [id] is its `accessibilityIdentifier`, [name]
/// what VoiceOver says, [text] a field's content. Bounds are in screen points.
public struct UiNode: Equatable {
    public var index: Int
    public var id: String?
    public var role: String?
    public var name: String?
    public var text: String?
    public var x: Double
    public var y: Double
    public var width: Double
    public var height: Double
    public var focused: Bool
    public var enabled: Bool
    /// `on`, `off` or `mixed` for switches and checkboxes; nil for anything that can't be toggled.
    public var checked: String?
    public var selected: Bool?

    public init(index: Int = 0, id: String? = nil, role: String? = nil, name: String? = nil, text: String? = nil,
                x: Double, y: Double, width: Double, height: Double,
                focused: Bool = false, enabled: Bool = true, checked: String? = nil, selected: Bool? = nil) {
        self.index = index
        self.id = id
        self.role = role
        self.name = name
        self.text = text
        self.x = x
        self.y = y
        self.width = width
        self.height = height
        self.focused = focused
        self.enabled = enabled
        self.checked = checked
        self.selected = selected
    }

    public var centerX: Double { x + width / 2 }
    public var centerY: Double { y + height / 2 }

    public func says(_ words: String) -> Bool {
        (name?.contains(words) ?? false) || (text?.contains(words) ?? false)
    }

    /// One short line, the way `probe dumpUiTree` prints it.
    public var label: String {
        let parts: [String?] = [
            id.map { "[\($0)]" }, role, name.map { "\"\($0)\"" },
            text.flatMap { $0.isEmpty ? nil : "= \"\($0)\"" }, checked.map { "(\($0))" },
            enabled ? nil : "disabled", selected == true ? "selected" : nil,
        ]
        let line = parts.compactMap { $0 }.joined(separator: " ")
        return line.isEmpty ? "#\(index)" : line
    }

    public var dictionary: [String: Any?] {
        ["index": index, "id": id, "role": role, "name": name, "text": text,
         "x": x, "y": y, "width": width, "height": height,
         "focused": focused, "enabled": enabled, "checked": checked, "selected": selected]
    }
}

/// What to act on: by [id], by [role] and [name] (exact), by [text] (contained in the name or a field's text), or by
/// coordinates. [index] picks among several matches, counting from 0.
public struct Target: Equatable, CustomStringConvertible {
    public var id: String?
    public var role: String?
    public var name: String?
    public var text: String?
    public var index: Int
    public var x: Double?
    public var y: Double?

    public init(id: String? = nil, role: String? = nil, name: String? = nil, text: String? = nil, index: Int = 0, x: Double? = nil, y: Double? = nil) {
        self.id = id
        self.role = role
        self.name = name
        self.text = text
        self.index = index
        self.x = x
        self.y = y
    }

    public var isPoint: Bool { x != nil && y != nil }
    public var isEmpty: Bool { id == nil && role == nil && name == nil && text == nil && !isPoint }

    public func matches(_ nodes: [UiNode]) -> [UiNode] {
        nodes.filter { e in
            (id == nil || e.id == id) && (role == nil || e.role == role) && (name == nil || e.name == name) && (text == nil || e.says(text!))
        }
    }

    public func pick(_ nodes: [UiNode]) -> UiNode? {
        let found = matches(nodes)
        return index < found.count ? found[index] : nil
    }

    public var description: String {
        [id.map { "id=\($0)" }, role.map { "role=\($0)" }, name.map { "name=\"\($0)\"" }, text.map { "text~\"\($0)\"" },
         index > 0 ? "index=\(index)" : nil, x.map { "x=\($0)" }, y.map { "y=\($0)" }].compactMap { $0 }.joined(separator: " ")
    }

    /// A target from a JSON value, or nil when it names nothing. A plain string means `{ text: … }`.
    public static func from(_ value: Any?) -> Target? {
        if let s = value as? String { return Target(text: s) }
        guard let m = value as? [String: Any] else { return nil }
        let t = Target(id: m.string("id"), role: m.string("role"), name: m.string("name"), text: m.string("text"),
                       index: m.int("index") ?? 0, x: m.double("x"), y: m.double("y"))
        return t.isEmpty ? nil : t
    }
}

/// A failure the caller can act on: no such element, nothing to go back to. Answered as a 404.
public struct ProbeError: Error, CustomStringConvertible {
    public let message: String
    public let status: Int

    public init(_ message: String, status: Int = 404) {
        self.message = message
        self.status = status
    }

    /// A tool this platform doesn't have: answered as 501.
    public static func unsupported(_ tool: String, _ why: String) -> ProbeError {
        ProbeError("\(tool) isn't available on iOS: \(why)", status: 501)
    }

    public var description: String { message }
}
