import Foundation

/// The navigation map, built while probe drives the app: the screens the app declares, the elements that can be
/// acted on, seen on each, and where each one led when it was tapped. The same shape as probe's other platforms.
public final class NavigationMap {
    private var declared: [(screen: String, address: String?, signIn: Bool)] = []
    private var actions: [String: [String]] = [:]
    private var order: [String] = []
    private var leads: [String: [String]] = [:]
    private let lock = NSLock()

    public init() {}

    /// The screens the app declared, as its `getNavigationMap` lists them.
    public func declare(_ screens: [[String: Any]]) {
        lock.lock()
        defer { lock.unlock() }
        declared = screens.compactMap { s in
            guard let name = s.string("screen") else { return nil }
            return (name, s.string("address"), s["signIn"] as? Bool ?? false)
        }
    }

    /// Elements that can be acted on, seen on [screen].
    public func seen(_ screen: String, _ nodes: [UiNode]) {
        let ids = nodes.filter { $0.id != nil && $0.enabled && NavigationMap.actionable($0) }.compactMap(\.id)
        guard !ids.isEmpty else { return }
        lock.lock()
        defer { lock.unlock() }
        ids.forEach { add(screen, $0) }
    }

    /// [action] on [from] was tapped and the app showed [to] afterwards (the same screen when nothing moved).
    public func led(_ from: String, _ action: String, _ to: String) {
        lock.lock()
        defer { lock.unlock() }
        add(from, action)
        var list = leads["\(from)\u{0}\(action)"] ?? []
        if !list.contains(to) { list.append(to) }
        leads["\(from)\u{0}\(action)"] = list
    }

    private func add(_ screen: String, _ id: String) {
        if actions[screen] == nil {
            actions[screen] = []
            order.append(screen)
        }
        if !actions[screen]!.contains(id) { actions[screen]!.append(id) }
    }

    public var dictionary: [String: Any?] {
        lock.lock()
        defer { lock.unlock() }
        var names = declared.map(\.screen)
        order.forEach { if !names.contains($0) { names.append($0) } }
        return ["screens": names.map { name -> [String: Any?] in
            let s = declared.first { $0.screen == name }
            return [
                "screen": name, "address": s?.address, "signIn": s?.signIn ?? false, "visited": actions[name] != nil,
                "actions": (actions[name] ?? []).map { id -> [String: Any?] in ["id": id, "leadsTo": leads["\(name)\u{0}\(id)"]] },
            ]
        }]
    }

    static let actionableRoles: Set<String> = ["button", "link", "checkbox", "switch", "radio", "tab", "menuitem", "textbox", "combobox", "option", "cell"]
    static let suffixes = ["_button", "_text_field", "_tab", "_switch", "_checkbox", "_link", "_item", "_row", "_chip"]

    static func actionable(_ node: UiNode) -> Bool {
        (node.role.map(actionableRoles.contains) ?? false) || suffixes.contains { node.id?.hasSuffix($0) ?? false }
    }
}
