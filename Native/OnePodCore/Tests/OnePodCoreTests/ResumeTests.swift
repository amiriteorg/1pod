import XCTest
@testable import OnePodCore

final class ResumeTests: XCTestCase {
    func testWithNothingToComeBackToASongIsShownAndNotAnEpisodeOrABook() {
        let episode = sampleTrack(id: "e1", title: "Episode", album: "A show")
        var book = sampleTrack(id: "b1", title: "Chapter 1", album: "A book")
        book.format = .m4b
        let song = sampleTrack(id: "s1", title: "Song", album: "One")
        func launched(_ owned: [Track], _ checkpoint: PlaybackCheckpoint? = nil) -> NavigationState {
            NavigationState.launch(
                demo: [], owned: owned, savedCollection: .owned, checkpoint: checkpoint,
                settings: PlayerSettings(), isEpisode: { $0.id == episode.id }
            )
        }
        XCTAssertEqual(launched([episode, book, song]).selectedTrackID, song.id)
        // What was playing comes back, whatever it is.
        let place = PlaybackCheckpoint(collection: .owned, trackID: episode.id, position: 3, wasPlaying: false)
        XCTAssertEqual(launched([song, episode], place).selectedTrackID, episode.id)
        // With no song on the phone there is nothing to show, and the menu opens.
        XCTAssertNil(launched([episode, book]).selectedTrackID)
        XCTAssertEqual(launched([episode, book]).page, .home(index: 0))
    }

    private let episode = TrackID(rawValue: "ep-1")!

    func testAnEpisodeGoesOnWhereItWasLeftAndSaysHowItStands() throws {
        var points = ResumePoints()
        XCTAssertEqual(points.state(episode), .unplayed)
        XCTAssertNil(points.resume(episode))

        points.note(episode, position: 4, duration: 3600, atMillis: 1)
        XCTAssertNil(points.resume(episode), "the first seconds are not worth coming back to")
        XCTAssertEqual(points.state(episode), .unplayed)

        points.note(episode, position: 1200, duration: 3600, atMillis: 2)
        XCTAssertEqual(points.resume(episode), 1200)
        XCTAssertEqual(points.state(episode), .inProgress(left: 2400))

        points.note(episode, position: 3590, duration: 3600, atMillis: 3)
        XCTAssertNil(points.resume(episode), "nor are the last seconds")
        XCTAssertEqual(points.state(episode), .unplayed, "being near the end is not having heard it")

        points.finished(episode, atMillis: 4)
        XCTAssertEqual(points.state(episode), .played)
        XCTAssertNil(points.resume(episode), "a played episode starts from the beginning")

        points.note(episode, position: 600, duration: 3600, atMillis: 5)
        XCTAssertEqual(points.state(episode), .inProgress(left: 3000), "heard again, it is part heard again")

        points.mark(episode, played: true, atMillis: 6)
        XCTAssertEqual(points.state(episode), .played)
        points.mark(episode, played: false, atMillis: 7)
        XCTAssertEqual(points.state(episode), .unplayed)

        points.note(episode, position: .nan, duration: 3600, atMillis: 8)
        points.note(episode, position: 900, duration: .infinity, atMillis: 9)
        XCTAssertEqual(points.resume(episode), 900, "a length that is not a number is not kept")

        let saved = try JSONEncoder().encode(points)
        XCTAssertEqual(try JSONDecoder().decode(ResumePoints.self, from: saved), points)
        XCTAssertEqual(try JSONDecoder().decode(ResumePoints.self, from: Data("{}".utf8)), ResumePoints())

        points.forget([episode])
        XCTAssertEqual(points.state(episode), .unplayed)
    }

    func testABookCanBeFinishedAndBookmarksFromBeforeStillOpen() throws {
        let old = Data(#"{"book":{"trackID":{"rawValue":"b1"},"position":620,"duration":3600,"updatedAtMillis":5}}"#.utf8)
        let marks = try JSONDecoder().decode(AudiobookBookmarks.self, from: old)
        let mark = try XCTUnwrap(marks["book"])
        XCTAssertFalse(mark.finished)
        XCTAssertTrue(mark.isResumable)

        let track = sampleTrack(id: "b1", title: "Book")
        let book = Audiobook(key: BookKey(author: "A", title: "Book"), title: "Book", author: "A", tracks: [track])
        let done = AudiobookBookmark(trackID: track.id, position: 0, duration: 3600, updatedAtMillis: 6, finished: true)
        XCTAssertFalse(done.isResumable, "a finished book starts from the beginning")
        XCTAssertEqual(audiobookRowHint(book, bookmark: done), "Finished")
        XCTAssertEqual(try JSONDecoder().decode(AudiobookBookmark.self, from: JSONEncoder().encode(done)), done)
    }

    func testThePlaceIsNotedWhilePlayingNotOnlyWhenPressed() throws {
        let engine = ManualEngine()
        let player = PlaybackController(engine: engine)
        let track = sampleTrack(id: "t")
        try player.play(track, url: URL(fileURLWithPath: "/tmp/t.mp3"), collection: .owned)
        engine.position = 1234
        XCTAssertEqual(player.checkpoint?.position, 0, "playing on does not move the saved place by itself")
        player.remember()
        XCTAssertEqual(player.checkpoint?.position, 1234)
        XCTAssertEqual(player.checkpoint?.wasPlaying, true)
    }
}
