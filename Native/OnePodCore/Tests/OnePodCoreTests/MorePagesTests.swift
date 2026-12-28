import Foundation
import XCTest
@testable import OnePodCore

/// The pages for accounts, storage, radio and free recordings, and the settings that came with them.
final class MorePagesTests: XCTestCase {
    func testTheNewPagesKeepTheirPlaceAndName() {
        let show = PodcastRef(feed: "f", title: "Show")
        let item = ArchiveItem(id: "i", title: "The Tide", creator: "Ada")
        let pages: [(Page, String)] = [
            (.settingsGroup(.spoken, index: 2), "Podcasts & Books"), (.accounts(index: 2), "Accounts"), (.storage(index: 2), "Storage"), (.storagePart(.books, index: 2), "Audiobooks"),
            (.advanced(index: 2), "Advanced"), (.radio(index: 2), "Radio"), (.radioGenres(index: 2), "Genres"), (.radioList(.genre("Jazz"), index: 2), "Jazz"), (.radioSearch(index: 2), "Search"),
            (.archive(.books, index: 2), "LibriVox"), (.archiveSearch(.music, index: 2), "Search"), (.archiveItem(.books, item, index: 2), "The Tide"), (.bookServer(.root, index: 2), "Audiobookshelf"),
            (.latestEpisodes(index: 2), "Latest Episodes"), (.podcastMenu(show, index: 2), "Show"), (.episodeMenu(show, "e", index: 2), "Episode"),
        ]
        for (page, title) in pages {
            XCTAssertEqual(page.index, 2, title)
            XCTAssertEqual(page.replacingIndex(5).index, 5, title)
            XCTAssertEqual(page.replacingIndex(5).replacingIndex(2), page, title)
            XCTAssertEqual(page.title, title)
        }
    }

    func testSpokenSettingsAreSetAndKept() throws {
        var state = NavigationState(surface: .player, page: .settingsGroup(.spoken, index: 0), collection: .owned, selectedTrackID: nil)
        let rows = menuRows(page: state.page, tracks: [], collection: .owned, settings: state.settings)
        XCTAssertEqual(rows.map(\.title), ["Podcast speed", "Audiobook speed", "Smart rewind", "Auto-download", "Remove when heard"])
        XCTAssertEqual(rows.map(\.hint), ["1.0×", "1.0×", "On", "Off", "Off"])
        for row in rows.indices {
            state.page = .settingsGroup(.spoken, index: row)
            state = reduce(state, .select, tracks: []).state
        }
        XCTAssertEqual(menuRows(page: state.page, tracks: [], collection: .owned, settings: state.settings).map(\.hint), ["1.25×", "1.25×", "Off", "Newest", "On"])
        XCTAssertEqual(try JSONDecoder().decode(PlayerSettings.self, from: JSONEncoder().encode(state.settings)), state.settings)
        // From home: Radio, Settings, Accounts and Storage are a press each.
        var home = NavigationState(surface: .player, page: .home(index: 4), collection: .owned, selectedTrackID: nil)
        XCTAssertEqual(reduce(home, .select, tracks: []).state.page, .radio(index: 0))
        home.page = .settings(index: 5)
        XCTAssertEqual(reduce(home, .select, tracks: []).state.page, .accounts(index: 0))
        home.page = .settings(index: 6)
        XCTAssertEqual(reduce(home, .select, tracks: []).state.page, .storage(index: 0))
    }
}
