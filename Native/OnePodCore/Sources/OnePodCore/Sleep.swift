import Foundation

/// When the sleep timer stops the music.
public enum SleepSetting: String, Codable, Equatable, Sendable, CaseIterable {
    case off
    /// The song, the episode or the book's chapter that is playing is the last.
    case endOfTrack
    case min15, min30, min45, min60, min90, min120

    public var minutes: Int? {
        switch self {
        case .off, .endOfTrack: return nil
        case .min15: return 15
        case .min30: return 30
        case .min45: return 45
        case .min60: return 60
        case .min90: return 90
        case .min120: return 120
        }
    }

    public var title: String {
        switch self {
        case .off: return "Off"
        case .endOfTrack: return "End of song"
        case .min120: return "2 hours"
        default: return "\(minutes ?? 0) min"
        }
    }

    /// The setting some steps of the wheel along. It stops at either end.
    public func stepped(by steps: Int) -> SleepSetting {
        let all = Self.allCases
        let place = all.firstIndex(of: self) ?? 0
        return all[min(max(place + steps, 0), all.count - 1)]
    }

    /// The setting after this one, and from the last back to off.
    public var next: SleepSetting {
        self == Self.allCases.last ? .off : stepped(by: 1)
    }
}

/// Stops the music after a while, or when the song ends. The sound goes down over the last seconds,
/// so its stopping wakes nobody.
public struct SleepTimer: Equatable, Sendable {
    /// Seconds the sound takes to go down.
    public static let fade: TimeInterval = 20

    public private(set) var setting = SleepSetting.off
    private var ends: Date?

    public init() {}

    public mutating func set(_ setting: SleepSetting, at now: Date) {
        self.setting = setting
        ends = setting.minutes.map { now + TimeInterval($0 * 60) }
    }

    /// Seconds left, or nil when it is off or waits for the song to end.
    public func left(at now: Date) -> TimeInterval? {
        ends.map { max(0, $0.timeIntervalSince(now)) }
    }

    /// How loud the music plays now, from 1 down to 0.
    public func level(at now: Date) -> Double {
        left(at: now).map { min(1, $0 / Self.fade) } ?? 1
    }

    /// Whether the time is up. Whoever stops the music then sets the timer to off.
    public func isDue(at now: Date) -> Bool {
        left(at: now) == 0
    }

    /// The song ended. True when that was to be the last, and then the timer is off again.
    public mutating func trackEnded() -> Bool {
        guard setting == .endOfTrack else { return false }
        setting = .off
        return true
    }
}
