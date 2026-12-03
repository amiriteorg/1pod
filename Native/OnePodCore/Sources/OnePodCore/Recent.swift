import Foundation

/// The last few things used, kept whatever else happens, the least recently used going first
/// when there are too many. A cache that lets things go under pressure is fine for what nobody
/// looks at, but what is on screen must stay: let go, it is made again, and its arrival draws the
/// screen again, which can ask for the next thing let go, and so on without end.
public struct RecentItems<Value> {
    public let capacity: Int
    private var values: [String: Value] = [:]
    private var order: [String] = []

    public init(capacity: Int) {
        self.capacity = max(1, capacity)
    }

    public var count: Int { values.count }

    /// The value, which becomes the most recently used.
    public mutating func value(for key: String) -> Value? {
        guard let value = values[key] else { return nil }
        touch(key)
        return value
    }

    public mutating func set(_ value: Value, for key: String) {
        values[key] = value
        touch(key)
        while order.count > capacity {
            values.removeValue(forKey: order.removeFirst())
        }
    }

    public mutating func remove(_ key: String) {
        values.removeValue(forKey: key)
        order.removeAll { $0 == key }
    }

    public mutating func removeAll() {
        values = [:]
        order = []
    }

    private mutating func touch(_ key: String) {
        if let at = order.lastIndex(of: key) { order.remove(at: at) }
        order.append(key)
    }
}
