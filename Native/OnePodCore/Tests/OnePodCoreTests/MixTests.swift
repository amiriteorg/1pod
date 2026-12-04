import Foundation
import XCTest
@testable import OnePodCore

final class MixTests: XCTestCase {
    private static let utc: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }()

    /// Days since 1970 of a date on the calendar.
    private func dayNumber(_ year: Int, _ month: Int, _ day: Int) -> Int {
        let date = DateComponents(calendar: Self.utc, year: year, month: month, day: day).date!
        return Int(date.timeIntervalSince1970 / 86_400)
    }

    private func instant(_ text: String) -> Date {
        ISO8601DateFormatter().date(from: text)!
    }

    /// A library of songs by six artists, oldest first.
    private func library(_ count: Int, genres: [String] = [""]) -> [Track] {
        (0..<count).map { number in
            var track = sampleTrack(id: "song-\(number)", title: "Song \(number)", album: "Album \(number % 9)", artist: "Artist \(number % 6)")
            track.genre = genres[number % genres.count]
            return track
        }
    }

    func testTheDayTurnsAtLocalMidnight() throws {
        let copenhagen = try XCTUnwrap(TimeZone(identifier: "Europe/Copenhagen"))
        let losAngeles = try XCTUnwrap(TimeZone(identifier: "America/Los_Angeles"))
        let utc = try XCTUnwrap(TimeZone(identifier: "UTC"))
        let december4 = dayNumber(2026, 12, 4)

        // An hour ahead of UTC: the new day begins at 23:00 UTC, while the UTC count still says the 4th.
        XCTAssertEqual(localDay(at: instant("2026-12-04T22:59:59Z"), in: copenhagen), december4)
        XCTAssertEqual(localDay(at: instant("2026-12-04T23:00:00Z"), in: copenhagen), december4 + 1)
        XCTAssertEqual(Int(instant("2026-12-04T23:00:00Z").timeIntervalSince1970 / 86_400), december4, "the old count was still on the 4th")
        // Eight hours behind: the 4th lasts until 08:00 UTC on the 5th.
        XCTAssertEqual(localDay(at: instant("2026-12-05T07:59:59Z"), in: losAngeles), december4)
        XCTAssertEqual(localDay(at: instant("2026-12-05T08:00:00Z"), in: losAngeles), december4 + 1)
        // Summer time begins on 29 March in Copenhagen. That day is 23 hours long, and the next
        // midnight is at 22:00 UTC.
        let march29 = dayNumber(2026, 3, 29)
        XCTAssertEqual(localDay(at: instant("2026-03-28T23:00:00Z"), in: copenhagen), march29)
        XCTAssertEqual(localDay(at: instant("2026-03-29T21:59:59Z"), in: copenhagen), march29)
        XCTAssertEqual(localDay(at: instant("2026-03-29T22:00:00Z"), in: copenhagen), march29 + 1)
        // And it ends on 25 October: a day of 25 hours.
        let october25 = dayNumber(2026, 10, 25)
        XCTAssertEqual(localDay(at: instant("2026-10-24T22:00:00Z"), in: copenhagen), october25)
        XCTAssertEqual(localDay(at: instant("2026-10-25T22:59:59Z"), in: copenhagen), october25)
        XCTAssertEqual(localDay(at: instant("2026-10-25T23:00:00Z"), in: copenhagen), october25 + 1)
        // In UTC it is the plain count, before 1970 as well.
        XCTAssertEqual(localDay(at: instant("2026-12-04T23:59:59Z"), in: utc), december4)
        XCTAssertEqual(localDay(at: Date(timeIntervalSince1970: -1), in: utc), -1)
        XCTAssertEqual(localDay(at: Date(timeIntervalSince1970: 0), in: utc), 0)
    }

    func testADailyMixIsTheSameAllDayWhateverIsPlayed() {
        var tracks = library(60)
        var history: PlayHistory = [:]
        let day = dayNumber(2026, 12, 4)
        var kept = DailyMixes()
        let morning = madePlaylists(tracks: tracks, history: history, day: day, kept: &kept).tracks(.todaysMix)
        XCTAssertEqual(morning.count, 25)

        // Every song of the mix is heard during the day, and some are given stars.
        let noon = Int64(day) * 86_400_000 + 12 * 3_600_000
        for (place, track) in morning.enumerated() {
            recordPlay(&history, track: track.id, atMillis: noon + Int64(place) * 1_000)
            if place % 3 == 0 { setRating(&history, track: track.id, stars: 5) }
        }
        XCTAssertNotEqual(smartPlaylist(.todaysMix, tracks: tracks, history: history, day: day).map(\.id), morning.map(\.id),
                          "drawn again, the plays would give another list")
        let evening = madePlaylists(tracks: tracks, history: history, day: day, kept: &kept).tracks(.todaysMix)
        XCTAssertEqual(evening.map(\.id), morning.map(\.id), "the mix holds all day")

        // A song taken off the phone leaves the mix; the others keep their places.
        let gone = morning[3].id
        tracks.removeAll { $0.id == gone }
        let later = madePlaylists(tracks: tracks, history: history, day: day, kept: &kept).tracks(.todaysMix)
        XCTAssertEqual(later.map(\.id), morning.map(\.id).filter { $0 != gone })

        // Asked through the cache, as the app asks, it is the same list.
        let cache = MadePlaylistsCache()
        XCTAssertEqual(cache.playlists(tracks: tracks, history: history, day: day, kept: &kept).tracks(.todaysMix), later)
        recordPlay(&history, track: later[0].id, atMillis: noon + 3_600_000)
        XCTAssertEqual(cache.playlists(tracks: tracks, history: history, day: day, kept: &kept).tracks(.todaysMix), later)
    }

    func testADailyMixIsDrawnAgainTheNextDay() {
        let tracks = library(60)
        var history: PlayHistory = [:]
        let day = dayNumber(2026, 12, 4)
        var kept = DailyMixes()
        let today = madePlaylists(tracks: tracks, history: history, day: day, kept: &kept).tracks(.todaysMix)
        for track in today { recordPlay(&history, track: track.id, atMillis: Int64(day) * 86_400_000 + 3_600_000) }

        let tomorrow = madePlaylists(tracks: tracks, history: history, day: day + 1, kept: &kept).tracks(.todaysMix)
        XCTAssertEqual(kept.day, day + 1)
        XCTAssertNotEqual(tomorrow.map(\.id), today.map(\.id))
        XCTAssertEqual(tomorrow.map(\.id), smartPlaylist(.todaysMix, tracks: tracks, history: history, day: day + 1).map(\.id),
                       "a fresh draw, from the history as it stands at the turn of the day")
        XCTAssertLessThan(Set(tomorrow.map(\.id)).intersection(today.map(\.id)).count, 10, "what was heard yesterday mostly waits")
        // Then it holds through that day.
        for track in tomorrow { recordPlay(&history, track: track.id, atMillis: Int64(day + 1) * 86_400_000 + 3_600_000) }
        XCTAssertEqual(madePlaylists(tracks: tracks, history: history, day: day + 1, kept: &kept).tracks(.todaysMix), tomorrow)
        // A clock put back draws for that day again rather than showing a list kept for another.
        let back = madePlaylists(tracks: tracks, history: history, day: day, kept: &kept).tracks(.todaysMix)
        XCTAssertEqual(kept.day, day)
        XCTAssertEqual(back.count, 25)
    }

    func testAMissingOrDamagedFileKeepsNothing() throws {
        let tracks = library(40)
        let day = dayNumber(2026, 12, 4)
        XCTAssertEqual(DailyMixes.read(nil), DailyMixes())
        for damaged in ["", "not json", "{}", "[]", #"{"day":"monday","lists":{}}"#, #"{"day":20426}"#, #"{"day":20426,"lists":{"todaysMix":[1,2]}}"#, "\u{0}\u{1}"] {
            XCTAssertEqual(DailyMixes.read(Data(damaged.utf8)), DailyMixes(), damaged)
            var kept = DailyMixes.read(Data(damaged.utf8))
            XCTAssertEqual(madePlaylists(tracks: tracks, history: [:], day: day, kept: &kept).tracks(.todaysMix).count, 25, damaged)
        }

        var kept = DailyMixes()
        let drawn = madePlaylists(tracks: tracks, history: [:], day: day, kept: &kept).tracks(.todaysMix)
        let saved = try XCTUnwrap(kept.encoded())
        var reopened = DailyMixes.read(saved)
        XCTAssertEqual(reopened, kept, "what is written is read back")
        XCTAssertEqual(madePlaylists(tracks: tracks, history: ["song-1": PlayRecord(plays: 4, lastPlayedMillis: Int64(day) * 86_400_000)], day: day, kept: &reopened).tracks(.todaysMix), drawn)

        // Songs the file names that are not in the library are passed over.
        var stray = DailyMixes(day: day, lists: ["todaysMix": ["nowhere", drawn[0].id.rawValue, "song-999", drawn[1].id.rawValue]])
        XCTAssertEqual(madePlaylists(tracks: tracks, history: [:], day: day, kept: &stray).tracks(.todaysMix).map(\.id), [drawn[0].id, drawn[1].id])
        // When none of them is left, the mix is drawn again.
        var lost = DailyMixes(day: day, lists: ["todaysMix": ["nowhere", "song-999"]])
        XCTAssertEqual(madePlaylists(tracks: tracks, history: [:], day: day, kept: &lost).tracks(.todaysMix).count, 25)
        XCTAssertEqual(lost.lists["todaysMix"]?.count, 25)
        // A file from another day is not used.
        var old = DailyMixes(day: day - 1, lists: ["todaysMix": [drawn[0].id.rawValue]])
        XCTAssertEqual(madePlaylists(tracks: tracks, history: [:], day: day, kept: &old).tracks(.todaysMix).count, 25)
        XCTAssertEqual(old.day, day)
    }

    func testAnEmptyDrawIsNotKept() {
        let day = dayNumber(2026, 12, 4)
        var kept = DailyMixes()
        XCTAssertTrue(madePlaylists(tracks: [], history: [:], day: day, kept: &kept).tracks(.todaysMix).isEmpty)
        XCTAssertNil(kept.lists["todaysMix"])
        // The first songs come in later that day, and the mix is there at once.
        XCTAssertEqual(madePlaylists(tracks: library(8), history: [:], day: day, kept: &kept).tracks(.todaysMix).count, 8)
    }

    func testEachCollectionKeepsItsOwnMix() {
        let day = dayNumber(2026, 12, 4)
        let owned = library(30)
        let demo = (0..<3).map { sampleTrack(id: "demo-\($0)", title: "Demo \($0)", artist: "Demo") }
        var kept = DailyMixes()
        let mine = madePlaylists(tracks: owned, history: [:], day: day, scope: "owned", kept: &kept).tracks(.todaysMix)
        XCTAssertEqual(madePlaylists(tracks: demo, history: [:], day: day, scope: "demo", kept: &kept).tracks(.todaysMix).count, 3)
        XCTAssertEqual(madePlaylists(tracks: owned, history: [:], day: day, scope: "owned", kept: &kept).tracks(.todaysMix), mine)
        XCTAssertNotNil(kept.lists["owned/todaysMix"])
    }

    func testForgottenFavoritesAreLovedSongsNotHeardForSixtyDays() {
        let day = dayNumber(2026, 12, 4)
        let dayMillis: Int64 = 86_400_000
        let start = Int64(day) * dayMillis
        var tracks = library(9)
        tracks[8].available = false
        let history: PlayHistory = [
            "song-0": PlayRecord(plays: 5, lastPlayedMillis: start - 90 * dayMillis),
            "song-1": PlayRecord(plays: 3, lastPlayedMillis: start - 61 * dayMillis),
            // Played often, but lately.
            "song-2": PlayRecord(plays: 10, lastPlayedMillis: start - 10 * dayMillis),
            // Played twice, but given four stars.
            "song-3": PlayRecord(plays: 2, lastPlayedMillis: start - 100 * dayMillis, rating: 4),
            // Neither played enough nor liked enough.
            "song-4": PlayRecord(plays: 2, lastPlayedMillis: start - 200 * dayMillis, rating: 3),
            // Five stars and never counted as heard.
            "song-5": PlayRecord(plays: 0, lastPlayedMillis: 0, rating: 5),
            // Exactly sixty days before today began is within the sixty days.
            "song-6": PlayRecord(plays: 4, lastPlayedMillis: start - 60 * dayMillis),
            "song-7": PlayRecord(plays: 4, lastPlayedMillis: start - 60 * dayMillis - 1),
            "song-8": PlayRecord(plays: 9, lastPlayedMillis: 1),
        ]
        func ids(_ history: PlayHistory) -> [String] {
            smartPlaylist(.forgottenFavorites, tracks: tracks, history: history, day: day).map(\.id.rawValue)
        }
        XCTAssertEqual(ids(history), ["song-0", "song-7", "song-1", "song-3", "song-5"], "most played first; the missing song is left off")
        XCTAssertEqual(SmartPlaylist.forgottenFavorites.title, "Forgotten Favorites")

        // Not a daily list: heard again today, a song leaves it at once.
        var heard = history
        recordPlay(&heard, track: tracks[0].id, atMillis: start + 3_600_000)
        XCTAssertEqual(ids(heard), ["song-7", "song-1", "song-3", "song-5"])
        var kept = DailyMixes()
        XCTAssertEqual(madePlaylists(tracks: tracks, history: heard, day: day, kept: &kept).tracks(.forgottenFavorites).map(\.id.rawValue), ids(heard))
        XCTAssertNil(kept.lists["forgottenFavorites"])

        // On a tie, more stars first, then the one heard longest ago.
        let ties: PlayHistory = [
            "song-0": PlayRecord(plays: 3, lastPlayedMillis: start - 70 * dayMillis),
            "song-1": PlayRecord(plays: 3, lastPlayedMillis: start - 80 * dayMillis),
            "song-2": PlayRecord(plays: 3, lastPlayedMillis: start - 65 * dayMillis, rating: 4),
        ]
        XCTAssertEqual(ids(ties), ["song-2", "song-1", "song-0"])

        // At most fifty.
        let many = library(80)
        let loved = Dictionary(uniqueKeysWithValues: many.map { ($0.id.rawValue, PlayRecord(plays: 3, lastPlayedMillis: 1)) })
        XCTAssertEqual(smartPlaylist(.forgottenFavorites, tracks: many, history: loved, day: day).count, 50)
    }
}
