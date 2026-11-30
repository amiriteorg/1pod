import Foundation

/// A line too long for the space it is shown in, read by sliding it past.
///
/// It waits, moves left at a steady pace with a soft start and a soft stop, and comes round to
/// where it began: the line is drawn twice, `gap` apart, so the end of one lap looks exactly
/// like the start of the next.
public struct Marquee: Equatable, Sendable {
    /// Width of the whole line.
    public var text: Double
    /// Width it is shown in.
    public var box: Double
    /// Space between the end of the line and its second copy.
    public var gap: Double
    /// Points a second, once it is moving.
    public var speed: Double
    /// Seconds it stands still at the start of every lap.
    public var hold: Double
    /// Seconds it takes to reach its pace, and to leave it.
    public var ramp: Double

    public init(text: Double, box: Double, gap: Double, speed: Double, hold: Double = 1, ramp: Double = 0.35) {
        self.text = text
        self.box = box
        self.gap = gap
        self.speed = speed
        self.hold = hold
        self.ramp = ramp
    }

    public var overflows: Bool { text.isFinite && box.isFinite && box > 0 && text > box + 0.5 }

    /// How far one lap carries the line.
    public var lap: Double { text + max(0, gap) }

    /// How far the line has moved left, `seconds` after it came to rest on screen.
    public func offset(at seconds: Double) -> Double {
        guard overflows, speed > 0, seconds.isFinite, seconds > 0 else { return 0 }
        let distance = lap
        let soft = min(max(0, ramp), distance / speed)
        let travel = distance / speed + soft
        let period = max(0, hold) + travel
        let moving = seconds.truncatingRemainder(dividingBy: period) - max(0, hold)
        guard moving > 0 else { return 0 }
        if soft > 0, moving < soft { return 0.5 * speed * moving * moving / soft }
        if moving <= travel - soft { return 0.5 * speed * soft + speed * (moving - soft) }
        let left = travel - moving
        return distance - (soft > 0 ? 0.5 * speed * left * left / soft : 0)
    }
}
