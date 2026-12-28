import Foundation

// Small things that make spoken audio go by itself: coming back a little before where it was
// left, the newest episodes of every show in one list, and which episodes to fetch or let go.

/// How far to step back when a book or an episode goes on after a pause. The longer it was, the
/// more of the thread is lost.
public func smartRewind(after pause: TimeInterval) -> TimeInterval {
    switch pause {
    case ..<30: return 0
    case ..<300: return 3
    case ..<3600: return 10
    case ..<86_400: return 20
    default: return 30
    }
}

/// How many of a show's newest episodes are fetched by themselves.
public enum AutoDownload: String, Codable, Equatable, Sendable, CaseIterable {
    case off
    case newest
    case newestThree

    public var count: Int {
        switch self {
        case .off: return 0
        case .newest: return 1
        case .newestThree: return 3
        }
    }

    public var title: String {
        switch self {
        case .off: return "Off"
        case .newest: return "Newest"
        case .newestThree: return "Newest 3"
        }
    }
}

/// An episode in Latest Episodes, with the show it is from.
public struct LatestEpisode: Equatable, Sendable {
    public var episode: PodcastEpisode
    public var show: PodcastRef

    public init(episode: PodcastEpisode, show: PodcastRef) {
        self.episode = episode
        self.show = show
    }
}

/// The newest episodes over all shows: those part heard first, the one heard last on top, then
/// the ones not heard, newest first. Heard ones are left out, and so are those older than a month
/// that were never fetched. `state` is nil for an episode that is not on the phone.
public func latestEpisodes(
    _ shows: [(show: PodcastRef, episodes: [PodcastEpisode])],
    now: Date,
    limit: Int = 40,
    state: (PodcastEpisode) -> (state: ListenState, updatedMillis: Int64)?
) -> [LatestEpisode] {
    var going: [(at: Int64, entry: LatestEpisode)] = []
    var fresh: [(date: Date, entry: LatestEpisode)] = []
    let oldest = now.addingTimeInterval(-30 * 86_400)
    for (show, episodes) in shows {
        for episode in episodes {
            let entry = LatestEpisode(episode: episode, show: show)
            let date = episode.published ?? .distantPast
            switch state(episode) {
            case nil: if date >= oldest, date <= now.addingTimeInterval(86_400) { fresh.append((date, entry)) }
            case (.unplayed, _)?: fresh.append((date, entry))
            case (.inProgress, let at)?: going.append((at, entry))
            case (.played, _)?: break
            }
        }
    }
    let first = going.enumerated().sorted { ($0.element.at, $1.offset) > ($1.element.at, $0.offset) }.map(\.element.entry)
    let then = fresh.enumerated().sorted { $0.element.date != $1.element.date ? $0.element.date > $1.element.date : $0.offset < $1.offset }.map(\.element.entry)
    return Array((first + then).prefix(max(0, limit)))
}

/// The episodes of one show to fetch: of its newest few, those not on the phone, not heard and
/// not let go before. A show nothing was ever fetched from starts with its newest one only, so
/// turning this on does not fill the phone.
public func episodesToFetch(_ episodes: [PodcastEpisode], keep: AutoDownload, onPhone: Set<String>, letGo: Set<String>) -> [PodcastEpisode] {
    let known = episodes.contains { onPhone.contains($0.id) || letGo.contains($0.id) }
    return episodes.prefix(known ? keep.count : min(1, keep.count)).filter { !onPhone.contains($0.id) && !letGo.contains($0.id) }
}
