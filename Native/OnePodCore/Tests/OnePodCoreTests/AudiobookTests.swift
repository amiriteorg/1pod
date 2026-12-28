import Foundation
import XCTest
@testable import OnePodCore

final class AudiobookTests: XCTestCase {
    private func mp4Box(_ type: String, body: Data) -> Data {
        var out = Data()
        let size = UInt32(8 + body.count)
        var beSize = size.bigEndian
        out.append(Data(bytes: &beSize, count: 4))
        out.append(Data(type.utf8))
        out.append(body)
        return out
    }

    private func makeNeroChplMP4(version: UInt8, chapters: [(seconds: Double, title: String)]) -> Data {
        var ftypBody = Data("M4B ".utf8)
        ftypBody.append(contentsOf: [0, 0, 0, 0])
        ftypBody.append(Data("M4B mp42isom".utf8))
        let ftyp = mp4Box("ftyp", body: ftypBody)

        var chplBody = Data([version, 0, 0, 0])
        if version == 1 {
            chplBody.append(contentsOf: [0, 0, 0, 0])
        }
        chplBody.append(UInt8(chapters.count))
        for chapter in chapters {
            let ticks = UInt64((chapter.seconds * 10_000_000.0).rounded())
            var beTicks = ticks.bigEndian
            chplBody.append(Data(bytes: &beTicks, count: 8))
            let titleBytes = Data(chapter.title.utf8)
            chplBody.append(UInt8(titleBytes.count))
            chplBody.append(titleBytes)
        }
        let chpl = mp4Box("chpl", body: chplBody)
        let udta = mp4Box("udta", body: chpl)
        let moov = mp4Box("moov", body: udta)
        var file = Data()
        file.append(ftyp)
        file.append(moov)
        return file
    }

    func testM4BFormatSniffingByExtensionAndFtypBrand() {
        let m4bBytes = makeNeroChplMP4(version: 1, chapters: [(0, "Intro")])
        XCTAssertEqual(sniffFormat(header: Data(), filename: "book.m4b"), .m4b)
        XCTAssertEqual(sniffFormat(header: m4bBytes, filename: "book.M4B"), .m4b)
        // Even if renamed to .m4a, an ISO-BMFF file with major brand "M4B " is recognised as .m4b.
        XCTAssertEqual(sniffFormat(header: m4bBytes, filename: "book.m4a"), .m4b)
        XCTAssertEqual(AudioFormat.m4b.label, "M4B")

        var m4aBody = Data("M4A ".utf8)
        m4aBody.append(contentsOf: [0, 0, 0, 0])
        let m4aBytes = mp4Box("ftyp", body: m4aBody)
        XCTAssertEqual(sniffFormat(header: m4aBytes, filename: "song.m4a"), .m4a)
    }

    func testReadMP4NeroChaptersVersion0AndVersion1AndFile() throws {
        let v1 = makeNeroChplMP4(version: 1, chapters: [
            (0, "Prologue"),
            (125.5, "Chapter 1 — The Sea"),
            (600, "   "),
        ])
        let parsedV1 = readMP4Chapters(data: v1)
        XCTAssertEqual(parsedV1.count, 3)
        XCTAssertEqual(parsedV1.map(\.title), ["Prologue", "Chapter 1 — The Sea", "Chapter 3"])
        XCTAssertEqual(parsedV1[0].start, 0, accuracy: 0.001)
        XCTAssertEqual(parsedV1[0].duration, 125.5, accuracy: 0.001)
        XCTAssertEqual(parsedV1[1].start, 125.5, accuracy: 0.001)
        XCTAssertEqual(parsedV1[1].duration, 474.5, accuracy: 0.001)
        XCTAssertEqual(parsedV1[2].start, 600, accuracy: 0.001)

        // Version 0 box (no 4-byte reserved field before count).
        let v0 = makeNeroChplMP4(version: 0, chapters: [
            (30, "Second"),
            (0, "First"),
        ])
        let parsedV0 = readMP4Chapters(data: v0)
        XCTAssertEqual(parsedV0.map(\.title), ["First", "Second"], "chapters sort by start time")
        XCTAssertEqual(parsedV0[0].duration, 30, accuracy: 0.001)

        // File-based reader matches in-memory parser.
        let dir = try Fixture.makeRoot()
        let file = dir.appendingPathComponent("book.m4b")
        try v1.write(to: file)
        XCTAssertEqual(readMP4Chapters(file: file), parsedV1)

        // Broken / truncated bytes return empty cleanly.
        XCTAssertTrue(readMP4Chapters(data: Data()).isEmpty)
        XCTAssertTrue(readMP4Chapters(data: Data("not an mp4".utf8)).isEmpty)
        XCTAssertTrue(readMP4Chapters(data: v1.prefix(28)).isEmpty)
    }

    func testAudiobookClassificationAndRelativePath() {
        var m4b = sampleTrack(id: "b1", title: "Dune")
        m4b.format = .m4b
        XCTAssertTrue(m4b.isAudiobook)

        var inFolder = sampleTrack(id: "b2", title: "Part 1", folder: "Audiobooks/Dune")
        inFolder.relativePath = "Audiobooks/Dune/01.mp3"
        XCTAssertTrue(inFolder.isAudiobook)

        let itunesBook = sampleTrack(id: "itunes-book-a1", title: "Synced Book")
        let appleBook = sampleTrack(id: "apple-book-a2", title: "Cloud Book")
        XCTAssertTrue(itunesBook.isAudiobook)
        XCTAssertTrue(appleBook.isAudiobook)

        let song = sampleTrack(id: "s1", title: "Regular Song", folder: "Music/Album")
        XCTAssertFalse(song.isAudiobook)
        XCTAssertFalse(sampleTrack(id: "itunes-a1", title: "iTunes Song").isAudiobook)

        XCTAssertEqual(audiobookRelativePath(from: "Dune/01.mp3"), "Audiobooks/Dune/01.mp3")
        XCTAssertEqual(audiobookRelativePath(from: "/Dune/01.mp3"), "Audiobooks/Dune/01.mp3")
        XCTAssertEqual(audiobookRelativePath(from: "Audiobooks/Dune/01.mp3"), "Audiobooks/Dune/01.mp3")
        XCTAssertEqual(audiobookRelativePath(from: "audiobooks/Dune/01.mp3"), "Audiobooks/Dune/01.mp3")
    }

    func testGroupAudiobooksMultiPartAndSingleFile() {
        var part2 = sampleTrack(id: "p2", title: "Chapter 2", album: "Dune", artist: "Frank Herbert", folder: "Audiobooks/Dune")
        part2.relativePath = "Audiobooks/Dune/02.mp3"
        part2.trackNumber = 2
        var part1 = sampleTrack(id: "p1", title: "Chapter 1", album: "Dune", artist: "Frank Herbert", folder: "Audiobooks/Dune")
        part1.relativePath = "Audiobooks/Dune/01.mp3"
        part1.trackNumber = 1

        var standalone = sampleTrack(id: "m1", title: "Foundation", album: "Unknown album", artist: "Isaac Asimov", folder: "Audiobooks")
        standalone.format = .m4b
        standalone.relativePath = "Audiobooks/Foundation.m4b"

        var unavailable = sampleTrack(id: "gone", title: "Lost", album: "Lost", artist: "Author")
        unavailable.format = .m4b
        unavailable.available = false

        let books = groupAudiobooks([part2, standalone, part1, unavailable])
        XCTAssertEqual(books.map(\.title), ["Dune", "Foundation"])
        XCTAssertEqual(books[0].tracks.map(\.id), [part1.id, part2.id])
        XCTAssertEqual(books[1].tracks.map(\.id), [standalone.id])
        XCTAssertEqual(audiobookKey(for: part1), books[0].key)
        XCTAssertEqual(audiobookKey(for: standalone), books[1].key)
    }

    func testChapterNavigationBookmarksSpeedAndClockFormatting() {
        let chapters = [
            AudioChapter(title: "Intro", start: 0, duration: 60),
            AudioChapter(title: "Ch 1", start: 60, duration: 120),
            AudioChapter(title: "Ch 2", start: 180, duration: 200),
        ]
        XCTAssertEqual(chapterIndex(at: 0, in: chapters), 0)
        XCTAssertEqual(chapterIndex(at: 59.9, in: chapters), 0)
        XCTAssertEqual(chapterIndex(at: 60, in: chapters), 1)
        XCTAssertEqual(chapterIndex(at: 250, in: chapters), 2)
        XCTAssertNil(chapterIndex(at: 10, in: []))

        // Forward skips to next chapter; nil at the final chapter.
        XCTAssertEqual(chapterSkipTarget(from: 10, delta: 1, chapters: chapters), 60)
        XCTAssertEqual(chapterSkipTarget(from: 90, delta: 1, chapters: chapters), 180)
        XCTAssertNil(chapterSkipTarget(from: 200, delta: 1, chapters: chapters))

        // Backward restarts current chapter after 3s, or goes to previous chapter within 3s.
        XCTAssertEqual(chapterSkipTarget(from: 70, delta: -1, chapters: chapters), 60)
        XCTAssertEqual(chapterSkipTarget(from: 62, delta: -1, chapters: chapters), 0)
        XCTAssertEqual(chapterSkipTarget(from: 10, delta: -1, chapters: chapters), 0)
        XCTAssertEqual(chapterSkipTarget(from: 1, delta: -1, chapters: chapters), 0)

        // Bookmark resumability rules (3s start threshold, 5s end threshold).
        let id = TrackID(rawValue: "b1")!
        XCTAssertFalse(AudiobookBookmark(trackID: id, position: 2, duration: 600, updatedAtMillis: 0).isResumable)
        XCTAssertTrue(AudiobookBookmark(trackID: id, position: 45, duration: 600, updatedAtMillis: 0).isResumable)
        XCTAssertFalse(AudiobookBookmark(trackID: id, position: 596, duration: 600, updatedAtMillis: 0).isResumable)
        XCTAssertTrue(AudiobookBookmark(trackID: id, position: 45, duration: 0, updatedAtMillis: 0).isResumable)

        var bookTrack = sampleTrack(id: "b1", title: "Book")
        bookTrack.format = .m4b
        let book = Audiobook(key: audiobookKey(for: bookTrack), title: "Book", author: "Artist", tracks: [bookTrack])
        XCTAssertEqual(audiobookRowHint(book, bookmark: nil), "M4B")
        XCTAssertEqual(
            audiobookRowHint(book, bookmark: AudiobookBookmark(trackID: id, position: 125, duration: 600, updatedAtMillis: 0)),
            "21%"
        )
        XCTAssertEqual(
            audiobookRowHint(book, bookmark: AudiobookBookmark(trackID: id, position: 3665, duration: 0, updatedAtMillis: 0)),
            "1:01:05"
        )
        let twoPartBook = Audiobook(key: audiobookKey(for: bookTrack), title: "Book", author: "Artist", tracks: [bookTrack, sampleTrack(id: "b2", title: "Part 2")])
        XCTAssertEqual(audiobookRowHint(twoPartBook, bookmark: nil), "2 parts")
        XCTAssertEqual(
            audiobookRowHint(twoPartBook, bookmark: AudiobookBookmark(trackID: id, position: 45, duration: 600, updatedAtMillis: 0)),
            "Part 1/2"
        )

        // Speed cycling.
        var speed = AudiobookSpeed.x1_0
        var titles: [String] = []
        for _ in AudiobookSpeed.allCases {
            titles.append(speed.title)
            speed = speed.next
        }
        XCTAssertEqual(titles, ["1.0×", "1.25×", "1.5×", "1.75×", "2.0×"])
        XCTAssertEqual(speed, .x1_0)

        // H:MM:SS clock formatting.
        XCTAssertEqual(formatBookClock(0), "0:00")
        XCTAssertEqual(formatBookClock(-5), "0:00")
        XCTAssertEqual(formatBookClock(.nan), "0:00")
        XCTAssertEqual(formatBookClock(65), "1:05")
        XCTAssertEqual(formatBookClock(3600), "1:00:00")
        XCTAssertEqual(formatBookClock(43389), "12:03:09")
    }

    func testBooksBeingReadComeFirstAndFinishedOnesLast() {
        func book(_ name: String) -> Audiobook {
            Audiobook(key: BookKey(author: "A", title: name), title: name, author: "A", tracks: [sampleTrack(id: name + "1"), sampleTrack(id: name + "2")])
        }
        let books = ["Ark", "Bay", "Cove", "Dune", "Eel"].map(book)
        func mark(_ name: String, _ position: TimeInterval, at: Int64, done: Bool = false) -> AudiobookBookmark {
            AudiobookBookmark(trackID: TrackID(rawValue: name + "1")!, position: position, duration: 100, updatedAtMillis: at, finished: done)
        }
        let marks = [
            books[0].key.storageKey: mark("Ark", 0, at: 9, done: true), books[1].key.storageKey: mark("Bay", 40, at: 5),
            books[3].key.storageKey: mark("Dune", 40, at: 8), books[4].key.storageKey: mark("Eel", 0, at: 9),
        ]
        XCTAssertEqual(booksByUse(books, bookmarks: marks).map(\.title), ["Dune", "Bay", "Cove", "Eel", "Ark"])
        XCTAssertEqual(booksByUse(books, bookmarks: [:]).map(\.title), books.map(\.title))
    }

    func testMultiAlbumArtistAndMusicHierarchyNavigation() {
        let a1 = sampleTrack(id: "a1", title: "Track 1", album: "Bitches Brew", artist: "Miles Davis")
        let a2 = sampleTrack(id: "a2", title: "Track 2", album: "Kind of Blue", artist: "Miles Davis")
        let solo = sampleTrack(id: "b1", title: "Solo", album: "Only LP", artist: "One Album Artist")
        let tracks = [a1, a2, solo]

        // Home -> Music -> Artists -> Miles Davis shows albums + All songs + About this artist.
        var state = NavigationState(surface: .player, page: .home(index: 1), collection: .owned, selectedTrackID: a1.id)
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.page, .music(index: 0))

        // Music index 2 is Artists.
        state = reduce(state, .wheel(2), tracks: tracks).state
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.page, .artists(index: 0))

        // Select Miles Davis (index 0 alphabetically).
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.page, .artist("Miles Davis", index: 0))
        let milesRows = menuRows(page: state.page, tracks: tracks, collection: .owned, settings: PlayerSettings())
        XCTAssertEqual(milesRows.map(\.title), ["Bitches Brew", "Kind of Blue", "All songs", "About this artist"])

        // Opening All songs drills into Page.artistSongs with all tracks by Miles Davis.
        state = reduce(state, .wheel(2), tracks: tracks).state
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.page, .artistSongs("Miles Davis", index: 0))
        let allSongRows = menuRows(page: state.page, tracks: tracks, collection: .owned, settings: PlayerSettings())
        XCTAssertEqual(allSongRows.map(\.title), ["Track 1", "Track 2"])
        XCTAssertEqual(reduce(state, .menu, tracks: tracks).state.page, .artist("Miles Davis", index: 2))

        // Single-album artist lists songs directly (no redundant album layer).
        let soloRows = menuRows(page: .artist("One Album Artist", index: 0), tracks: tracks, collection: .owned, settings: PlayerSettings())
        XCTAssertEqual(soloRows.map(\.title), ["Solo", "About this artist"])

        // Home -> Audiobooks opens Page.audiobooks and MENU returns cleanly.
        var bookState = NavigationState(surface: .player, page: .home(index: 2), collection: .owned, selectedTrackID: a1.id)
        bookState = reduce(bookState, .select, tracks: tracks).state
        XCTAssertEqual(bookState.page, .audiobooks(index: 0))
        XCTAssertEqual(bookState.page.title, "Audiobooks")
        XCTAssertEqual(reduce(bookState, .menu, tracks: tracks).state.page, .home(index: 2))
    }
}
