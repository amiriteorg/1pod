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

    // MARK: Genre and mood mixes

    /// Songs in the order they were added: so many of each genre, by six artists.
    private func songs(_ counts: [(genre: String, count: Int)]) -> [Track] {
        var tracks: [Track] = []
        for (genre, count) in counts {
            for _ in 0..<count {
                let number = tracks.count
                var track = sampleTrack(id: "song-\(number)", title: "Song \(number)", album: "Album \(number % 9)", artist: "Artist \(number % 6)")
                track.genre = genre
                tracks.append(track)
            }
        }
        return tracks
    }

    func testMoodsComeFromWholeWordsOfTheGenreName() {
        let expected: [(String, [Mood])] = [
            ("Ambient", [.chill, .focus]), ("Chill", [.chill]), ("Lo-Fi", [.chill, .focus]), ("lofi", [.chill, .focus]),
            ("Downtempo", [.chill]), ("Lo-Fi Hip Hop", [.chill, .focus]), ("Trip-Hop", [.chill]), ("Deep House", [.chill, .energy]),
            ("Rock", [.energy]), ("Classic Rock", [.energy]), ("HEAVY METAL", [.energy]), ("Punk", [.energy]), ("EDM", [.energy]),
            ("Dance", [.energy]), ("Techno", [.energy]), ("House", [.energy]), ("Drum & Bass", [.energy]), ("Drum and Bass", [.energy]),
            ("Drum'n'Bass", [.energy]), ("Hip-Hop", [.energy]), ("Hip Hop/Rap", [.energy]), ("Rap", [.energy]),
            ("Pop", [.feelGood]), ("K-Pop", [.feelGood]), ("Disco", [.feelGood]), ("Funk", [.feelGood]), ("Soul", [.feelGood]),
            ("R&B", [.feelGood]), ("Reggae", [.feelGood]), ("Latin", [.feelGood]), ("Música Latina", [.feelGood]), ("Dancehall", [.feelGood]),
            ("Classical", [.focus]), ("Neoclassical", [.focus]), ("Instrumental", [.focus]), ("Piano", [.focus]),
            ("Soundtrack", [.focus]), ("Original Score", [.focus]), ("Post-Rock", [.focus]),
            ("Dance Pop", [.energy, .feelGood]), ("Pop Punk", [.energy, .feelGood]), ("Soft Rock", [.chill, .feelGood]),
            // Whole words only, and a genre the table does not name is in no mood.
            ("Rockabilly", []), ("Popcorn", []), ("Housewife Blues", []), ("Electronic", []), ("Blues", []), ("", []), ("  &  ", []),
        ]
        for (genre, moods) in expected {
            XCTAssertEqual(OnePodCore.moods(ofGenre: genre), moods, genre)
        }
        XCTAssertEqual(Mood.allCases.map(\.title), ["Chill", "Energy", "Feel Good", "Focus"])
    }

    func testGenreMixesAreTheBiggestGenresWithTenSongs() {
        var tracks = songs([
            ("Rock", 20), ("rock", 10), ("Pop", 20), ("Reggae", 16), ("Techno", 15), ("Soul", 14), ("Funk", 13),
            ("Jazz", 12), ("Ambient", 11), ("Disco", 10), ("Folk", 9), ("Blues", 10), ("", 30),
        ])
        // One blues song is missing, which leaves nine that can play.
        if let missing = tracks.firstIndex(where: { $0.genre == "Blues" }) { tracks[missing].available = false }
        var kept = DailyMixes()
        let made = madePlaylists(tracks: tracks, history: [:], day: dayNumber(2026, 12, 4), kept: &kept)

        // Nine genres have ten songs that play. The eight with the most get a mix, listed A to Z,
        // spelled as the Genres page spells them.
        XCTAssertEqual(made.genreMixes.map(\.mix.title), ["Ambient Mix", "Funk Mix", "Jazz Mix", "Pop Mix", "Reggae Mix", "Rock Mix", "Soul Mix", "Techno Mix"])
        XCTAssertEqual(made.genreMixes.map(\.tracks.count), [11, 13, 12, 20, 16, 25, 14, 15])
        XCTAssertTrue(LibraryIndex.of(tracks).genres.contains("Rock"))
        for list in made.genreMixes {
            guard case .byGenre(let name) = list.mix else { return XCTFail("\(list.mix)") }
            XCTAssertTrue(list.tracks.allSatisfy { $0.genre.lowercased() == name.lowercased() && $0.available }, name)
            XCTAssertEqual(Set(list.tracks.map(\.id)).count, list.tracks.count, "\(name) repeats a song")
            let artists = list.tracks.map(\.artist)
            XCTAssertFalse(zip(artists, artists.dropFirst()).contains { $0 == $1 }, "\(name): one artist twice in a row: \(artists)")
            XCTAssertEqual(made.tracks(list.mix), list.tracks)
        }
        XCTAssertTrue(made.tracks(.byGenre("Disco")).isEmpty, "the ninth genre has no mix")
        XCTAssertTrue(made.tracks(.byGenre("Blues")).isEmpty, "nine songs that play are not enough")

        // Each mix has a draw of its own: a genre and a mood made of the same songs give two lists.
        let alone = songs([("Rock", 40)])
        var fresh = DailyMixes()
        let both = madePlaylists(tracks: alone, history: [:], day: dayNumber(2026, 12, 4), kept: &fresh)
        XCTAssertEqual(Set(both.tracks(.byGenre("Rock")).map(\.id)).isSubset(of: alone.map(\.id)), true)
        XCTAssertNotEqual(both.tracks(.byGenre("Rock")).map(\.id), both.tracks(.byMood(.energy)).map(\.id))
    }

    func testMoodMixesNeedTenSongs() {
        var tracks = songs([("Classical", 5), ("Piano", 4), ("Hip-Hop", 6), ("Punk", 6), ("Electronic", 30), ("Soundtrack", 1)])
        tracks[tracks.count - 1].available = false
        var kept = DailyMixes()
        let day = dayNumber(2026, 12, 4)
        var made = madePlaylists(tracks: tracks, history: [:], day: day, kept: &kept)
        XCTAssertEqual(made.moodMixes.map(\.mix), [.byMood(.energy)], "Focus has nine songs that play")
        XCTAssertEqual(made.moodMixes.first?.mix.title, "Energy Mix")
        XCTAssertEqual(Set(made.tracks(.byMood(.energy)).map(\.genre)), ["Hip-Hop", "Punk"])
        XCTAssertTrue(made.genreMixes.map(\.mix) == [.byGenre("Electronic")], "only Electronic has ten songs of one genre")

        // A tenth focus song comes in, and the Focus Mix is there the same day.
        tracks[tracks.count - 1].available = true
        made = madePlaylists(tracks: tracks, history: [:], day: day, kept: &kept)
        XCTAssertEqual(made.moodMixes.map(\.mix), [.byMood(.energy), .byMood(.focus)])
        XCTAssertEqual(made.tracks(.byMood(.focus)).count, 10)
        XCTAssertEqual(DailyMix.byMood(.feelGood).title, "Feel Good Mix")
        XCTAssertEqual(DailyMix.byGenre("Hip-Hop").title, "Hip-Hop Mix")
    }

    func testGenreAndMoodMixesHoldAllDayAndChangeTomorrow() {
        let tracks = songs([("Rock", 40), ("Funk", 15), ("Disco", 20), ("Jazz", 12)])
        let day = dayNumber(2026, 12, 4)
        var history: PlayHistory = [:]
        var kept = DailyMixes()
        let morning = madePlaylists(tracks: tracks, history: history, day: day, kept: &kept)
        XCTAssertEqual(morning.genreMixes.map(\.mix.title), ["Disco Mix", "Funk Mix", "Jazz Mix", "Rock Mix"])
        XCTAssertEqual(morning.moodMixes.map(\.mix.title), ["Chill Mix", "Energy Mix", "Feel Good Mix"])
        XCTAssertEqual(kept.lists.count, 1 + 4 + 3, "Today's Mix, four genres and three moods are kept")

        // Everything in every mix is played at noon. The mixes hold.
        let noon = Int64(day) * 86_400_000 + 12 * 3_600_000
        for list in morning.genreMixes + morning.moodMixes {
            for track in list.tracks { recordPlay(&history, track: track.id, atMillis: noon) }
        }
        let evening = madePlaylists(tracks: tracks, history: history, day: day, kept: &kept)
        XCTAssertEqual(evening.genreMixes, morning.genreMixes)
        XCTAssertEqual(evening.moodMixes, morning.moodMixes)

        // The next day they are drawn again. Where a pool has more than 25 songs, the songs not
        // heard yesterday come first.
        let tomorrow = madePlaylists(tracks: tracks, history: history, day: day + 1, kept: &kept)
        XCTAssertNotEqual(tomorrow.tracks(.byGenre("Rock")).map(\.id), morning.tracks(.byGenre("Rock")).map(\.id))
        XCTAssertNotEqual(tomorrow.tracks(.byMood(.feelGood)).map(\.id), morning.tracks(.byMood(.feelGood)).map(\.id))
        XCTAssertNotEqual(tomorrow.tracks(.byMood(.energy)).map(\.id), morning.tracks(.byMood(.energy)).map(\.id))
        let unheard = tracks.filter { $0.genre == "Rock" && history[$0.id.rawValue] == nil }.map(\.id)
        XCTAssertFalse(unheard.isEmpty)
        XCTAssertTrue(Set(unheard).isSubset(of: tomorrow.tracks(.byGenre("Rock")).map(\.id)), "the rock songs no mix played yesterday are in")
    }

    func testThePlaylistsPageListsTheMixesInOrder() {
        let song = sampleTrack(id: "one")
        var made = MadePlaylists(
            smart: [.todaysMix: [song], .recentlyAdded: [song], .mostPlayed: [song], .recentlyPlayed: [song], .unplayed: [song], .lossless: [song], .topRated: [song], .forgottenFavorites: [song]],
            genreMixes: [MixList(mix: .byGenre("Rock"), tracks: [song])],
            moodMixes: [MixList(mix: .byMood(.chill), tracks: [song])]
        )
        XCTAssertEqual(playlistsRows(own: 2, made: made, media: 2), [
            .onTheGo, .own(0), .own(1), .smart(.todaysMix), .genreMixes, .moodMixes,
            .smart(.recentlyAdded), .smart(.mostPlayed), .smart(.recentlyPlayed), .smart(.unplayed), .smart(.lossless),
            .smart(.topRated), .smart(.forgottenFavorites), .media(0), .media(1),
        ])
        // Lists with nothing in them are left off; On-The-Go and the listener's own playlists stay.
        made.smart[.todaysMix] = []
        made.smart[.lossless] = []
        made.smart[.topRated] = nil
        made.moodMixes = []
        XCTAssertEqual(playlistsRows(own: 1, made: made, media: 0), [
            .onTheGo, .own(0), .genreMixes, .smart(.recentlyAdded), .smart(.mostPlayed), .smart(.recentlyPlayed), .smart(.unplayed), .smart(.forgottenFavorites),
        ])
        XCTAssertEqual(playlistsRows(own: 0, made: MadePlaylists(), media: 0), [.onTheGo])
        XCTAssertEqual(playlistsRows(own: -3, made: MadePlaylists(), media: -1), [.onTheGo])

        // From a library: a mix row is there only when it has a mix behind it.
        var kept = DailyMixes()
        let library = madePlaylists(tracks: songs([("Rock", 12), ("Jazz", 3)]), history: [:], day: dayNumber(2026, 12, 4), kept: &kept)
        XCTAssertEqual(playlistsRows(own: 0, made: library, media: 0), [.onTheGo, .smart(.todaysMix), .genreMixes, .moodMixes, .smart(.recentlyAdded), .smart(.unplayed)])
    }

    func testTheMixPagesAreTitledAndKeepTheirPlace() throws {
        let pages: [Page] = [.genreMixes(index: 2), .moodMixes(index: 1), .mix(.byGenre("Hip-Hop"), index: 3), .mix(.byMood(.feelGood), index: 0), .playlist(.forgottenFavorites, index: 4)]
        XCTAssertEqual(pages.map(\.title), ["Genre Mixes", "Mood Mixes", "Hip-Hop Mix", "Feel Good Mix", "Forgotten Favorites"])
        XCTAssertEqual(pages.map(\.index), [2, 1, 3, 0, 4])
        XCTAssertEqual(pages.map { $0.replacingIndex(7) }, [.genreMixes(index: 7), .moodMixes(index: 7), .mix(.byGenre("Hip-Hop"), index: 7), .mix(.byMood(.feelGood), index: 7), .playlist(.forgottenFavorites, index: 7)])
        for page in pages {
            XCTAssertEqual(try JSONDecoder().decode(Page.self, from: JSONEncoder().encode(page)), page)
            XCTAssertTrue(menuRows(page: page, tracks: library(30), collection: .owned, settings: PlayerSettings()).isEmpty, "the app fills \(page)")
        }

        // MENU goes back to the row the page was opened from.
        let tracks = library(30)
        let state = NavigationState(surface: .player, page: .mix(.byGenre("Rock"), index: 5), backStack: [.home(index: 1), .music(index: 1), .playlists(index: 3), .genreMixes(index: 2)], collection: .owned, selectedTrackID: nil)
        let back = reduce(state, .menu, tracks: tracks).state
        XCTAssertEqual(back.page, .genreMixes(index: 2))
        XCTAssertEqual(reduce(back, .menu, tracks: tracks).state.page, .playlists(index: 3))
    }

    func testPlaysAndStarsOnACopyCountForTheListedOne() throws {
        let flac = try XCTUnwrap(TrackID(rawValue: "flac")), mp3 = try XCTUnwrap(TrackID(rawValue: "mp3")), m4a = try XCTUnwrap(TrackID(rawValue: "m4a"))
        let history: PlayHistory = [
            "mp3": PlayRecord(plays: 3, lastPlayedMillis: 500, rating: 2),
            "m4a": PlayRecord(plays: 1, lastPlayedMillis: 900, rating: 5),
            "flac": PlayRecord(plays: 2, lastPlayedMillis: 700, rating: 3),
            "other": PlayRecord(plays: 9, lastPlayedMillis: 1, rating: 1),
        ]
        let counted = countingCopies(history, listedAs: [mp3: flac, m4a: flac])
        XCTAssertEqual(counted["flac"], PlayRecord(plays: 6, lastPlayedMillis: 900, rating: 5), "plays added, the latest play, the most stars")
        XCTAssertEqual(counted["mp3"], history["mp3"], "a copy keeps its own record")
        XCTAssertEqual(counted["other"], history["other"])
        // A listed song never played itself takes its copy's record.
        XCTAssertEqual(countingCopies(["mp3": PlayRecord(plays: 1, lastPlayedMillis: 5)], listedAs: [mp3: flac])["flac"], PlayRecord(plays: 1, lastPlayedMillis: 5))
        // Nothing played on a copy: the history as it was.
        XCTAssertEqual(countingCopies(["flac": PlayRecord(plays: 1)], listedAs: [mp3: flac]), ["flac": PlayRecord(plays: 1)])
        // Plays do not wrap round.
        XCTAssertEqual(countingCopies(["mp3": PlayRecord(plays: Int.max), "flac": PlayRecord(plays: 5)], listedAs: [mp3: flac])["flac"]?.plays, Int.max)
    }

    func testTheListsAndMixesCountPlaysOnACopy() throws {
        // The menus list the FLAC. The MP3 copy, from before the FLAC was added, is the one played and rated.
        let day = dayNumber(2026, 12, 4)
        var mp3 = sampleTrack(id: "mp3", title: "Shout", album: "Big Chair", artist: "Tears for Fears")
        mp3.format = .mp3
        var flac = sampleTrack(id: "flac", title: "Shout", album: "Big Chair", artist: "Tears for Fears")
        flac.format = .flac
        let all = [mp3, flac] + library(30)
        let copies = SongCopies(all)
        let tracks = copies.listed
        XCTAssertFalse(tracks.contains(mp3))
        var history: PlayHistory = [:]
        recordPlay(&history, track: mp3.id, atMillis: Int64(day - 70) * 86_400_000)
        recordPlay(&history, track: mp3.id, atMillis: Int64(day - 70) * 86_400_000)
        recordPlay(&history, track: mp3.id, atMillis: Int64(day - 70) * 86_400_000)
        setRating(&history, track: mp3.id, stars: 5)

        let cache = MadePlaylistsCache()
        var kept = DailyMixes()
        let made = cache.playlists(tracks: tracks, history: history, copies: copies.listedAs, day: day, scope: "owned", kept: &kept)
        XCTAssertEqual(made.tracks(.topRated), [flac])
        XCTAssertEqual(made.tracks(.mostPlayed), [flac])
        XCTAssertEqual(made.tracks(.forgottenFavorites), [flac])
        XCTAssertFalse(made.tracks(.unplayed).contains(flac))

        // A play on the copy is counted at once: the lists are made again.
        recordPlay(&history, track: mp3.id, atMillis: Int64(day) * 86_400_000 + 3_600_000)
        let after = cache.playlists(tracks: tracks, history: history, copies: copies.listedAs, day: day, scope: "owned", kept: &kept)
        XCTAssertEqual(after.tracks(.recentlyPlayed).first, flac)
        XCTAssertTrue(after.tracks(.forgottenFavorites).isEmpty, "heard today, it is not forgotten")

        // Without the copies, the listed song looked unplayed and unrated.
        var plainKept = DailyMixes()
        let plain = MadePlaylistsCache().playlists(tracks: tracks, history: history, day: day, scope: "owned", kept: &plainKept)
        XCTAssertTrue(plain.tracks(.topRated).isEmpty)
        XCTAssertTrue(plain.tracks(.unplayed).contains(flac))
    }

    func testMadePlaylistsForTenThousandSongsAreBuiltOnce() {
        let genres = ["Rock", "Pop", "Hip-Hop", "Jazz", "Classical", "Ambient", "Techno", "Soul", "Folk", "Metal",
                      "Reggae", "Latin", "Punk", "Disco", "Soundtrack", "Blues", "Country", "House", "Funk", "Lo-Fi"]
        let tracks = library(10_000, genres: genres + ["", "Electronic"])
        var history: PlayHistory = [:]
        let day = dayNumber(2026, 12, 4)
        for (place, track) in tracks.enumerated() where place % 3 == 0 {
            history[track.id.rawValue] = PlayRecord(plays: place % 7, lastPlayedMillis: Int64(day - place % 120) * 86_400_000, rating: place % 6)
        }
        let cache = MadePlaylistsCache()
        var kept = DailyMixes()

        var started = Date()
        let first = cache.playlists(tracks: tracks, history: history, day: day, scope: "owned", kept: &kept)
        let build = Date().timeIntervalSince(started)
        XCTAssertEqual(first.genreMixes.count, 8)
        XCTAssertEqual(first.moodMixes.count, 4)
        XCTAssertEqual(first.tracks(.todaysMix).count, 25)

        // The page drawn again at each turn of the wheel: nothing is sorted or drawn again.
        started = Date()
        for _ in 0..<200 { _ = cache.playlists(tracks: tracks, history: history, day: day, scope: "owned", kept: &kept) }
        let redraws = Date().timeIntervalSince(started)
        XCTAssertLessThan(redraws, 0.05, "200 redraws of the same library and history")

        // A play changes the history: the smart lists are made again, the mixes come from the file.
        recordPlay(&history, track: tracks[1].id, atMillis: Int64(day) * 86_400_000 + 3_600_000)
        started = Date()
        let played = cache.playlists(tracks: tracks, history: history, day: day, scope: "owned", kept: &kept)
        let afterPlay = Date().timeIntervalSince(started)
        XCTAssertEqual(played.genreMixes, first.genreMixes)
        XCTAssertEqual(played.tracks(.todaysMix), first.tracks(.todaysMix))

        print(String(format: "Made playlists, 10,000 songs: first build %.1f ms, after a play %.1f ms, 200 redraws %.2f ms in all", build * 1000, afterPlay * 1000, redraws * 1000))
    }
}
