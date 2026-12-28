package app.onepod.player

import app.onepod.core.FeedLogin
import app.onepod.core.PodcastEpisode
import app.onepod.core.PodcastRef
import app.onepod.core.PodcastShow
import app.onepod.core.TrackID
import app.onepod.core.coverCacheKey
import app.onepod.core.parsePodcastFeed
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** PodcastLibrary against a feed on a stand-in server over TLS, and canned directory replies. */
class PodcastTests {
    private val main = TestMain()
    private val root = temporaryFolder()
    private val temporary = temporaryFolder()
    private val held = CountDownLatch(1)
    private val episode = ByteArray(300_000) { (it % 199).toByte() }
    private val server: StandIn = StandIn { exchange ->
        when (exchange.requestURI.path) {
            "/feed.xml" -> reply(exchange, 200, feed().toByteArray(), "application/rss+xml")
            "/art.jpg" -> reply(exchange, 200, FakePicture.bytes("show art"), "image/jpeg")
            "/ep2.mp3" -> reply(exchange, 200, episode, "audio/mpeg")
            "/ep1.mp3" -> reply(exchange, 200, ByteArray(1000) { 1 }, "audio/mpeg")
            "/private.xml", "/private2.mp3" -> when {
                exchange.requestHeaders.getFirst("Authorization") != "Basic YW5uOnNlY3JldA==" -> reply(exchange, 401)
                exchange.requestURI.path == "/private.xml" -> reply(exchange, 200, feed().replace("/ep2.mp3", "/private2.mp3").replace("/art.jpg", "/none.jpg").toByteArray(), "application/rss+xml")
                else -> reply(exchange, 200, episode, "audio/mpeg")
            }
            "/slow.mp3" -> {
                held.await(20, TimeUnit.SECONDS)
                reply(exchange, 200, episode, "audio/mpeg")
            }
            else -> reply(exchange, 404, "<html>gone</html>".toByteArray(), "text/html")
        }
    }
    private val feedAddress: String get() = server.base + "/feed.xml"

    /** The feed no longer lists its first episode. */
    @Volatile
    private var firstDropped = false

    private fun feed(): String = whole().let { if (firstDropped) it.replace(Regex("<item><title>Episode One.*?</item>", RegexOption.DOT_MATCHES_ALL), "") else it }

    private fun whole(): String = """<?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
        <title>Relay Talk</title><itunes:author>Relay Desk</itunes:author><itunes:image href="${server.base}/art.jpg"/>
        <item><title>Episode One</title><guid>ep-1</guid><pubDate>Mon, 01 Dec 2026 10:00:00 GMT</pubDate>
          <enclosure url="http://localhost:${server.port}/ep1.mp3" length="1000" type="audio/mpeg"/></item>
        <item><title>Episode Two</title><guid>ep-2</guid><pubDate>Tue, 02 Dec 2026 10:00:00 GMT</pubDate>
          <enclosure url="${server.base}/ep2.mp3" length="300000" type="audio/mpeg"/></item>
        </channel></rss>"""

    @Before
    fun setUp() {
        TestWeb.install()
        TestWeb.reset()
        FakePicture.install()
    }

    @After
    fun tearDown() {
        held.countDown()
        main.close()
        server.close()
        TestWeb.reset()
    }

    private val keychain = testKeychain()

    /** Whether the phone is on Wi-Fi. */
    @Volatile
    private var unmetered = true

    private fun podcasts() = PodcastLibrary(root, temporary, keychain, { unmetered }, main.scope)

    @Test
    fun theDirectoryIsAskedOnceTypingSettles() {
        TestWeb.canned["itunes.apple.com"] = { sent ->
            val body = if (sent.url.contains("term=rel")) {
                """{"resultCount":1,"results":[{"collectionName":"Relay Talk","artistName":"Relay Desk","feedUrl":"$feedAddress","artworkUrl600":"${server.base}/art.jpg"}]}"""
            } else {
                """{"resultCount":0,"results":[]}"""
            }
            TestWeb.Canned(200, body.toByteArray(), "application/json")
        }
        val podcasts = podcasts()
        main.run {
            podcasts.query = "r"
            podcasts.query = "re"
            podcasts.query = "rel"
        }
        assertTrue(podcasts.searching)
        main.until(what = "the results") { !podcasts.searching }
        assertEquals(listOf("Relay Talk"), podcasts.results.map { it.title })
        assertEquals("Relay Desk", podcasts.results[0].author)
        assertEquals("", podcasts.searchNote)
        assertEquals(1, TestWeb.sent.size)
        val asked = TestWeb.sent[0]
        assertTrue(asked.url.startsWith("https://itunes.apple.com/search?"))
        assertTrue(asked.url.contains("term=rel"))
        assertEquals("1Pod/0.1", asked.header("User-Agent"))
        assertFalse(asked.useCaches)

        main.run { podcasts.query = "zz" }
        main.until(what = "no results") { !podcasts.searching }
        assertEquals("No shows found.", podcasts.searchNote)
        main.run { podcasts.query = "z" }
        assertFalse(podcasts.searching)
        assertTrue(podcasts.results.isEmpty())
        assertEquals("", podcasts.searchNote)

        TestWeb.canned["itunes.apple.com"] = { TestWeb.Canned(503, "<html>busy</html>".toByteArray()) }
        main.run { podcasts.query = "relay" }
        main.until(what = "the failure") { !podcasts.searching }
        assertEquals("Could not reach the directory.", podcasts.searchNote)
        assertEquals(SearchKeys.start, podcasts.keyIndex)
    }

    @Test
    fun aCoverThatFailsIsNotAskedForOnEveryRedraw() {
        TestWeb.canned["itunes.apple.com"] = {
            val body = """{"resultCount":1,"results":[{"collectionName":"Relay Talk","artistName":"Relay Desk","feedUrl":"$feedAddress","artworkUrl600":"${server.base}/missing.jpg"}]}"""
            TestWeb.Canned(200, body.toByteArray(), "application/json")
        }
        val podcasts = podcasts()
        main.run { podcasts.query = "relay" }
        main.until(what = "the results") { !podcasts.searching && podcasts.results.isNotEmpty() }
        fun asked() = server.requests.count { it.endsWith("/missing.jpg") }
        assertNull(main.run { podcasts.cover(feedAddress) })
        main.until(what = "the first try") { asked() == 1 }
        // The rows are drawn again and again while it fails: it is not asked for again at once.
        repeat(40) {
            Thread.sleep(25)
            assertNull(main.run { podcasts.cover(feedAddress) })
        }
        assertEquals(1, asked())
    }

    @Test
    fun aFeedIsReadSubscribedToAndKept() {
        val podcasts = podcasts()
        val show = PodcastRef(feed = feedAddress, title = "")
        main.run { podcasts.refresh(show) }
        assertTrue(show.feed in podcasts.loading)
        main.until(what = "the feed") { podcasts.episodes[show.feed] != null }
        assertEquals(listOf("ep-2", "ep-1"), podcasts.episodes[show.feed]!!.map { it.id })
        assertFalse(show.feed in podcasts.failed)
        // Read in the last ten minutes, it is not read again unless asked to be.
        main.run { podcasts.refresh(show) }
        assertEquals(1, server.requests.count { it == "GET /feed.xml" })
        main.run { podcasts.refresh(show, force = true) }
        main.until(what = "the second read") { server.requests.count { it == "GET /feed.xml" } == 2 && show.feed !in podcasts.loading }

        main.run { podcasts.toggleSubscription(PodcastRef(feed = show.feed, title = "Relay Talk")) }
        main.run { podcasts.toggleSubscription(PodcastRef(feed = "https://localhost:1/another.xml", title = "Another Show")) }
        assertEquals(listOf("Another Show", "Relay Talk"), podcasts.subscriptions.map { it.title })
        assertTrue(podcasts.isSubscribed(show))

        // Kept in podcasts.json, and read back when the app opens again.
        assertTrue(File(root, "podcasts.json").isFile)
        val again = podcasts()
        assertEquals(podcasts.subscriptions, again.subscriptions)
        assertEquals(podcasts.episodes, again.episodes)
        main.run { again.toggleSubscription(PodcastRef(feed = "https://localhost:1/another.xml", title = "Another Show")) }
        assertEquals(listOf("Relay Talk"), podcasts().subscriptions.map { it.title })

        // A feed that is not there.
        val gone = PodcastRef(feed = server.base + "/nothing.xml", title = "Nothing")
        main.run { podcasts.refresh(gone) }
        main.until(what = "the failure") { gone.feed in podcasts.failed && gone.feed !in podcasts.loading }
        assertNull(podcasts.episodes[gone.feed])
        main.run { podcasts.refresh(PodcastRef(feed = "not an address", title = "")) }
        assertTrue("not an address" in podcasts.failed)
        assertTrue(TestWeb.sent.all { it.url.startsWith(server.base + "/") && it.header("User-Agent") == "1Pod/0.1" })
    }

    @Test
    fun aShowsCoverIsFetchedOnceAndKept() {
        val podcasts = podcasts()
        val show = PodcastRef(feed = feedAddress, title = "Relay Talk")
        // No address for it yet.
        assertNull(main.run { podcasts.cover(show.feed) })
        main.run { podcasts.refresh(show) }
        main.until(what = "the feed") { podcasts.episodes[show.feed] != null }
        main.run { podcasts.toggleSubscription(show) }
        val arrived = CopyOnWriteArrayList<String>()
        podcasts.onCover = { arrived += "cover" }
        main.until(what = "the cover") { podcasts.cover(show.feed) != null }
        assertEquals(listOf("cover"), arrived)
        assertEquals("show art", FakePicture.label((podcasts.covers[show.feed] as FakeImage).bytes))
        val kept = File(root, "PodcastCovers/" + coverCacheKey("podcast", show.feed) + ".jpg")
        assertEquals("show art", FakePicture.label(kept.readBytes()))
        assertEquals(1, server.requests.count { it == "GET /art.jpg" })

        // The app opened again: read here and now, so it is in place when the page slides in.
        val again = podcasts()
        assertNotNull(main.run { again.cover(show.feed) })
        assertEquals(1, server.requests.count { it == "GET /art.jpg" })
    }

    @Test
    fun aDownloadedEpisodeTheFeedDroppedIsStillListed() {
        val podcasts = podcasts()
        val show = PodcastRef(feed = feedAddress, title = "Relay Talk")
        main.run { podcasts.refresh(show) }
        main.until(what = "the feed") { podcasts.episodes[show.feed] != null }
        val one = podcasts.episodes[show.feed]!!.first { it.id == "ep-1" }
        main.run { podcasts.remember(one, TrackID.of("owned-ep1")!!, show) }
        firstDropped = true
        main.run { podcasts.refresh(show, force = true) }
        main.until(what = "the second read") { show.feed !in podcasts.loading }
        assertEquals(listOf("ep-2", "ep-1"), podcasts.episodes[show.feed]!!.map { it.id })
        // Taken off the phone, it has its own address still, so it stays in the list to download again.
        main.run { podcasts.forget(track = TrackID.of("owned-ep1")!!) }
        assertEquals(listOf("ep-2", "ep-1"), podcasts.episodes[show.feed]!!.map { it.id })
    }

    @Test
    fun aShowOnlyDownloadedFromIsListedWithItsEpisodes() {
        val podcasts = podcasts()
        val show = PodcastRef(feed = feedAddress, title = "Relay Talk")
        main.run { podcasts.refresh(show) }
        main.until(what = "the feed") { podcasts.episodes[show.feed] != null }
        assertTrue(podcasts.shows.isEmpty())
        val one = podcasts.episodes[show.feed]!!.first { it.id == "ep-1" }
        val track = TrackID.of("owned-ep1")!!
        main.run { podcasts.remember(one, track, show) }
        assertEquals(listOf("Relay Talk"), podcasts.shows.map { it.title })
        assertTrue(podcasts.subscriptions.isEmpty())
        // As an earlier version left it, which let the feed drop the episode from the list.
        val file = File(root, "podcasts.json")
        val saved = Json.parseToJsonElement(file.readText()).jsonObject
        val listed = saved["episodes"]!!.jsonObject[show.feed]!!.jsonArray.filter { it.jsonObject["id"]!!.jsonPrimitive.content != "ep-1" }
        file.writeText(JsonObject(saved + ("episodes" to JsonObject(mapOf(show.feed to JsonArray(listed))))).toString())
        val again = podcasts()
        assertEquals(listOf("ep-2", "ep-1"), again.episodes[show.feed]!!.map { it.id })
        assertEquals("Episode One", again.episodes[show.feed]!![1].title)
        // It cannot be downloaded again, so it leaves the list with its file.
        main.run { again.forget(track = track) }
        assertEquals(listOf("ep-2"), again.episodes[show.feed]!!.map { it.id })
        assertTrue(again.shows.isEmpty())
    }

    @Test
    fun aCoverSeenInASearchIsKeptOnlyWithItsShow() {
        TestWeb.canned["itunes.apple.com"] = { sent ->
            val body = if (sent.url.contains("term=relay")) {
                """{"resultCount":1,"results":[{"collectionName":"Relay Talk","artistName":"Relay Desk","feedUrl":"$feedAddress","artworkUrl600":"${server.base}/art.jpg"}]}"""
            } else {
                """{"resultCount":0,"results":[]}"""
            }
            TestWeb.Canned(200, body.toByteArray(), "application/json")
        }
        val kept = File(root, "PodcastCovers/" + coverCacheKey("podcast", feedAddress) + ".jpg")
        val podcasts = podcasts()
        fun search(term: String) {
            main.run { podcasts.query = term }
            main.until(what = "the results") { !podcasts.searching }
        }
        search("relay")
        main.until(what = "the cover") { podcasts.cover(feedAddress) != null }
        assertFalse(kept.exists())
        // The next search lets it go.
        search("other")
        assertTrue(podcasts.covers.isEmpty())
        search("relay")
        main.until(what = "the cover again") { podcasts.cover(feedAddress) != null }
        main.run { podcasts.toggleSubscription(podcasts.results[0].ref) }
        assertEquals("show art", FakePicture.label(kept.readBytes()))
        // One left on the phone by an earlier version goes when the app opens.
        val stray = File(root, "PodcastCovers/stray.jpg").apply { writeText("old") }
        podcasts()
        assertFalse(stray.exists())
        assertTrue(kept.exists())
    }

    @Test
    fun anEpisodeIsDownloadedAndHandedOver() {
        val podcasts = podcasts()
        val show = PodcastRef(feed = feedAddress, title = "Relay Talk")
        main.run { podcasts.refresh(show) }
        main.until(what = "the feed") { podcasts.episodes[show.feed] != null }
        val (two, one) = podcasts.episodes[show.feed]!!
        val handed = CopyOnWriteArrayList<Triple<PodcastEpisode, PodcastRef, ByteArray>>()
        val files = CopyOnWriteArrayList<File>()
        val failed = CopyOnWriteArrayList<PodcastEpisode>()
        podcasts.onDownloaded = { episode, from, file, _ ->
            files += file
            handed += Triple(episode, from, file.readBytes())
        }
        podcasts.onFailed = { failed += it }
        main.run {
            podcasts.download(two, show)
            podcasts.download(two, show)
            podcasts.download(one, show)
        }
        assertEquals(0.0, podcasts.progress[two.id]!!, 0.0)
        main.until(what = "both episodes") { handed.size == 2 }
        assertTrue(podcasts.progress.isEmpty())
        val byID = handed.associateBy { it.first.id }
        assertArrayEquals(episode, byID.getValue("ep-2").third)
        assertEquals(show, byID.getValue("ep-2").second)
        assertEquals(1000, byID.getValue("ep-1").third.size)
        assertTrue("asked once, though asked for twice", server.requests.count { it == "GET /ep2.mp3" } == 1)
        // The plain address in the feed was asked over HTTPS.
        assertTrue(TestWeb.sent.any { it.url == server.base + "/ep1.mp3" })
        // Handed over, the downloaded file is let go.
        assertTrue(files.all { !it.exists() })
        assertTrue(files.all { it.name.endsWith("-Episode Two.mp3") || it.name.endsWith("-Episode One.mp3") })
        assertTrue(File(temporary, "1Pod-podcasts").list()!!.isEmpty())

        // One that cannot be downloaded is reported.
        val gone = PodcastEpisode(id = "ep-0", title = "Gone", audio = server.base + "/gone.mp3")
        main.run { podcasts.download(gone, show) }
        main.until(what = "the failure") { failed.isNotEmpty() }
        assertEquals("ep-0", failed[0].id)
        assertNull(podcasts.progress["ep-0"])

        // The library keeps the episode as a track of its own.
        val track = TrackID.of("4C1B6E0A-0000-4000-8000-000000000001")!!
        main.run { podcasts.remember(two, track, show) }
        assertTrue(podcasts.holds(track))
        assertEquals(1, podcasts.heldCount)
        assertEquals(track, podcasts.trackID(two))
        assertEquals(show.feed, podcasts.show(track))
        val label = podcasts.label(track)!!
        assertEquals("Episode Two", label.title)
        assertEquals("Relay Desk", label.show!!.author)
        assertNull(podcasts.label(TrackID.of("other")!!))
        // The app opened again remembers it.
        assertTrue(podcasts().holds(track))
        main.run { podcasts.forget(track) }
        assertFalse(podcasts.holds(track))
        assertNull(podcasts.trackID(two))
        assertFalse(podcasts().holds(track))
    }

    @Test
    fun episodesChosenOneAfterAnotherAllDownloadAFewAtATime() {
        // Every episode is held at the server until the test lets them go, so what runs at once shows.
        val letGo = CountDownLatch(1)
        val busy = StandIn { exchange ->
            letGo.await(20, TimeUnit.SECONDS)
            reply(exchange, 200, exchange.requestURI.path.toByteArray(), "audio/mpeg")
        }
        try {
            val podcasts = podcasts()
            val show = PodcastRef(feed = busy.base + "/feed.xml", title = "Relay Talk")
            val chosen = (1..5).map { PodcastEpisode(id = "ep-$it", title = "Episode $it", audio = busy.base + "/ep$it.mp3") }
            val handed = CopyOnWriteArrayList<String>()
            podcasts.onDownloaded = { episode, _, file, _ -> handed += episode.id + " " + file.readText() }
            main.run { chosen.forEach { podcasts.download(it, show) } }
            // Three are asked for at once. The others wait their turn.
            main.until(what = "three requests") { busy.requests.size >= 3 }
            Thread.sleep(400)
            assertEquals(listOf("GET /ep1.mp3", "GET /ep2.mp3", "GET /ep3.mp3"), busy.requests.sorted())
            assertEquals(setOf("ep-1", "ep-2", "ep-3"), podcasts.progress.keys)
            assertTrue("the fourth and fifth say they are waiting", main.run { podcasts.isWaiting(chosen[3]) && podcasts.isWaiting(chosen[4]) })
            assertFalse(main.run { podcasts.isWaiting(chosen[0]) })
            // Chosen again while it waits, it is not put in line twice.
            main.run { podcasts.download(chosen[4], show) }
            letGo.countDown()
            main.until(what = "all five") { handed.size == 5 }
            assertEquals(chosen.map { "${it.id} /ep${it.id.removePrefix("ep-")}.mp3" }.toSet(), handed.toSet())
            assertEquals(5, busy.requests.size)
            assertTrue(podcasts.progress.isEmpty())
            assertFalse(main.run { chosen.any { podcasts.isWaiting(it) } })
        } finally {
            letGo.countDown()
            busy.close()
        }
    }

    @Test
    fun aPrivateFeedsPasswordIsSentHomeAndNowhereElse() {
        val podcasts = podcasts()
        val show = PodcastRef(feed = server.base + "/private.xml", title = "Relay Talk")
        main.run { podcasts.refresh(show) }
        main.until(what = "the answer") { podcasts.loading.isEmpty() }
        assertTrue("it asked for a name and a password", show.feed in podcasts.locked)

        val login = FeedLogin(user = "ann", password = "secret")
        val answer = parsePodcastFeed(feed().toByteArray())
        assertEquals(show, main.run { podcasts.add(show.feed, answer, login) })
        assertTrue(podcasts.isPrivate(show))
        assertTrue(podcasts.locked.isEmpty())
        main.run { podcasts.refresh(show, force = true) }
        main.until(what = "the feed") { podcasts.loading.isEmpty() }
        assertTrue(podcasts.locked.isEmpty())
        // The password is in the keychain and not in the list of podcasts.
        assertFalse(File(root, "podcasts.json").readText().contains("secret"))

        // The app opened again has it still. An episode on the feed's host is asked for with it.
        val again = podcasts()
        assertTrue(again.isPrivate(show))
        val handed = CopyOnWriteArrayList<Long>()
        again.onDownloaded = { _, _, file, asked -> if (asked) handed += file.length() }
        val listed = again.episodes[show.feed]!!.first { it.id == "ep-2" }
        assertEquals(server.base + "/private2.mp3", listed.audio)
        main.run { again.download(listed, show) }
        main.until(what = "the episode") { handed.size == 1 }
        assertEquals(300_000L, handed[0])

        // One on another host is asked for without it.
        TestWeb.canned["files.example.net"] = { TestWeb.Canned(200, ByteArray(500), "audio/mpeg") }
        main.run { again.download(PodcastEpisode(id = "ep-9", title = "Elsewhere", audio = "https://files.example.net/9.mp3"), show) }
        main.until(what = "the other episode") { handed.size == 2 }
        assertNull(TestWeb.sent.first { it.host == "files.example.net" }.header("Authorization"))

        // Removed, the password goes with the show.
        main.run { again.remove(show) }
        assertFalse(again.isPrivate(show))
        assertTrue(again.shows.isEmpty())
        assertNull(again.episodes[show.feed])
        assertFalse(podcasts().isPrivate(show))
    }

    @Test
    fun anEpisodeNobodyAskedForWaitsForWiFi() {
        val podcasts = podcasts()
        val show = PodcastRef(feed = feedAddress, title = "Relay Talk")
        val one = PodcastEpisode(id = "ep-1", title = "Episode One", audio = server.base + "/ep1.mp3")
        val gone = PodcastEpisode(id = "ep-0", title = "Gone", audio = server.base + "/gone.mp3")
        val handed = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val failed = CopyOnWriteArrayList<String>()
        podcasts.onDownloaded = { episode, _, _, asked -> handed += episode.id to asked }
        podcasts.onFailed = { failed += it.id }
        unmetered = false
        main.run { podcasts.download(one, show, asked = false) }
        assertFalse(podcasts.isComing(one))
        assertTrue(server.requests.isEmpty())
        // Pressed for, it comes over any network.
        main.run { podcasts.download(one, show) }
        main.until(what = "the episode") { handed.size == 1 }
        assertEquals("ep-1" to true, handed[0])

        unmetered = true
        main.run {
            podcasts.download(gone, show, asked = false)
            podcasts.download(one, show, asked = false)
        }
        main.until(what = "both") { handed.size == 2 && !podcasts.isComing(gone) }
        assertEquals("ep-1" to false, handed[1])
        assertTrue("one that fails says nothing", failed.isEmpty())
    }

    @Test
    fun aDownloadIsStoppedAndTheNextInLineStarts() {
        val podcasts = podcasts()
        val show = PodcastRef(feed = feedAddress, title = "Relay Talk")
        val slow = (1..3).map { PodcastEpisode(id = "slow-$it", title = "Slow $it", audio = server.base + "/slow.mp3") }
        val two = PodcastEpisode(id = "ep-2", title = "Episode Two", audio = server.base + "/ep2.mp3")
        val three = PodcastEpisode(id = "ep-3", title = "Episode Three", audio = server.base + "/ep2.mp3")
        val handed = CopyOnWriteArrayList<String>()
        val failed = CopyOnWriteArrayList<String>()
        podcasts.onDownloaded = { episode, _, _, _ -> handed += episode.id }
        podcasts.onFailed = { failed += it.id }
        main.run { (slow + two + three).forEach { podcasts.download(it, show) } }
        main.until(what = "three requests") { server.requests.size == 3 }
        assertTrue(podcasts.isWaiting(two) && podcasts.isWaiting(three))
        // Out of the line before its turn, it is never asked for.
        main.run { podcasts.cancel(three) }
        assertFalse(podcasts.isComing(three))
        // Stopped part way, it makes room for the next.
        main.run { podcasts.cancel(slow[0]) }
        assertFalse(podcasts.isComing(slow[0]))
        assertNull(podcasts.progress["slow-1"])
        main.until(what = "the next in line") { handed.isNotEmpty() }
        held.countDown()
        main.until(what = "the others") { handed.size == 3 }
        assertEquals(setOf("ep-2", "slow-2", "slow-3"), handed.toSet())
        assertTrue(failed.isEmpty())
        assertEquals(1, server.requests.count { it == "GET /ep2.mp3" })
        // Whatever a stopped download left goes when the app opens.
        File(temporary, "1Pod-podcasts/left.mp3.part").writeText("half")
        podcasts()
        assertTrue(File(temporary, "1Pod-podcasts").list()!!.isEmpty())
    }

    @Test
    fun whatWasHeardOrLetGoIsRemembered() {
        val podcasts = podcasts()
        val show = PodcastRef(feed = feedAddress, title = "Relay Talk")
        main.run { podcasts.add(feedAddress, parsePodcastFeed(feed().toByteArray()), null) }
        val (two, one) = podcasts.episodes[feedAddress]!!
        main.run { podcasts.mark(listOf(one), heard = true) }
        assertEquals(setOf("ep-1"), podcasts().heard)
        main.run { podcasts.mark(listOf(one), heard = false) }
        assertTrue(podcasts().heard.isEmpty())
        // Deleted before it was heard: not fetched again by itself.
        val track = TrackID.of("owned-ep2")!!
        main.run {
            podcasts.remember(two, track, show)
            podcasts.forget(track)
        }
        assertEquals(setOf("ep-2"), podcasts().letGo)
        // Deleted as it had been heard.
        main.run {
            podcasts.remember(two, track, show)
            podcasts.forget(track, heard = true)
        }
        assertEquals(setOf("ep-2"), podcasts().heard)
        assertTrue(podcasts().letGo.isEmpty())
    }

    @Test
    fun aListOfShowsIsSubscribedToOnce() {
        val podcasts = podcasts()
        val list = listOf(PodcastShow(feed = feedAddress, title = "Relay Talk", author = ""), PodcastShow(feed = server.base + "/b.xml", title = "A Second", author = ""))
        assertEquals(2, main.run { podcasts.subscribe(list) })
        assertEquals(0, main.run { podcasts.subscribe(list) })
        assertEquals(listOf("A Second", "Relay Talk"), podcasts().subscriptions.map { it.title })
    }

    /** A show and its private feed list the same episodes. */
    @Test
    fun removingAShowLeavesWhatIsKeptOfAnotherWithTheSameEpisodes() {
        val podcasts = podcasts()
        val other = PodcastRef(feed = server.base + "/b.xml", title = "Relay Talk Plus")
        val answer = parsePodcastFeed(feed().toByteArray())
        main.run { podcasts.add(feedAddress, answer, null) }
        main.run { podcasts.add(other.feed, answer, null) }
        val (two, one) = podcasts.episodes[feedAddress]!!
        val track = TrackID.of("owned-ep1")!!
        main.run {
            podcasts.remember(one, track, PodcastRef(feed = feedAddress, title = "Relay Talk"))
            podcasts.mark(listOf(two), heard = true)
            podcasts.remove(other)
        }
        assertEquals(track, podcasts.trackID(one))
        assertEquals(feedAddress, podcasts.show(track))
        assertEquals(setOf("ep-2"), podcasts.heard)
    }

    @Test
    fun aPrivateFeedsPasswordGoesWithTheLastOfItsShow() {
        val show = PodcastRef(feed = server.base + "/private.xml", title = "Relay Talk")
        val podcasts = podcasts()
        main.run { podcasts.add(show.feed, parsePodcastFeed(feed().toByteArray()), FeedLogin(user = "ann", password = "secret")) }
        val track = TrackID.of("owned-ep2")!!
        main.run {
            podcasts.remember(podcasts.episodes[show.feed]!![0], track, show)
            podcasts.toggleSubscription(show)
        }
        assertTrue("an episode of it is still here", podcasts().isPrivate(show))
        main.run { podcasts.forget(track) }
        assertFalse(podcasts.isPrivate(show))
        assertFalse(podcasts().isPrivate(show))
        assertTrue("its page asks for them again", show.feed in podcasts.locked)
        main.run { podcasts.refresh(show) }
        main.until(what = "the answer") { podcasts.loading.isEmpty() }
        assertTrue(show.feed in podcasts.locked)
    }
}
