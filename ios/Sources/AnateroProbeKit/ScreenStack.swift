import Foundation

/// The back stack, from the screens alive in the view hierarchy. Each `.probeScreen` lives as long as its view: a
/// screen covered by a pushed one is still alive, and leaves when it is popped. The stack is the live screens in the
/// order they last appeared, so the one on top is the one shown last: pushed, presented, or come back to.
///
/// An app with its own navigation model can report the stack instead (`Probe.reportNavigation`), which then wins.
public final class ScreenStack {
    public struct Route: Equatable {
        public let screen: String
        public let address: String?

        public init(screen: String, address: String? = nil) {
            self.screen = screen
            self.address = address
        }

        public var dictionary: [String: Any?] { ["screen": screen, "address": address] }
    }

    private struct Entry {
        let owner: ObjectIdentifier
        var route: Route
        var appeared: Int
    }

    private var entries: [Entry] = []
    private var explicit: [Route]?
    private var tick = 0
    private let lock = NSLock()

    public init() {}

    /// [owner]'s screen appeared, or appeared again after what covered it left.
    public func appeared(_ owner: AnyObject, _ route: Route) {
        lock.lock()
        defer { lock.unlock() }
        tick += 1
        let key = ObjectIdentifier(owner)
        if let i = entries.firstIndex(where: { $0.owner == key }) {
            entries[i].route = route
            entries[i].appeared = tick
        } else {
            entries.append(Entry(owner: key, route: route, appeared: tick))
        }
    }

    /// [owner]'s screen left the hierarchy.
    public func removed(_ owner: AnyObject) { removed(ownerKey: ObjectIdentifier(owner)) }

    /// The same, from the owner's `deinit`.
    public func removed(ownerKey key: ObjectIdentifier) {
        lock.lock()
        defer { lock.unlock() }
        entries.removeAll { $0.owner == key }
    }

    /// The whole stack, as the app's own navigation knows it, bottom first.
    public func report(_ stack: [Route]) {
        lock.lock()
        defer { lock.unlock() }
        explicit = stack
    }

    /// Bottom first; the last one is the screen on top.
    public var stack: [Route] {
        lock.lock()
        defer { lock.unlock() }
        return explicit ?? entries.sorted { $0.appeared < $1.appeared }.map(\.route)
    }

    public var top: Route? { stack.last }
}
