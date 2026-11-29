import Foundation

public struct WheelGesture: Equatable, Sendable {
    public static let stops = 24
    public static let step = Double.pi / 12
    public static let dragThreshold = 0.15

    public private(set) var lastAngle: Double
    public private(set) var remainder: Double
    public private(set) var distance: Double
    public private(set) var moved: Bool

    public init(angle: Double) {
        lastAngle = angle
        remainder = 0
        distance = 0
        moved = false
    }

    public mutating func rotate(to angle: Double) -> Int {
        var diff = angle - lastAngle
        if diff > .pi { diff -= 2 * .pi }
        if diff < -.pi { diff += 2 * .pi }
        lastAngle = angle
        remainder += diff
        distance += abs(diff)
        if distance > Self.dragThreshold { moved = true }
        let steps = Int(remainder / Self.step)
        if steps != 0 {
            remainder -= Double(steps) * Self.step
        }
        return steps
    }
}
