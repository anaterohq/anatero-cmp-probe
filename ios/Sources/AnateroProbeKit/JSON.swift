import Foundation

/// JSON in and out, as probe's other platforms write it: `nil` is `null`, numbers stay numbers, anything else is its
/// description.
public enum JSON {
    public static func data(_ value: Any?) -> Data {
        let normalized = normalize(value)
        if JSONSerialization.isValidJSONObject(normalized) {
            return (try? JSONSerialization.data(withJSONObject: normalized, options: [.withoutEscapingSlashes, .sortedKeys])) ?? Data("null".utf8)
        }
        // A bare value: wrap it in an array, then drop the brackets.
        guard let wrapped = try? JSONSerialization.data(withJSONObject: [normalized], options: [.withoutEscapingSlashes]) else { return Data("null".utf8) }
        return wrapped.dropFirst().dropLast()
    }

    public static func string(_ value: Any?) -> String { String(decoding: data(value), as: UTF8.self) }

    public static func parse(_ data: Data) -> Any? {
        guard !data.isEmpty else { return nil }
        return try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])
    }

    /// The body as an object; empty when it is empty or not an object.
    public static func object(_ data: Data) -> [String: Any] { parse(data) as? [String: Any] ?? [:] }

    /// Turns Swift values into what `JSONSerialization` takes: optionals unwrapped, `nil` as `NSNull`.
    public static func normalize(_ value: Any?) -> Any {
        guard let value = unwrap(value) else { return NSNull() }
        // Numbers parsed from JSON stay as they are: a 1 must not turn into true.
        if type(of: value) is NSNumber.Type, let n = value as? NSNumber { return n }
        switch value {
        case is NSNull: return value
        case let b as Bool: return b
        case let s as String: return s
        case let n as Int: return n
        case let n as Int64: return n
        case let n as UInt16: return Int(n)
        case let n as Double: return n.isFinite ? n : String(describing: n)
        case let n as Float: return Double(n)
        case let n as CGFloat: return Double(n)
        case let n as NSNumber: return n
        case let d as [String: Any?]: return d.mapValues { normalize($0) }
        case let d as [String: Any]: return d.mapValues { normalize($0) }
        case let a as [Any?]: return a.map { normalize($0) }
        case let a as [Any]: return a.map { normalize($0) }
        default: return String(describing: value)
        }
    }

    /// `Optional<Any>` hidden inside `Any` unwrapped, or nil.
    public static func unwrap(_ value: Any?) -> Any? {
        guard let value else { return nil }
        let mirror = Mirror(reflecting: value)
        if mirror.displayStyle == .optional {
            guard let inner = mirror.children.first?.value else { return nil }
            return unwrap(inner)
        }
        return value
    }
}

extension Dictionary where Key == String, Value == Any {
    public func string(_ key: String) -> String? { self[key] as? String }

    public func double(_ key: String) -> Double? { (self[key] as? NSNumber)?.doubleValue }

    public func int(_ key: String) -> Int? { (self[key] as? NSNumber)?.intValue }

    public func object(_ key: String) -> [String: Any]? { self[key] as? [String: Any] }
}
