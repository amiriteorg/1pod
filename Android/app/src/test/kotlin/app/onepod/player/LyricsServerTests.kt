package app.onepod.player

import app.onepod.core.AudioFormat
import app.onepod.core.CollectionKind
import app.onepod.core.LyricLine
import app.onepod.core.Lyrics
import app.onepod.core.Track
import app.onepod.core.TrackID
import com.sun.net.httpserver.HttpExchange
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * LyricsServer against a stand-in Lyrica server over TLS, answering with replies written by hand
 * from Lyrica's documentation. Nothing goes anywhere else.
 */
class LyricsServerTests {
    private val main = TestMain()
    private val cache = temporaryFolder()
    private val failures = AtomicInteger()
    private val server = StandIn { exchange -> lyrica(this, exchange) }

    @Before
    fun setUp() {
        TestWeb.install()
        TestWeb.reset()
    }

    @After
    fun tearDown() {
        main.close()
        server.close()
        TestWeb.reset()
    }

    private fun lyrics(): LyricsServer = LyricsServer(cache, main.scope)

    @Test
    fun turningLyricsOnChecksTheAddressAndRefusesPlainHTTP() {
        val lyrics = lyrics()
        val connected = mutableListOf<String>()
        lyrics.onConnect = { connected += it }

        main.run { lyrics.connect("http://localhost:${server.port}") }
        assertEquals("The address has to start with https.", lyrics.note)
        main.run { lyrics.connect("not an address") }
        assertEquals("That does not look like a server address.", lyrics.note)
        assertTrue("nothing is sent for an address that is refused", TestWeb.sent.isEmpty())

        main.run { lyrics.connect(server.base + "/elsewhere") }
        assertEquals("Contacting localhost…", lyrics.note)
        main.until(what = "the answer") { !lyrics.checking }
        assertEquals("That address answered, but not as a Lyrica server.", lyrics.note)
        assertTrue(connected.isEmpty())

        main.run { lyrics.connect("localhost:${server.port}/lyrics/") }
        main.until(what = "the check") { !lyrics.checking }
        assertEquals("", lyrics.note)
        assertEquals(listOf(server.base), connected)
        assertEquals(listOf("GET /elsewhere/health", "GET /health"), server.requests.toList())
        everyRequestWasPlain()
    }

    @Test
    fun aSongIsAskedForOnceByArtistAndTitleAndKept() {
        val lyrics = lyrics()
        val song = track("song-1", title = "Yellow", artist = "Coldplay", album = "Parachutes")
        assertNull(main.run { lyrics.state(song) })
        main.run { lyrics.load(song, server.base) }
        assertEquals(LyricsServer.State.Loading, main.run { lyrics.state(song) })
        main.until(what = "the lyrics") { lyrics.state(song) is LyricsServer.State.Found }
        val found = main.run { lyrics.state(song) } as LyricsServer.State.Found
        assertEquals(
            Lyrics(listOf(LyricLine("Look at the stars", 36189), LyricLine("Look how they shine for you", 37719))),
            found.lyrics,
        )
        // The artist and the title, and that times are wanted. Not the album, not the file.
        val asked = server.requests.single()
        assertEquals("GET /lyrics/", asked.substringBefore('?'))
        assertEquals(listOf("artist" to "Coldplay", "song" to "Yellow", "timestamps" to "true"), query(asked))
        assertFalse(asked.contains("Parachutes") || asked.contains("mp3"))

        // Asked again, and by the app opened again, it comes from the phone.
        main.run { lyrics.load(song, server.base, again = true) }
        val reopened = lyrics()
        main.run { reopened.load(song, server.base) }
        main.until(what = "the kept lyrics") { reopened.state(song) is LyricsServer.State.Found }
        assertEquals(1, server.requests.size)
        assertEquals(1, File(cache, "1Pod-lyrics").listFiles()!!.size)
        everyRequestWasPlain()
    }

    @Test
    fun noneIsKeptButAFailureIsAskedAgainWhenTheLyricsAreOpened() {
        val lyrics = lyrics()
        val none = track("song-2", title = "Instrumental", artist = "Nobody")
        main.run { lyrics.load(none, server.base) }
        main.until(what = "the answer") { lyrics.state(none) == LyricsServer.State.NotFound }
        main.run { lyrics.load(none, server.base, again = true) }
        assertEquals(1, server.requests.size)

        val broken = track("song-3", title = "Busy", artist = "Server")
        main.run { lyrics.load(broken, server.base) }
        main.until(what = "the failure") { lyrics.state(broken) == LyricsServer.State.Failed }
        main.run { lyrics.load(broken, server.base) }
        assertEquals("a failure is not asked again by itself", 2, server.requests.size)
        main.run { lyrics.load(broken, server.base, again = true) }
        main.until(what = "the second failure") { failures.get() == 2 && lyrics.state(broken) == LyricsServer.State.Failed }
        assertEquals(3, server.requests.size)
        assertEquals("only answers are kept, not failures", 1, File(cache, "1Pod-lyrics").listFiles()!!.size)

        // A song with no tags is never asked about.
        main.run { lyrics.load(track("loose-1", title = "IMG_2034", artist = "Unknown artist"), server.base) }
        // Nor is anything asked of a plain HTTP address.
        main.run { lyrics.load(track("song-4", title = "Yellow", artist = "Coldplay"), "http://localhost:${server.port}") }
        main.until(what = "the refusal") { lyrics.state(track("song-4", title = "Yellow", artist = "Coldplay")) == LyricsServer.State.Failed }
        assertEquals(3, server.requests.size)

        // Turning Lyrics off lets everything go.
        main.run { lyrics.forget() }
        assertTrue(lyrics.states.isEmpty())
        assertEquals(0, File(cache, "1Pod-lyrics").listFiles()!!.size)
        everyRequestWasPlain()
    }

    private fun everyRequestWasPlain() {
        assertTrue(TestWeb.sent.isNotEmpty())
        for (sent in TestWeb.sent) {
            assertTrue(sent.url, sent.url.startsWith(server.base + "/"))
            assertEquals("1Pod", sent.header("User-Agent"))
            assertFalse(sent.useCaches)
            assertEquals(setOf("User-Agent"), sent.headers.keys)
        }
    }

    private fun query(request: String): List<Pair<String, String>> =
        (URI("https://localhost" + request.substringAfter(' ')).rawQuery ?: "").split("&").map {
            val (name, value) = it.split("=", limit = 2)
            URLDecoder.decode(name, Charsets.UTF_8) to URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8)
        }

    private fun track(id: String, title: String, artist: String, album: String = "Album"): Track = Track(
        id = TrackID.of(id)!!,
        collection = CollectionKind.owned,
        relativePath = "$album/$title.mp3",
        byteLength = 10,
        modifiedAtMillis = 1,
        title = title,
        artist = artist,
        album = album,
        albumArtist = artist,
        disc = 1,
        trackNumber = 1,
        format = AudioFormat.mp3,
        folder = album,
        available = true,
    )

    /** Lyrica's routes as its documentation and code give them: `/health` and `/lyrics/`. */
    private fun lyrica(server: StandIn, exchange: HttpExchange) {
        val json = "application/json"
        when (exchange.requestURI.path) {
            "/health" -> server.reply(exchange, 200, """{"status":"healthy","version":"1.5.0","service":"Lyrica","mode":"production"}""".toByteArray(), json)
            "/lyrics/" -> {
                val song = query("GET /lyrics/?" + exchange.requestURI.rawQuery).toMap()["song"]
                when (song) {
                    "Yellow" -> server.reply(
                        exchange,
                        200,
                        """{"status":"success","data":{"source":"lrclib","artist":"Coldplay","title":"Yellow","sync_level":"line","hasTimestamps":true,
                           "lyrics":"[00:36.18] Look at the stars\n[00:37.71] Look how they shine for you",
                           "timed_lyrics":[{"id":"lrc_0","text":"Look at the stars","start_time":36189,"end_time":37719},
                                           {"id":"lrc_1","text":"Look how they shine for you","start_time":37719,"end_time":41250}]}}""".toByteArray(),
                        json,
                    )
                    "Instrumental" -> server.reply(
                        exchange,
                        200,
                        """{"status":"error","error":{"message":"No lyrics found","details":"All enabled fetchers returned no result"}}""".toByteArray(),
                        json,
                    )
                    else -> {
                        failures.incrementAndGet()
                        server.reply(
                            exchange,
                            504,
                            """{"status":"error","error":{"message":"Request timed out","details":"Lyrics fetch took too long"}}""".toByteArray(),
                            json,
                        )
                    }
                }
            }
            else -> server.reply(exchange, 404, "<!doctype html><title>404 Not Found</title>".toByteArray(), "text/html")
        }
    }
}
