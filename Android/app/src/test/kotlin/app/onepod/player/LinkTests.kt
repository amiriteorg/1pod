package app.onepod.player

import app.onepod.core.FeedLogin
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** LinkAdder: what an address answers with says what it is. */
class LinkTests {
    private val main = TestMain()
    private val feed = """<rss version="2.0"><channel><title>Relay Talk</title><item><title>One</title><guid>1</guid><enclosure url="https://files.example.net/1.mp3" type="audio/mpeg"/></item></channel></rss>"""
    private val server: StandIn = StandIn { exchange ->
        when (exchange.requestURI.path) {
            "/feed" -> reply(exchange, 200, feed.toByteArray(), "text/xml")
            "/empty" -> reply(exchange, 200, "<rss version=\"2.0\"><channel><title>None</title></channel></rss>".toByteArray(), "text/xml")
            "/private" -> if (exchange.requestHeaders.getFirst("Authorization") == "Basic YW5uOnNlY3JldA==") reply(exchange, 200, feed.toByteArray(), "text/xml") else reply(exchange, 401)
            "/page" -> reply(exchange, 200, """<!doctype html><html><head><link rel="alternate" type="application/rss+xml" href="/feed"></head></html>""".toByteArray(), "text/html")
            "/plain" -> reply(exchange, 200, "<!doctype html><html></html>".toByteArray(), "text/html")
            "/shows.opml" -> reply(exchange, 200, """<opml version="2.0"><body><outline type="rss" text="A" xmlUrl="https://feeds.example.org/a.xml"/></body></opml>""".toByteArray(), "text/xml")
            "/talk.mp3" -> reply(exchange, 200, ByteArray(9000), "audio/mpeg")
            "/live" -> {
                exchange.responseHeaders.add("icy-name", " Relay FM ")
                exchange.responseHeaders.add("Content-Type", "audio/mpeg")
                exchange.sendResponseHeaders(200, 0)
                try {
                    exchange.responseBody.use { out -> while (true) out.write(ByteArray(4096)) }
                } catch (_: IOException) {
                }
            }
            else -> reply(exchange, 404)
        }
    }

    /** A typed address has to have a dot in it, so the server is asked by its number. */
    private val base = "https://127.0.0.1:${server.port}"
    private val links = LinkAdder(main.scope)
    private var found: LinkAdder.Found? = null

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

    private fun resolve(address: String, user: String = "", password: String = ""): LinkAdder.Found? {
        found = null
        main.run {
            if (links.asked == null) links.open(LinkAdder.Kind.any, "")
            links.resolve(address, user, password) { found = it }
        }
        main.until(what = "the answer") { !links.working }
        return found
    }

    @Test
    fun aFeedIsAPodcastAndSoIsThePageThatNamesIt() {
        val direct = resolve("127.0.0.1:${server.port}/feed") as LinkAdder.Found.Feed
        assertEquals(base + "/feed", direct.address)
        assertEquals("Relay Talk", direct.feed.title)
        assertNull(direct.login)
        assertNull("the sheet goes once it is found", links.asked)
        assertEquals(base + "/feed", (resolve(base + "/page") as LinkAdder.Found.Feed).address)
        assertNull(resolve(base + "/plain"))
        assertEquals("1Pod found no podcast, audio file or station there.", links.note)
        assertTrue("the sheet stays, to try another", links.asked != null)
        assertNull(resolve(base + "/empty"))
        assertEquals("That feed has no episodes to play.", links.note)
        assertNull(resolve(base + "/none"))
        assertEquals("127.0.0.1 answered with an error (404).", links.note)
        assertNull(resolve("not an address"))
        assertEquals("That does not look like a web address.", links.note)
        assertTrue(TestWeb.sent.all { it.header("User-Agent") == "1Pod" })
    }

    @Test
    fun oneThatAsksForAPasswordIsGivenIt() {
        assertNull(resolve(base + "/private"))
        assertTrue(links.needsLogin && links.askedForLogin)
        assertEquals("This podcast asks for a name and a password.", links.note)
        assertNull(resolve(base + "/private", "ann", "wrong"))
        assertEquals("The name or the password is wrong.", links.note)
        val feed = resolve(base + "/private", " ann ", "secret") as LinkAdder.Found.Feed
        assertEquals(FeedLogin(user = "ann", password = "secret"), feed.login)
        // Written into the address, they are taken out of it.
        val typed = resolve("https://ann:secret@127.0.0.1:${server.port}/private") as LinkAdder.Found.Feed
        assertEquals(base + "/private", typed.address)
        assertEquals("secret", typed.login!!.password)
    }

    @Test
    fun aStationAFileAndAListAreToldApart() {
        val started = System.currentTimeMillis()
        val station = (resolve(base + "/live") as LinkAdder.Found.Station).station
        assertTrue("it is not read to its end", System.currentTimeMillis() - started < 5000)
        assertEquals("Relay FM", station.name)
        assertEquals(base + "/live", station.address)
        val file = resolve(base + "/talk.mp3") as LinkAdder.Found.Audio
        assertEquals("talk.mp3", file.name)
        assertEquals(9000L, file.byteLength)
        assertEquals(1, server.requests.count { it == "GET /talk.mp3" })
        val shows = resolve(base + "/shows.opml") as LinkAdder.Found.Shows
        assertEquals(listOf("https://feeds.example.org/a.xml"), shows.shows.map { it.feed })
    }

    @Test
    fun aLinkFromApplePodcastsIsLookedUp() {
        TestWeb.canned["itunes.apple.com"] = { TestWeb.Canned(200, """{"results":[{"collectionName":"Relay Talk","artistName":"Desk","feedUrl":"${base}/feed"}]}""".toByteArray()) }
        val feed = resolve("https://podcasts.apple.com/us/podcast/relay-talk/id123456789") as LinkAdder.Found.Feed
        assertEquals(base + "/feed", feed.address)
        assertTrue(TestWeb.sent.none { it.host == "podcasts.apple.com" })
    }

    @Test
    fun closingTheSheetStopsTheLooking() {
        main.run {
            links.open(LinkAdder.Kind.privatePodcast, "")
            assertTrue(links.needsLogin)
            assertFalse(links.askedForLogin)
            links.resolve(base + "/feed", "", "") { found = it }
            links.cancel()
        }
        assertFalse(links.working)
        assertNull(links.asked)
        Thread.sleep(300)
        assertNull(found)
    }
}
