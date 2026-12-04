package app.onepod.core

import java.net.URI
import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/LyricsTests.swift.
//
// Lyrics from a Lyrica server the listener runs. The replies are written by hand from Lyrica's
// documentation (docs/api/overview.md, docs/api/lyrics.md and the README) and, where those say
// nothing, from its source: no request is sent anywhere.

class LyricsTests {
    private val server = "https://lyrics.example.org/lyrica"

    private fun data(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    /** URLComponents' `queryItems`: the query split at `&` and `=`, percent escapes decoded, a plus sign left as it is. */
    private fun queryItems(url: String): List<Pair<String, String>> {
        val query = URI(url).rawQuery ?: return emptyList()
        fun decoded(text: String) = URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8)
        return query.split("&").map { item ->
            val equals = item.indexOf('=')
            if (equals < 0) decoded(item) to "" else decoded(item.substring(0, equals)) to decoded(item.substring(equals + 1))
        }
    }

    // MARK: Address

    @Test fun testTheAddressIsReadAsTypedAndPlainHTTPIsRefused() {
        assertEquals("https://lyrics.example.org", lyricaServerURL("lyrics.example.org"))
        assertEquals("https://lyrics.example.org:7860", lyricaServerURL("  https://lyrics.example.org:7860/ \n"))
        assertEquals("https://home.example.org/lyrica", lyricaServerURL("HTTPS://home.example.org/lyrica/lyrics/?artist=a&song=b#top"))
        assertEquals("https://lyrics.example.org", lyricaServerURL("https://name:secret@lyrics.example.org/health"))
        assertNull(lyricaServerURL("http://lyrics.example.org"))
        assertNull(lyricaServerURL("http://192.168.1.20:7860"))
        assertNull(lyricaServerURL("ftp://lyrics.example.org"))
        assertNull(lyricaServerURL("https://"))
        assertNull(lyricaServerURL("   "))
    }

    @Test fun testTheRequestCarriesTheArtistAndTitleAndNothingElse() {
        val url = assertNotNull(lyricaRequestURL(server, artist = " Simon & Garfunkel ", title = "Mrs. Robinson + 1 = ?/#"))
        assertEquals(
            "https://lyrics.example.org/lyrica/lyrics/?artist=Simon%20%26%20Garfunkel&song=Mrs.%20Robinson%20%2B%201%20%3D%20?/%23&timestamps=true",
            url,
        )
        val items = queryItems(url)
        assertEquals(listOf("artist", "song", "timestamps"), items.map { it.first })
        assertEquals(listOf("Simon & Garfunkel", "Mrs. Robinson + 1 = ?/#", "true"), items.map { it.second })

        assertEquals(
            "https://lyrics.example.org:7860/lyrics/?artist=Bj%C3%B6rk&song=J%C3%B3ga&timestamps=true",
            lyricaRequestURL("https://lyrics.example.org:7860/", artist = "Björk", title = "Jóga"),
        )
        assertNull(lyricaRequestURL("http://lyrics.example.org", artist = "Queen", title = "Bohemian Rhapsody"))
        assertNull(lyricaRequestURL(server, artist = "  ", title = "Bohemian Rhapsody"))
        assertNull(lyricaRequestURL(server, artist = "Queen", title = ""))

        assertEquals("https://lyrics.example.org/lyrica/health", lyricaHealthURL(server))
        assertNull(lyricaHealthURL("http://lyrics.example.org"))
    }

    @Test fun testTheHealthCheckKnowsALyricaServer() {
        val healthy = data("""{"status":"healthy","version":"1.5.0","service":"Lyrica","mode":"production","uptime_seconds":12.5,"timestamp":"2026-12-04T10:00:00+00:00"}""")
        assertTrue(isLyricaHealthy(healthy, status = 200))
        assertFalse(isLyricaHealthy(healthy, status = 503))
        assertFalse(isLyricaHealthy(data("""{"status":"ok"}"""), status = 200))
        assertFalse(isLyricaHealthy(data("<html>Navidrome</html>"), status = 200))
        assertFalse(isLyricaHealthy(data("""["healthy"]"""), status = 200))
    }

    // MARK: Replies

    @Test fun testTimedLinesAreReadInTheOrderTheyAreSung() {
        // As the README's line-level example, with what a server may also send: an empty line, an
        // item with no start, a start that is not a number, a fraction, and one out of order.
        val reply = data(
            """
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
            """.trimIndent(),
        )
        val expected = Lyrics(
            listOf(
                LyricLine("Look at the stars", 36189),
                LyricLine("Look how they shine for you", 37719),
                LyricLine("And everything you do", 41250),
                LyricLine("Yeah, they were all yellow", 47000),
            ),
        )
        assertEquals(LyricsAnswer.Found(expected), parseLyricaReply(reply))
        assertTrue(expected.isTimed)
    }

    @Test fun testPlainLyricsAreReadAsLinesAndVerses() {
        // The overview's success envelope.
        val overview = data("""{"status":"success","data":{"source":"lrclib","artist":"Coldplay","title":"Yellow","hasTimestamps":false,"lyrics":"Look at the stars..."}}""")
        assertEquals(LyricsAnswer.Found(Lyrics(listOf(LyricLine("Look at the stars...")))), parseLyricaReply(overview))

        // A server with no timed lines for the song sends plain ones, here with Windows line ends,
        // spaces, runs of empty lines and LRC tags left in the text.
        val plain = data(
            """
            {"status":"success","data":{"source":"genius","artist":"Coldplay","title":"Yellow","hasTimestamps":false,
             "lyrics":"\r\n\r\n[00:36.18]Look at the stars\r\n[00:37.71][00:52.10] Look how they shine for you  \r\n\r\n\r\n\n[Chorus]\nAnd everything you do\n[1:02]\n\n"}}
            """.trimIndent(),
        )
        assertEquals(
            LyricsAnswer.Found(
                Lyrics(
                    listOf(
                        LyricLine("Look at the stars"),
                        LyricLine("Look how they shine for you"),
                        LyricLine(""),
                        LyricLine("[Chorus]"),
                        LyricLine("And everything you do"),
                    ),
                ),
            ),
            parseLyricaReply(plain),
        )

        // Timed lines that cannot be read leave the plain lyrics to stand.
        val broken = data("""{"status":"success","data":{"hasTimestamps":true,"lyrics":"Only words","timed_lyrics":[{"text":"","start_time":1}]}}""")
        assertEquals(LyricsAnswer.Found(Lyrics(listOf(LyricLine("Only words")))), parseLyricaReply(broken))
        assertFalse(Lyrics(listOf(LyricLine("Only words"))).isTimed)
    }

    @Test fun testNoLyricsIsReadAsNotFound() {
        // What the server's fetch controller returns when every source came back empty. Its
        // documentation gives this a 404; its code sends it with a 200. Either way it is read the same.
        val none = data("""{"status":"error","error":{"message":"No lyrics found","details":"All enabled fetchers returned no result"}}""")
        assertEquals(LyricsAnswer.NotFound, parseLyricaReply(none))
        val empty = data("""{"status":"success","data":{"source":"lrclib","artist":"Coldplay","title":"Yellow","hasTimestamps":false,"lyrics":" \n \n"}}""")
        assertEquals(LyricsAnswer.NotFound, parseLyricaReply(empty))
        val nothing = data("""{"status":"success","data":{"source":"lrclib","lyrics":null,"timed_lyrics":[]}}""")
        assertEquals(LyricsAnswer.NotFound, parseLyricaReply(nothing))
    }

    @Test fun testErrorsAndMalformedRepliesFail() {
        val errors = listOf(
            // The overview's error envelope.
            """{"status":"error","error":{"message":"Missing required parameters: artist and song are required","timestamp":"2026-10-26T03:45:00.000000+00:00"}}""",
            """{"status":"error","error":{"message":"Request timed out","details":"Lyrics fetch took too long","timestamp":"2026-12-04T10:00:00+00:00"}}""",
            """{"status":"error","error":{"message":"Rate limit exceeded"}}""",
            """{"status":"error"}""",
            """{"status":"success"}""",
            """{"status":"success","data":"Look at the stars"}""",
            """{"data":{"lyrics":"Look at the stars"}}""",
            """["status","success"]""",
            """{"status":"success","data":{"lyrics":"Look at""",
            "<!doctype html><title>404 Not Found</title>",
            "",
        )
        for (reply in errors) {
            assertEquals(LyricsAnswer.Failed, parseLyricaReply(data(reply)), reply)
        }
    }

    // MARK: Following the song

    @Test fun testTheCurrentLineIsTheLastOneThatHasStarted() {
        val lyrics = Lyrics(
            listOf(
                LyricLine("One", 1000),
                LyricLine("Two", 5000),
                LyricLine("Three", 9000),
            ),
        )
        assertNull(currentLyricLine(lyrics, atMillis = 0))
        assertNull(currentLyricLine(lyrics, atMillis = 999))
        assertEquals(0, currentLyricLine(lyrics, atMillis = 1000))
        assertEquals(0, currentLyricLine(lyrics, atMillis = 4999))
        assertEquals(1, currentLyricLine(lyrics, atMillis = 5000))
        assertEquals(2, currentLyricLine(lyrics, atMillis = 9000))
        assertEquals(2, currentLyricLine(lyrics, atMillis = 3_600_000))
        assertNull(currentLyricLine(Lyrics(listOf(LyricLine("Plain"))), atMillis = 5000))
        assertNull(currentLyricLine(Lyrics(emptyList()), atMillis = 5000))
    }

    // MARK: Which songs

    @Test fun testOnlySongsWithAnArtistAndTitleAreAskedAbout() {
        val song = sampleTrack(id = "song-1", title = " Yellow ", artist = " Coldplay ")
        assertTrue(lyricsCanBeAsked(song, isEpisode = false))
        assertEquals("Coldplay", lyricsQuery(song)?.artist)
        assertEquals("Yellow", lyricsQuery(song)?.title)

        assertFalse(lyricsCanBeAsked(song, isEpisode = true), "a podcast episode")
        assertFalse(lyricsCanBeAsked(sampleTrack(id = "radio-7", title = "Radio Paradise", artist = "Radio"), isEpisode = false), "a radio station")
        assertFalse(lyricsCanBeAsked(sampleTrack(id = "book-1", title = "Chapter 1", artist = "Author", folder = "Audiobooks/Book"), isEpisode = false), "an audiobook")
        val demo = sampleTrack(id = "orbit", title = "Low Orbit", artist = "1Pod").copy(collection = CollectionKind.demo)
        assertFalse(lyricsCanBeAsked(demo, isEpisode = false), "the demo collection")
        // A file with no tags has "Unknown artist" and its file name for a title: neither is sent.
        assertFalse(lyricsCanBeAsked(sampleTrack(id = "loose-1", title = "IMG_2034", artist = "Unknown artist"), isEpisode = false))
        assertFalse(lyricsCanBeAsked(sampleTrack(id = "loose-2", title = "Yellow", artist = "  "), isEpisode = false))
        assertFalse(lyricsCanBeAsked(sampleTrack(id = "loose-3", title = " ", artist = "Coldplay"), isEpisode = false))
    }

    // MARK: Keeping answers

    @Test fun testAnswersAreKeptAndNoneIsKeptForADay() {
        val song = sampleTrack(id = "song-1", title = "Yellow", artist = "Coldplay")
        val now = 1_796_000_000_000L
        val found = LyricsCacheEntry(track = "song-1", artist = "Coldplay", title = "Yellow", savedAt = now, lyrics = Lyrics(listOf(LyricLine("Look at the stars", 36189))))
        val none = LyricsCacheEntry(track = "song-1", artist = "Coldplay", title = "Yellow", savedAt = now, lyrics = null)

        assertTrue(lyricsCacheEntryIsFresh(found, song, nowMillis = now + 400 * lyricsNotFoundMillis))
        assertTrue(lyricsCacheEntryIsFresh(none, song, nowMillis = now))
        assertTrue(lyricsCacheEntryIsFresh(none, song, nowMillis = now + lyricsNotFoundMillis - 1))
        assertFalse(lyricsCacheEntryIsFresh(none, song, nowMillis = now + lyricsNotFoundMillis))
        assertFalse(lyricsCacheEntryIsFresh(none, song, nowMillis = now - 1), "a clock that went back asks again")

        // Tags that changed, or another track in the same file, are asked again.
        assertFalse(lyricsCacheEntryIsFresh(found, sampleTrack(id = "song-1", title = "Yellow (Live)", artist = "Coldplay"), nowMillis = now))
        assertFalse(lyricsCacheEntryIsFresh(found, sampleTrack(id = "song-2", title = "Yellow", artist = "Coldplay"), nowMillis = now))

        val kept = storedJson.decodeFromString(LyricsCacheEntry.serializer(), storedJson.encodeToString(LyricsCacheEntry.serializer(), found))
        assertEquals(found, kept)
        val keptNone = storedJson.decodeFromString(LyricsCacheEntry.serializer(), storedJson.encodeToString(LyricsCacheEntry.serializer(), none))
        assertEquals(none, keptNone)

        assertEquals("9f12ed729e6ab82f.json", lyricsCacheFileName(id("orbit")))
        assertEquals("6f361bf7d6955b18.json", lyricsCacheFileName(id("server-ab+c é")))
        assertEquals(21, lyricsCacheFileName(id("x".repeat(200))).length)
    }

    @Test fun testTheServerAddressIsKeptWithTheSettings() {
        var settings = PlayerSettings()
        assertNull(settings.lyricsServer, "Lyrics is off until the listener turns it on")
        settings = settings.copy(lyricsServer = "https://lyrics.example.org:7860")
        val kept = storedJson.decodeFromString(PlayerSettings.serializer(), storedJson.encodeToString(PlayerSettings.serializer(), settings))
        assertEquals("https://lyrics.example.org:7860", kept.lyricsServer)
        assertEquals(settings, kept)

        val older = storedJson.decodeFromString(PlayerSettings.serializer(), """{"shell":"smoke"}""")
        assertNull(older.lyricsServer)
        val unreadable = storedJson.decodeFromString(PlayerSettings.serializer(), """{"shell":"smoke","lyricsServer":7}""")
        assertNull(unreadable.lyricsServer)
        assertEquals(ShellFinish.smoke, unreadable.shell, "the other settings stay")
        val off = storedJson.decodeFromString(PlayerSettings.serializer(), storedJson.encodeToString(PlayerSettings.serializer(), PlayerSettings()))
        assertNull(off.lyricsServer)
    }
}
