import Foundation
import XCTest
@testable import OnePodCore

/// Lyrics from a Lyrica server the listener runs. The replies are written by hand from Lyrica's
/// documentation (docs/api/overview.md, docs/api/lyrics.md and the README) and, where those say
/// nothing, from its source: no request is sent anywhere.
final class LyricsTests: XCTestCase {
    private let server = URL(string: "https://lyrics.example.org/lyrica")!

    // MARK: Address

    func testTheAddressIsReadAsTypedAndPlainHTTPIsRefused() {
        XCTAssertEqual(lyricaServerURL("lyrics.example.org")?.absoluteString, "https://lyrics.example.org")
        XCTAssertEqual(lyricaServerURL("  https://lyrics.example.org:7860/ \n")?.absoluteString, "https://lyrics.example.org:7860")
        XCTAssertEqual(lyricaServerURL("HTTPS://home.example.org/lyrica/lyrics/?artist=a&song=b#top")?.absoluteString, "https://home.example.org/lyrica")
        XCTAssertEqual(lyricaServerURL("https://name:secret@lyrics.example.org/health")?.absoluteString, "https://lyrics.example.org")
        XCTAssertNil(lyricaServerURL("http://lyrics.example.org"))
        XCTAssertNil(lyricaServerURL("http://192.168.1.20:7860"))
        XCTAssertNil(lyricaServerURL("ftp://lyrics.example.org"))
        XCTAssertNil(lyricaServerURL("https://"))
        XCTAssertNil(lyricaServerURL("   "))
    }

    func testTheRequestCarriesTheArtistAndTitleAndNothingElse() throws {
        let url = try XCTUnwrap(lyricaRequestURL(server: server, artist: " Simon & Garfunkel ", title: "Mrs. Robinson + 1 = ?/#"))
        XCTAssertEqual(
            url.absoluteString,
            "https://lyrics.example.org/lyrica/lyrics/?artist=Simon%20%26%20Garfunkel&song=Mrs.%20Robinson%20%2B%201%20%3D%20?/%23&timestamps=true"
        )
        let items = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
        XCTAssertEqual(items.map(\.name), ["artist", "song", "timestamps"])
        XCTAssertEqual(items.map(\.value), ["Simon & Garfunkel", "Mrs. Robinson + 1 = ?/#", "true"])

        XCTAssertEqual(
            lyricaRequestURL(server: URL(string: "https://lyrics.example.org:7860/")!, artist: "Björk", title: "Jóga")?.absoluteString,
            "https://lyrics.example.org:7860/lyrics/?artist=Bj%C3%B6rk&song=J%C3%B3ga&timestamps=true"
        )
        XCTAssertNil(lyricaRequestURL(server: URL(string: "http://lyrics.example.org")!, artist: "Queen", title: "Bohemian Rhapsody"))
        XCTAssertNil(lyricaRequestURL(server: server, artist: "  ", title: "Bohemian Rhapsody"))
        XCTAssertNil(lyricaRequestURL(server: server, artist: "Queen", title: ""))

        XCTAssertEqual(lyricaHealthURL(server: server)?.absoluteString, "https://lyrics.example.org/lyrica/health")
        XCTAssertNil(lyricaHealthURL(server: URL(string: "http://lyrics.example.org")!))
    }

    func testTheHealthCheckKnowsALyricaServer() {
        let healthy = Data(#"{"status":"healthy","version":"1.5.0","service":"Lyrica","mode":"production","uptime_seconds":12.5,"timestamp":"2026-12-04T10:00:00+00:00"}"#.utf8)
        XCTAssertTrue(isLyricaHealthy(healthy, status: 200))
        XCTAssertFalse(isLyricaHealthy(healthy, status: 503))
        XCTAssertFalse(isLyricaHealthy(Data(#"{"status":"ok"}"#.utf8), status: 200))
        XCTAssertFalse(isLyricaHealthy(Data("<html>Navidrome</html>".utf8), status: 200))
        XCTAssertFalse(isLyricaHealthy(Data(#"["healthy"]"#.utf8), status: 200))
    }

    // MARK: Replies

    func testTimedLinesAreReadInTheOrderTheyAreSung() {
        // As the README's line-level example, with what a server may also send: an empty line, an
        // item with no start, a start that is not a number, a fraction, and one out of order.
        let reply = Data(#"""
        {
          "status": "success",
          "data": {
            "source": "lrclib",
            "artist": "Coldplay",
            "title": "Yellow",
            "sync_level": "line",
            "hasTimestamps": true,
            "lyrics": "[00:36.18] Look at the stars\n[00:37.71] Look how they shine for you",
            "timed_lyrics": [
              { "id": "lrc_0", "text": "Look at the stars", "start_time": 36189, "end_time": 37719 },
              { "id": "lrc_2", "text": "And everything you do", "start_time": 41250.7, "end_time": null },
              { "id": "lrc_1", "text": " Look how they shine for you ", "start_time": 37719, "end_time": 41250 },
              { "id": "lrc_3", "text": "   ", "start_time": 43000, "end_time": 44000 },
              { "id": "lrc_4", "text": "No start" },
              { "id": "lrc_5", "text": "Start is text", "start_time": "45000" },
              { "id": "lrc_6", "text": "Start is true", "start_time": true },
              "not a line",
              null,
              { "id": "lrc_7", "text": "Yeah, they were all yellow", "start_time": 47000, "end_time": 52000,
                "words": [{ "word": "Yeah,", "start": 47000, "end": 47400 }] }
            ]
          }
        }
        """#.utf8)
        let expected = Lyrics(lines: [
            LyricLine(text: "Look at the stars", start: 36189),
            LyricLine(text: "Look how they shine for you", start: 37719),
            LyricLine(text: "And everything you do", start: 41250),
            LyricLine(text: "Yeah, they were all yellow", start: 47000),
        ])
        XCTAssertEqual(parseLyricaReply(reply), .found(expected))
        XCTAssertTrue(expected.isTimed)
    }

    func testPlainLyricsAreReadAsLinesAndVerses() {
        // The overview's success envelope.
        let overview = Data(#"{"status":"success","data":{"source":"lrclib","artist":"Coldplay","title":"Yellow","hasTimestamps":false,"lyrics":"Look at the stars..."}}"#.utf8)
        XCTAssertEqual(parseLyricaReply(overview), .found(Lyrics(lines: [LyricLine(text: "Look at the stars...")])))

        // A server with no timed lines for the song sends plain ones, here with Windows line ends,
        // spaces, runs of empty lines and LRC tags left in the text.
        let plain = Data(#"""
        {"status":"success","data":{"source":"genius","artist":"Coldplay","title":"Yellow","hasTimestamps":false,
         "lyrics":"\r\n\r\n[00:36.18]Look at the stars\r\n[00:37.71][00:52.10] Look how they shine for you  \r\n\r\n\r\n\n[Chorus]\nAnd everything you do\n[1:02]\n\n"}}
        """#.utf8)
        XCTAssertEqual(parseLyricaReply(plain), .found(Lyrics(lines: [
            LyricLine(text: "Look at the stars"),
            LyricLine(text: "Look how they shine for you"),
            LyricLine(text: ""),
            LyricLine(text: "[Chorus]"),
            LyricLine(text: "And everything you do"),
        ])))

        // Timed lines that cannot be read leave the plain lyrics to stand.
        let broken = Data(#"{"status":"success","data":{"hasTimestamps":true,"lyrics":"Only words","timed_lyrics":[{"text":"","start_time":1}]}}"#.utf8)
        XCTAssertEqual(parseLyricaReply(broken), .found(Lyrics(lines: [LyricLine(text: "Only words")])))
        XCTAssertFalse(Lyrics(lines: [LyricLine(text: "Only words")]).isTimed)
    }

    func testNoLyricsIsReadAsNotFound() {
        // What the server's fetch controller returns when every source came back empty. Its
        // documentation gives this a 404; its code sends it with a 200. Either way it is read the same.
        let none = Data(#"{"status":"error","error":{"message":"No lyrics found","details":"All enabled fetchers returned no result"}}"#.utf8)
        XCTAssertEqual(parseLyricaReply(none), .notFound)
        let empty = Data(#"{"status":"success","data":{"source":"lrclib","artist":"Coldplay","title":"Yellow","hasTimestamps":false,"lyrics":" \n \n"}}"#.utf8)
        XCTAssertEqual(parseLyricaReply(empty), .notFound)
        let nothing = Data(#"{"status":"success","data":{"source":"lrclib","lyrics":null,"timed_lyrics":[]}}"#.utf8)
        XCTAssertEqual(parseLyricaReply(nothing), .notFound)
    }

    func testErrorsAndMalformedRepliesFail() {
        let errors = [
            // The overview's error envelope.
            #"{"status":"error","error":{"message":"Missing required parameters: artist and song are required","timestamp":"2026-10-26T03:45:00.000000+00:00"}}"#,
            #"{"status":"error","error":{"message":"Request timed out","details":"Lyrics fetch took too long","timestamp":"2026-12-04T10:00:00+00:00"}}"#,
            #"{"status":"error","error":{"message":"Rate limit exceeded"}}"#,
            #"{"status":"error"}"#,
            #"{"status":"success"}"#,
            #"{"status":"success","data":"Look at the stars"}"#,
            #"{"data":{"lyrics":"Look at the stars"}}"#,
            #"["status","success"]"#,
            #"{"status":"success","data":{"lyrics":"Look at"#,
            "<!doctype html><title>404 Not Found</title>",
            "",
        ]
        for reply in errors {
            XCTAssertEqual(parseLyricaReply(Data(reply.utf8)), .failed, reply)
        }
    }

    // MARK: Following the song

    func testTheCurrentLineIsTheLastOneThatHasStarted() {
        let lyrics = Lyrics(lines: [
            LyricLine(text: "One", start: 1000),
            LyricLine(text: "Two", start: 5000),
            LyricLine(text: "Three", start: 9000),
        ])
        XCTAssertNil(currentLyricLine(lyrics, atMillis: 0))
        XCTAssertNil(currentLyricLine(lyrics, atMillis: 999))
        XCTAssertEqual(currentLyricLine(lyrics, atMillis: 1000), 0)
        XCTAssertEqual(currentLyricLine(lyrics, atMillis: 4999), 0)
        XCTAssertEqual(currentLyricLine(lyrics, atMillis: 5000), 1)
        XCTAssertEqual(currentLyricLine(lyrics, atMillis: 9000), 2)
        XCTAssertEqual(currentLyricLine(lyrics, atMillis: 3_600_000), 2)
        XCTAssertNil(currentLyricLine(Lyrics(lines: [LyricLine(text: "Plain")]), atMillis: 5000))
        XCTAssertNil(currentLyricLine(Lyrics(lines: []), atMillis: 5000))
    }

    // MARK: Which songs

    func testOnlySongsWithAnArtistAndTitleAreAskedAbout() {
        let song = sampleTrack(id: "song-1", title: " Yellow ", artist: " Coldplay ")
        XCTAssertTrue(lyricsCanBeAsked(for: song, isEpisode: false))
        XCTAssertEqual(lyricsQuery(for: song)?.artist, "Coldplay")
        XCTAssertEqual(lyricsQuery(for: song)?.title, "Yellow")

        XCTAssertFalse(lyricsCanBeAsked(for: song, isEpisode: true), "a podcast episode")
        XCTAssertFalse(lyricsCanBeAsked(for: sampleTrack(id: "radio-7", title: "Radio Paradise", artist: "Radio"), isEpisode: false), "a radio station")
        XCTAssertFalse(lyricsCanBeAsked(for: sampleTrack(id: "book-1", title: "Chapter 1", artist: "Author", folder: "Audiobooks/Book"), isEpisode: false), "an audiobook")
        var demo = sampleTrack(id: "orbit", title: "Low Orbit", artist: "1Pod")
        demo.collection = .demo
        XCTAssertFalse(lyricsCanBeAsked(for: demo, isEpisode: false), "the demo collection")
        // A file with no tags has "Unknown artist" and its file name for a title: neither is sent.
        XCTAssertFalse(lyricsCanBeAsked(for: sampleTrack(id: "loose-1", title: "IMG_2034", artist: "Unknown artist"), isEpisode: false))
        XCTAssertFalse(lyricsCanBeAsked(for: sampleTrack(id: "loose-2", title: "Yellow", artist: "  "), isEpisode: false))
        XCTAssertFalse(lyricsCanBeAsked(for: sampleTrack(id: "loose-3", title: " ", artist: "Coldplay"), isEpisode: false))
    }

    // MARK: Keeping answers

    func testAnswersAreKeptAndNoneIsKeptForADay() throws {
        let song = sampleTrack(id: "song-1", title: "Yellow", artist: "Coldplay")
        let now: Int64 = 1_796_000_000_000
        let found = LyricsCacheEntry(track: "song-1", artist: "Coldplay", title: "Yellow", savedAt: now, lyrics: Lyrics(lines: [LyricLine(text: "Look at the stars", start: 36189)]))
        let none = LyricsCacheEntry(track: "song-1", artist: "Coldplay", title: "Yellow", savedAt: now, lyrics: nil)

        XCTAssertTrue(lyricsCacheEntryIsFresh(found, for: song, nowMillis: now + 400 * lyricsNotFoundMillis))
        XCTAssertTrue(lyricsCacheEntryIsFresh(none, for: song, nowMillis: now))
        XCTAssertTrue(lyricsCacheEntryIsFresh(none, for: song, nowMillis: now + lyricsNotFoundMillis - 1))
        XCTAssertFalse(lyricsCacheEntryIsFresh(none, for: song, nowMillis: now + lyricsNotFoundMillis))
        XCTAssertFalse(lyricsCacheEntryIsFresh(none, for: song, nowMillis: now - 1), "a clock that went back asks again")

        // Tags that changed, or another track in the same file, are asked again.
        XCTAssertFalse(lyricsCacheEntryIsFresh(found, for: sampleTrack(id: "song-1", title: "Yellow (Live)", artist: "Coldplay"), nowMillis: now))
        XCTAssertFalse(lyricsCacheEntryIsFresh(found, for: sampleTrack(id: "song-2", title: "Yellow", artist: "Coldplay"), nowMillis: now))

        let kept = try JSONDecoder().decode(LyricsCacheEntry.self, from: JSONEncoder().encode(found))
        XCTAssertEqual(kept, found)
        let keptNone = try JSONDecoder().decode(LyricsCacheEntry.self, from: JSONEncoder().encode(none))
        XCTAssertEqual(keptNone, none)

        XCTAssertEqual(lyricsCacheFileName(for: TrackID(rawValue: "orbit")!), "9f12ed729e6ab82f.json")
        XCTAssertEqual(lyricsCacheFileName(for: TrackID(rawValue: "server-ab+c \u{E9}")!), "6f361bf7d6955b18.json")
        XCTAssertEqual(lyricsCacheFileName(for: TrackID(rawValue: String(repeating: "x", count: 200))!).count, 21)
    }

    func testTheServerAddressIsKeptWithTheSettings() throws {
        var settings = PlayerSettings()
        XCTAssertNil(settings.lyricsServer, "Lyrics is off until the listener turns it on")
        settings.lyricsServer = URL(string: "https://lyrics.example.org:7860")
        let kept = try JSONDecoder().decode(PlayerSettings.self, from: JSONEncoder().encode(settings))
        XCTAssertEqual(kept.lyricsServer?.absoluteString, "https://lyrics.example.org:7860")
        XCTAssertEqual(kept, settings)

        let older = try JSONDecoder().decode(PlayerSettings.self, from: Data(#"{"shell":"smoke"}"#.utf8))
        XCTAssertNil(older.lyricsServer)
        let unreadable = try JSONDecoder().decode(PlayerSettings.self, from: Data(#"{"shell":"smoke","lyricsServer":7}"#.utf8))
        XCTAssertNil(unreadable.lyricsServer)
        XCTAssertEqual(unreadable.shell, .smoke, "the other settings stay")
    }
}
