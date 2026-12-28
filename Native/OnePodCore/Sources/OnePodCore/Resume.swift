import Foundation

/// Where the listener is in one podcast episode, and whether it has been heard.
public struct ResumePoint: Codable, Equatable, Sendable {
    public var position: TimeInterval
    public var duration: TimeInterval
    public var played: Bool
    public var updatedMillis: Int64

    public init(position: TimeInterval = 0, duration: TimeInterval = 0, played: Bool = false, updatedMillis: Int64 = 0) {
        self.position = position.isFinite ? max(0, position) : 0
        self.duration = duration.isFinite ? max(0, duration) : 0
        self.played = played
        self.updatedMillis = updatedMillis
    }
}

/// How an episode stands for the listener.
public enum ListenState: Equatable, Sendable {
    case unplayed
    case inProgress(left: TimeInterval)
    case played
}

/// Places in episodes, kept on the phone, so an episode goes on where it was left and its row
/// says whether it is new, part heard, or heard.
public struct ResumePoints: Codable, Equatable, Sendable {
    public var points: [String: ResumePoint]

    public init(points: [String: ResumePoint] = [:]) {
        self.points = points
    }

    private enum CodingKeys: String, CodingKey { case points }

    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        points = try box.decodeIfPresent([String: ResumePoint].self, forKey: .points) ?? [:]
    }

    /// Too little to come back to: the first seconds, or the last, which are credits and goodbyes.
    static let lead: TimeInterval = 10
    static let tail: TimeInterval = 15

    /// Where playback is now. Being there does not make an episode played; only reaching its end does.
    public mutating func note(_ id: TrackID, position: TimeInterval, duration: TimeInterval, atMillis: Int64) {
        guard position.isFinite, position >= 0 else { return }
        let before = points[id.rawValue]
        var point = before ?? ResumePoint()
        point.position = position
        if duration.isFinite, duration > 0 { point.duration = duration }
        // One that has not moved was heard when it was heard, however late it is noted again.
        if before == nil || abs((before?.position ?? 0) - position) >= 0.5 { point.updatedMillis = atMillis }
        // Listening again to one that was heard makes it part heard once more. One that stays loaded
        // at its end has not been started again.
        let atEnd = point.duration > 0 && position >= point.duration - Self.tail
        if point.played, position >= Self.lead, !atEnd { point.played = false }
        points[id.rawValue] = point
    }

    /// The episode played to its end.
    public mutating func finished(_ id: TrackID, atMillis: Int64) {
        mark(id, played: true, atMillis: atMillis)
    }

    public mutating func mark(_ id: TrackID, played: Bool, atMillis: Int64) {
        var point = points[id.rawValue] ?? ResumePoint()
        point.played = played
        point.position = 0
        point.updatedMillis = atMillis
        points[id.rawValue] = point
    }

    /// Where to start the episode, or nil to start at the beginning.
    public func resume(_ id: TrackID) -> TimeInterval? {
        guard let point = points[id.rawValue], !point.played, point.position >= Self.lead else { return nil }
        if point.duration > 0, point.position >= point.duration - Self.tail { return nil }
        return point.position
    }

    public func state(_ id: TrackID) -> ListenState {
        guard let point = points[id.rawValue] else { return .unplayed }
        if point.played { return .played }
        if resume(id) != nil { return .inProgress(left: max(0, point.duration - point.position)) }
        return .unplayed
    }

    public mutating func forget(_ ids: Set<TrackID>) {
        for id in ids { points[id.rawValue] = nil }
    }
}
