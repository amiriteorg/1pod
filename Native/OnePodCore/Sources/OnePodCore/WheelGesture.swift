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
        let steps = Self.wholeSteps(remainder)
        if steps != 0 {
            remainder -= Double(steps) * Self.step
        }
        return steps
    }

    private static func wholeSteps(_ remainder: Double) -> Int {
        let ratio = remainder / step
        let nearest = ratio.rounded(.toNearestOrAwayFromZero)
        if abs(ratio - nearest) < 1e-9 { return Int(nearest) }
        return Int(ratio)
    }
}

/// How far a turn of the wheel goes through a long list. Turned slowly, a step is a row. Kept
/// turning fast, each step takes more and more rows, so the far end of a few thousand songs is some
/// turns away and not hundreds. Slowing down, turning back or resting gives the single rows back.
public struct WheelSpin: Equatable, Sendable {
    /// Lists of up to this many rows always move a row a step.
    public static let longList = 40
    /// Steps a second from which the wheel counts as spinning: about half a turn.
    static let fast = 13.0
    /// Seconds without a step after which it is at rest.
    static let rest = 0.35

    /// Rows a step takes now. Above one the list is running.
    public private(set) var stride = 1
    /// Steps turned fast, all one way.
    private var run = 0
    private var direction = 0
    private var pace = 0.0
    private var last: TimeInterval?

    public init() {}

    /// The rows some steps move through a list of `count`, at a time in seconds that only goes up.
    public mutating func rows(steps: Int, count: Int, at now: TimeInterval) -> Int {
        guard steps != 0 else { return 0 }
        let gap = last.map { now - $0 } ?? .infinity
        last = now
        if gap > Self.rest || steps.signum() != direction {
            run = 0
            pace = 0
        } else {
            // Steps come unevenly, so the pace is taken over the last few.
            pace += (Double(abs(steps)) / max(gap, 0.004) - pace) * 0.4
            run = pace >= Self.fast ? run + abs(steps) : run / 3
        }
        direction = steps.signum()
        let most = min(max(count / 100, 2), 40)
        stride = count > Self.longList ? min(most, 1 + run * run / 300) : 1
        return steps * stride
    }
}

public struct WheelPoint: Equatable, Sendable {
    public var angle: Double
    public var unitRadius: Double

    public init(angle: Double, unitRadius: Double) {
        self.angle = angle
        self.unitRadius = unitRadius
    }
}

public enum WheelControl: Equatable, Hashable, Sendable, CaseIterable {
    case menu
    case previous
    case next
    case play
    case select
}

public enum WheelEvent: Equatable, Sendable {
    case down(WheelPoint)
    case move(WheelPoint)
    case up(WheelPoint)
}

public struct WheelEffect: Equatable, Sendable {
    public var steps: Int
    public var action: WheelControl?
    public var centerDown: Bool

    public init(steps: Int, action: WheelControl?, centerDown: Bool) {
        self.steps = steps
        self.action = action
        self.centerDown = centerDown
    }
}

public struct WheelSession: Equatable, Sendable {
    public static let centerUnitRadius = 0.18

    private var hold: Hold?

    private struct Hold: Equatable {
        var gesture: WheelGesture?
        var origin: WheelControl?
        var dragged: Bool
        var onRing: Bool
    }

    public init() {}

    public mutating func send(_ event: WheelEvent, diameter: Double) -> WheelEffect {
        switch event {
        case .down(let point):
            return begin(point, diameter: diameter)
        case .move(let point):
            guard hold != nil else { return WheelEffect(steps: 0, action: nil, centerDown: false) }
            return advance(point)
        case .up(let point):
            return finish(point, diameter: diameter)
        }
    }

    private mutating func begin(_ point: WheelPoint, diameter: Double) -> WheelEffect {
        let onRing = point.unitRadius >= Self.centerUnitRadius
        hold = Hold(
            gesture: onRing ? WheelGesture(angle: point.angle) : nil,
            origin: control(at: point, diameter: diameter),
            dragged: false,
            onRing: onRing
        )
        return WheelEffect(steps: 0, action: nil, centerDown: !onRing)
    }

    private mutating func advance(_ point: WheelPoint) -> WheelEffect {
        guard var current = hold else {
            return WheelEffect(steps: 0, action: nil, centerDown: false)
        }
        if !current.onRing {
            if point.unitRadius < Self.centerUnitRadius {
                hold = current
                return WheelEffect(steps: 0, action: nil, centerDown: true)
            }
            current.onRing = true
            current.dragged = true
            current.gesture = WheelGesture(angle: point.angle)
            hold = current
            return WheelEffect(steps: 0, action: nil, centerDown: false)
        }
        guard var gesture = current.gesture else {
            current.gesture = WheelGesture(angle: point.angle)
            hold = current
            return WheelEffect(steps: 0, action: nil, centerDown: false)
        }
        let steps = gesture.rotate(to: point.angle)
        if gesture.moved { current.dragged = true }
        current.gesture = gesture
        hold = current
        return WheelEffect(steps: steps, action: nil, centerDown: false)
    }

    private mutating func finish(_ point: WheelPoint, diameter: Double) -> WheelEffect {
        let current = hold
        hold = nil
        guard let current, !current.dragged else {
            return WheelEffect(steps: 0, action: nil, centerDown: false)
        }
        let released = control(at: point, diameter: diameter)
        let action = current.origin == released ? released : nil
        return WheelEffect(steps: 0, action: action, centerDown: false)
    }
}

public enum WheelKey: Equatable, Hashable, Sendable, CaseIterable {
    case up
    case down
    case left
    case right
    case escape
    case enter
    case space
}

public enum WheelCommand: Equatable, Sendable {
    case steps(Int)
    case control(WheelControl)
}

public func command(for key: WheelKey) -> WheelCommand {
    switch key {
    case .up: return .steps(-1)
    case .down: return .steps(1)
    case .left: return .control(.previous)
    case .right: return .control(.next)
    case .escape: return .control(.menu)
    case .enter: return .control(.select)
    case .space: return .control(.play)
    }
}

public func accessibilityLabel(for control: WheelControl) -> String {
    switch control {
    case .menu: return "Menu or back"
    case .previous: return "Previous track or item"
    case .next: return "Next track or item"
    case .play: return "Play or pause"
    case .select: return "Select or switch seek mode"
    }
}

public func accessibilityLabel(for key: WheelKey) -> String {
    switch command(for: key) {
    case .control(let control):
        return accessibilityLabel(for: control)
    case .steps(let steps):
        return steps < 0 ? "Move up" : "Move down"
    }
}

public enum SensoryOutput: Equatable, Sendable {
    case selectionTick
    case centerImpact
    case click
}

public func sensoryOutputs(haptic: HapticCue?, click: Bool) -> [SensoryOutput] {
    var outputs: [SensoryOutput] = []
    switch haptic {
    case .selection:
        outputs.append(.selectionTick)
    case .centerPress:
        outputs.append(.centerImpact)
    case nil:
        break
    }
    if click { outputs.append(.click) }
    return outputs
}

public struct WheelTarget: Equatable, Sendable {
    public var control: WheelControl
    public var x: Double
    public var y: Double
    public var width: Double
    public var height: Double

    public init(control: WheelControl, x: Double, y: Double, width: Double, height: Double) {
        self.control = control
        self.x = x
        self.y = y
        self.width = width
        self.height = height
    }
}

public func wheelTargets(diameter: Double) -> [WheelTarget] {
    let specs: [(WheelControl, Double, Double, Double, Double)] = [
        (.menu, 0.31, 0.00, 0.38, 0.26),
        (.previous, 0.00, 0.36, 0.25, 0.28),
        (.next, 0.75, 0.36, 0.25, 0.28),
        (.play, 0.31, 0.74, 0.38, 0.26),
        (.select, 0.32, 0.32, 0.36, 0.36),
    ]
    return specs.map { control, x, y, width, height in
        fittedTarget(
            control: control,
            x: x * diameter,
            y: y * diameter,
            width: width * diameter,
            height: height * diameter,
            diameter: diameter
        )
    }
}

public func control(at point: WheelPoint, diameter: Double) -> WheelControl? {
    guard diameter > 0 else { return nil }
    if point.unitRadius < WheelSession.centerUnitRadius { return .select }
    let x = diameter * (0.5 + cos(point.angle) * point.unitRadius)
    let y = diameter * (0.5 + sin(point.angle) * point.unitRadius)
    let hits = wheelTargets(diameter: diameter).filter { target in
        target.control != .select
            && x >= target.x
            && y >= target.y
            && x < target.x + target.width
            && y < target.y + target.height
    }
    return hits.min { lhs, rhs in
        distanceSquared(lhs, x: x, y: y) < distanceSquared(rhs, x: x, y: y)
    }?.control
}

private func fittedTarget(
    control: WheelControl,
    x: Double,
    y: Double,
    width: Double,
    height: Double,
    diameter: Double
) -> WheelTarget {
    var width = max(width, 44)
    var height = max(height, 44)
    var x = x
    var y = y
    if width > diameter { width = max(diameter, 0) }
    if height > diameter { height = max(diameter, 0) }
    if x + width > diameter { x = max(0, diameter - width) }
    if y + height > diameter { y = max(0, diameter - height) }
    if x < 0 { x = 0 }
    if y < 0 { y = 0 }
    return WheelTarget(control: control, x: x, y: y, width: width, height: height)
}

private func distanceSquared(_ target: WheelTarget, x: Double, y: Double) -> Double {
    let dx = x - (target.x + target.width / 2)
    let dy = y - (target.y + target.height / 2)
    return dx * dx + dy * dy
}

/// Turns raw gravity readings into the small tilt that moves the light across the player.
///
/// However the phone is being held counts as level: the filter follows that resting pose
/// slowly and reports only how far the phone has moved off it. A held angle therefore
/// settles back to zero instead of leaving the player skewed, hand tremor is smoothed out,
/// and a sharp turn cannot push the result past one in either direction.
public struct TiltFilter: Equatable, Sendable {
    public private(set) var x = 0.0
    public private(set) var y = 0.0
    private var restX = 0.0
    private var restY = 0.0
    private var primed = false

    /// Share of the gap to the resting pose closed per sample. About three seconds at 60 a second.
    static let settle = 0.006
    /// Tilt per g off the resting pose. Full deflection takes roughly 25 degrees.
    static let gain = 2.4
    /// Share of the gap to the target closed per sample. About a sixth of a second at 60 a second.
    static let follow = 0.10
    /// Movement off the resting pose smaller than this, in g, is hand tremor and is ignored. About one degree.
    static let tremor = 0.02

    public init() {}

    /// What is left of a movement once the tremor band is taken off it.
    private static func past(_ movement: Double) -> Double {
        movement > 0 ? max(0, movement - tremor) : min(0, movement + tremor)
    }

    @discardableResult
    public mutating func feed(gravityX: Double, gravityY: Double) -> (x: Double, y: Double) {
        // A reading that is not a number is dropped. Taken in, it would poison the resting
        // pose and the tilt would never move again.
        guard gravityX.isFinite, gravityY.isFinite, abs(gravityX) < 16, abs(gravityY) < 16 else { return (x, y) }
        guard primed else {
            primed = true
            restX = gravityX
            restY = gravityY
            return (0, 0)
        }
        restX += (gravityX - restX) * Self.settle
        restY += (gravityY - restY) * Self.settle
        let targetX = min(1, max(-1, Self.past(gravityX - restX) * Self.gain))
        let targetY = min(1, max(-1, Self.past(gravityY - restY) * Self.gain))
        x += (targetX - x) * Self.follow
        y += (targetY - y) * Self.follow
        return (x, y)
    }
}
