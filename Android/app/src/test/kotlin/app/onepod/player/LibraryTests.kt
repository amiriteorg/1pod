package app.onepod.player

import app.onepod.core.EmbeddedArtwork
import app.onepod.core.Page
import app.onepod.core.TrackID
import app.onepod.core.coverCacheKey
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LibraryTests {
    private val main = TestMain()
    private val group = "11111111-2222-4333-8444-555555555555"
    private val hurting = """{"release-groups":[{"id":"$group","title":"The Hurting","score":100,"primary-type":"Album","artist-credit":[{"name":"Tears for Fears","artist":{"name":"Tears for Fears"}}]}]}"""

    @Before
    fun setUp() {
        TestWeb.install()
        TestWeb.reset()
        FakePicture.install()
    }

    @After
    fun tearDown() {
        main.close()
        TestWeb.reset()
    }

    // MARK: Search keys

    @Test
    fun searchKeysTypeAsTheWheelDoes() {
        assertEquals(38, SearchKeys.all.size)
        assertEquals("A", SearchKeys.all[SearchKeys.start])
        assertEquals(listOf("⌫", "␣"), SearchKeys.all.take(2))
        var query = ""
        query = SearchKeys.type("␣", query)
        assertEquals("", query)
        query = SearchKeys.type("⌫", query)
        assertEquals("", query)
        for (key in listOf("T", "E", "A", "R", "␣", "␣", "S")) query = SearchKeys.type(key, query)
        assertEquals("Tear s", query)
        query = SearchKeys.type("⌫", query)
        assertEquals("Tear ", query)
        // Forty characters at most.
        var long = ""
        repeat(50) { long = SearchKeys.type("X", long) }
        assertEquals(40, long.length)
        // A character is what a reader sees, not a UTF-16 unit.
        assertEquals("caf", SearchKeys.type("⌫", "café"))
        assertEquals("a", SearchKeys.type("⌫", "a😀"))
    }

    @Test
    fun theSearchPagesAreSearches() {
        assertTrue(Page.Search(0).isSearch)
        assertTrue(Page.PodcastSearch(3).isSearch)
        assertTrue(Page.ServerSearch(1).isSearch)
        assertFalse(Page.Home(0).isSearch)
        assertFalse(Page.Podcasts(0).isSearch)
    }

    // MARK: Cover cache

    @Test
    fun theLastCoversUsedStayWhateverHappens() {
        // No room at all beyond the last two used.
        val cache = CoverCache(megabytes = 0, keep = 2)
        val a = FakeImage(600, 600, ByteArray(0))
        val b = FakeImage(600, 600, ByteArray(0))
        val c = FakeImage(600, 600, ByteArray(0))
        cache.hold(a, "a")
        cache.hold(b, "b")
        assertSame(a, cache.image("a"))
        cache.hold(c, "c")
        assertNull("the least recently used goes", cache.image("b"))
        assertSame(a, cache.image("a"))
        assertSame(c, cache.image("c"))
        cache.remove("a")
        assertNull(cache.image("a"))
        cache.removeAll()
        assertNull(cache.image("c"))
    }

    @Test
    fun coversBeyondTheLastUsedStayAsRoomAllows() {
        // A megabyte holds two 360-pixel covers, and keeps only one recently used.
        val cache = CoverCache(megabytes = 1, keep = 1)
        val images = (0 until 4).map { FakeImage(360, 360, ByteArray(0)) }
        images.forEachIndexed { at, image -> cache.hold(image, "$at") }
        assertNull(cache.image("0"))
        assertNull(cache.image("1"))
        assertSame(images[2], cache.image("2"))
        assertSame(images[3], cache.image("3"))
    }

    // MARK: Covers inside files

    @Test
    fun aPictureInsideAFileIsDecodedOffTheMainThread() {
        val lookup = Lookup(temporaryFolder(), "1.0", main.scope)
        val id = TrackID.of("abc")!!
        val reads = AtomicInteger()
        val art = EmbeddedArtwork.of("", FakePicture.bytes("inside"))!!
        val arrived = AtomicInteger()
        lookup.onArrival = { arrived.incrementAndGet() }
        val first = main.run { lookup.embedded(id) { reads.incrementAndGet(); art } }
        assertEquals(CoverState.Pending, first)
        main.until(what = "the picture") { lookup.embedded(id) { reads.incrementAndGet(); art } is CoverState.Ready }
        assertEquals(1, reads.get())
        assertEquals(1, arrived.get())
        val image = main.run { lookup.embedded(id) { null }.image as FakeImage }
        assertEquals("inside", FakePicture.label(image.bytes))

        // A track with no picture is not asked again on every frame.
        val bare = TrackID.of("bare")!!
        val asked = AtomicInteger()
        assertEquals(CoverState.None, main.run { lookup.embedded(bare) { asked.incrementAndGet(); null } })
        assertEquals(CoverState.None, main.run { lookup.embedded(bare) { asked.incrementAndGet(); null } })
        assertEquals(1, asked.get())
        // Until a cover is found for it.
        main.run { lookup.found(bare) }
        main.run { lookup.embedded(bare) { asked.incrementAndGet(); null } }
        assertEquals(2, asked.get())

        // A changed picture is read again, and the old one is let go.
        main.run { lookup.refresh(id) }
        val changed = EmbeddedArtwork.of("", FakePicture.bytes("changed"))!!
        main.until(what = "the new picture") {
            (lookup.embedded(id) { changed }.image as? FakeImage)?.let { FakePicture.label(it.bytes) } == "changed"
        }
        assertTrue("nothing is asked online for a picture inside a file", TestWeb.sent.isEmpty())
    }

    @Test
    fun aCoverOneSongShowedIsLentToItsAlbum() {
        val lookup = Lookup(temporaryFolder(), "1.0", main.scope)
        val image = FakeImage(600, 600, FakePicture.bytes("lent"))
        main.run { lookup.share(image, "Tears for Fears", "The Hurting") }
        assertSame(image, main.run { lookup.cover("Tears for Fears", "The Hurting", fetch = true) })
        assertSame("the same words are the same album", image, main.run { lookup.cover("tears for fears", "the  hurting", fetch = true) })
        assertNull(main.run { lookup.cover("Tears for Fears", "  ", fetch = true) })
        assertTrue(TestWeb.sent.isEmpty())
    }

    // MARK: Online lookup

    @Test
    fun aCoverIsFoundOnlineKeptAndReadBackLater() {
        val root = temporaryFolder()
        TestWeb.canned["musicbrainz.org"] = { TestWeb.Canned(200, hurting.toByteArray(), "application/json") }
        TestWeb.canned["coverartarchive.org"] = { sent ->
            if (sent.path.endsWith("/front-500")) TestWeb.Canned(200, FakePicture.bytes("front")) else TestWeb.Canned(404)
        }
        val lookup = Lookup(root, "2.5", main.scope)
        val arrived = AtomicInteger()
        lookup.onArrival = { arrived.incrementAndGet() }
        assertNull(main.run { lookup.cover("Tears for Fears", "The Hurting", fetch = true) })
        main.until(what = "the cover") { lookup.cover("Tears for Fears", "The Hurting", fetch = true) != null }
        assertEquals(1, arrived.get())
        val kept = File(root, "Covers/" + coverCacheKey("Tears for Fears", "The Hurting") + ".jpg")
        assertEquals("front", FakePicture.label(kept.readBytes()))

        val searches = TestWeb.sent.filter { it.host == "musicbrainz.org" }
        assertEquals("the first search found it", 1, searches.size)
        assertTrue(searches[0].url.startsWith("https://musicbrainz.org/ws/2/release-group?query="))
        assertTrue("nothing but the names is sent", searches[0].url.contains("Hurting") && !searches[0].url.contains(".mp3"))
        val archive = TestWeb.sent.filter { it.host == "coverartarchive.org" }
        assertEquals(listOf("https://coverartarchive.org/release-group/$group/front-500"), archive.map { it.url })
        for (sent in TestWeb.sent) {
            assertEquals("1Pod/2.5 ( https://1pod.app )", sent.header("User-Agent"))
            assertFalse(sent.useCaches)
            assertEquals("GET", sent.method)
        }

        // The app opened again: the cover is on the phone, and nothing is asked.
        TestWeb.reset()
        val again = Lookup(root, "2.5", main.scope)
        assertNull("read and decoded off the main thread first", main.run { again.cover("Tears for Fears", "The Hurting", fetch = true) })
        main.until(what = "the kept cover") { again.cover("Tears for Fears", "The Hurting", fetch = true) != null }
        assertTrue(TestWeb.sent.isEmpty())
    }

    @Test
    fun aBusyDatabaseIsAskedAgainAndTheArchiveAtAnotherSize() {
        val asked = AtomicInteger()
        TestWeb.canned["musicbrainz.org"] = {
            if (asked.incrementAndGet() == 1) TestWeb.Canned(503) else TestWeb.Canned(200, hurting.toByteArray())
        }
        // The archive has it in full, not yet at the usual size, and drops the first try.
        val tries = AtomicInteger()
        TestWeb.canned["coverartarchive.org"] = { sent ->
            when {
                sent.path.endsWith("/front-500") -> TestWeb.Canned(404)
                sent.path.endsWith("/front") && tries.incrementAndGet() == 1 -> TestWeb.Canned(502)
                sent.path.endsWith("/front") -> TestWeb.Canned(200, FakePicture.bytes("full"))
                else -> TestWeb.Canned(404)
            }
        }
        val lookup = Lookup(temporaryFolder(), "1.0", main.scope)
        main.run { lookup.cover("Tears for Fears", "The Hurting", fetch = true) }
        main.until(seconds = 20.0, what = "the cover") { lookup.cover("Tears for Fears", "The Hurting", fetch = true) != null }
        val searches = TestWeb.sent.filter { it.host == "musicbrainz.org" }
        assertEquals(2, searches.size)
        assertEquals(searches[0].url, searches[1].url)
        assertTrue("asked again after a wait", searches[1].at - searches[0].at >= 1900)
        val archive = TestWeb.sent.filter { it.host == "coverartarchive.org" }.map { it.path.substringAfterLast('/') }
        assertEquals(listOf("front-500", "front", "front"), archive)
    }

    @Test
    fun anAlbumWithNoCoverAnywhereIsLeftForTwoWeeks() {
        val root = temporaryFolder()
        TestWeb.canned["musicbrainz.org"] = { TestWeb.Canned(200, """{"release-groups":[]}""".toByteArray()) }
        TestWeb.canned["www.wikidata.org"] = { TestWeb.Canned(200, """{"query":{"search":[]}}""".toByteArray()) }
        val lookup = Lookup(root, "1.0", main.scope)
        main.run { lookup.cover("Relay Desk", "Night Signals", fetch = true) }
        val misses = File(root, "Covers/misses.json")
        main.until(seconds = 30.0, what = "the miss to be noted") { misses.exists() }
        val searches = TestWeb.sent.filter { it.host == "musicbrainz.org" }
        assertTrue(searches.size >= 2)
        // One a second to the database, whoever asks.
        for ((before, after) in searches.zipWithNext()) assertTrue("${after.at - before.at} ms apart", after.at - before.at >= 1050)
        val wikidata = TestWeb.sent.filter { it.host == "www.wikidata.org" }
        assertEquals("the other catalogue stands in", 1, wikidata.size)
        assertTrue(TestWeb.sent.none { it.host == "coverartarchive.org" })
        val text = misses.readText()
        val key = coverCacheKey("Relay Desk", "Night Signals")
        assertTrue(text.contains(key))
        val until = Regex("\"$key\":(\\d+)").find(text)!!.groupValues[1].toLong()
        val twoWeeks = 14 * 86_400_000L
        assertTrue(until - System.currentTimeMillis() in (twoWeeks - 120_000)..twoWeeks)

        // Opened again, the album is not asked for until then.
        TestWeb.reset()
        val again = Lookup(root, "1.0", main.scope)
        assertNull(main.run { again.cover("Relay Desk", "Night Signals", fetch = true) })
        Thread.sleep(300)
        assertTrue(TestWeb.sent.isEmpty())
    }

    @Test
    fun nothingIsAskedOnlineWithFetchOffOrAfterLookupIsSwitchedOff() {
        TestWeb.canned["musicbrainz.org"] = { TestWeb.Canned(200, hurting.toByteArray()) }
        TestWeb.canned["coverartarchive.org"] = { TestWeb.Canned(200, FakePicture.bytes("front")) }
        val lookup = Lookup(temporaryFolder(), "1.0", main.scope)
        assertNull(main.run { lookup.cover("Tears for Fears", "The Hurting", fetch = false) })
        // Switched off before its turn: what waits is dropped.
        main.run {
            lookup.prefetch(listOf("A" to "One", "B" to "Two", "C" to "Three"))
            lookup.stopFetching()
        }
        Thread.sleep(1500)
        assertTrue("at most the one already under way", TestWeb.sent.count { it.host == "musicbrainz.org" } <= 1)
    }

    @Test
    fun anArtistIsLookedUp() {
        TestWeb.canned["musicbrainz.org"] = { sent ->
            if (sent.url.contains("Relay")) {
                TestWeb.Canned(200, """{"artists":[{"name":"Relay Desk","score":100,"type":"Group","area":{"name":"Norway"},"disambiguation":"ambient duo","life-span":{"begin":"2009-04-01","end":null},"tags":[{"name":"ambient","count":7}]}]}""".toByteArray())
            } else {
                TestWeb.Canned(400)
            }
        }
        val lookup = Lookup(temporaryFolder(), "1.0", main.scope)
        val asked = main.run {
            lookup.findArtist("Relay Desk")
            lookup.findArtist("Nobody Known")
            lookup.artists["Relay Desk"]
        }
        assertEquals(Lookup.ArtistState.Searching, asked)
        main.until(what = "both answers") { lookup.artists.values.none { it == Lookup.ArtistState.Searching } }
        val found = main.run { lookup.artists["Relay Desk"] } as Lookup.ArtistState.Found
        assertEquals("Norway", found.info.area)
        assertEquals("a refused question is no match", Lookup.ArtistState.Unknown, main.run { lookup.artists["Nobody Known"] })
        assertTrue(TestWeb.sent.all { it.url.startsWith("https://musicbrainz.org/ws/2/artist?query=") })
    }

    @Test
    fun onlyHttpsIsAsked() {
        val failure = runCatching { main.run { Requests.data("http://localhost:1/plain") } }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure is java.io.IOException)
        assertTrue(TestWeb.sent.isEmpty())
    }

    @Test
    fun aLongAnswerIsCutOrRefusedAsAsked() {
        TestWeb.canned["example.org"] = { TestWeb.Canned(200, ByteArray(100) { 7 }) }
        val cut = main.run { Requests.data("https://example.org/long", limit = 10, cut = true) }
        assertArrayEquals(ByteArray(10) { 7 }, cut.body)
        val refused = runCatching { main.run { Requests.data("https://example.org/long", limit = 99) } }.exceptionOrNull()
        assertTrue(refused is java.io.IOException)
        assertEquals(100, main.run { Requests.data("https://example.org/long", limit = 100) }.body.size)
    }
}
