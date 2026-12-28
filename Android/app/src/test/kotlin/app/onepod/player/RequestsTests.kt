package app.onepod.player

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Where a request may go when the server it was sent to points somewhere else. */
class RequestsTests {
    private val server = StandIn { exchange ->
        when (exchange.requestURI.path) {
            "/away" -> {
                exchange.responseHeaders.add("Location", "https://elsewhere.example.net/collect")
                reply(exchange, 302)
            }
            "/moved" -> {
                exchange.responseHeaders.add("Location", "/here")
                reply(exchange, 301)
            }
            "/here" -> reply(exchange, 200, "on the same server".toByteArray(), "text/plain")
            "/live" -> {
                exchange.responseHeaders.add("icy-name", "Relay FM")
                exchange.responseHeaders.add("Content-Type", "audio/mpeg")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out -> while (true) out.write(ByteArray(4096) { 7 }) }
            }
            else -> reply(exchange, 404)
        }
    }
    private val secret = "Authorization" to "Basic dGVzdGVyOmFwcC1wYXNz"

    @Before
    fun setUp() {
        TestWeb.install()
        TestWeb.reset()
        TestWeb.canned["elsewhere.example.net"] = { TestWeb.Canned(200, "collected".toByteArray()) }
    }

    @After
    fun tearDown() {
        server.close()
        TestWeb.reset()
    }

    private fun elsewhere() = TestWeb.sent.filter { it.host == "elsewhere.example.net" }

    @Test
    fun aRequestToTheListenersServerIsNotSentToAnotherHost() {
        try {
            runBlocking { Requests.data(server.base + "/away", headers = listOf(secret), sameServer = true) }
            fail("a redirect to another host is refused")
        } catch (_: IOException) {
        }
        assertEquals(emptyList<TestWeb.Sent>(), elsewhere())

        val to = File(temporaryFolder(), "song.mp3")
        try {
            runBlocking { Requests.download(server.base + "/away", to, headers = listOf(secret), sameServer = true) }
            fail("a download that is sent to another host is refused")
        } catch (_: IOException) {
        }
        assertEquals(emptyList<TestWeb.Sent>(), elsewhere())
        assertTrue(!to.exists())
    }

    @Test
    fun aRedirectOnTheSameServerIsFollowed() {
        val reply = runBlocking { Requests.data(server.base + "/moved", headers = listOf(secret), sameServer = true) }
        assertEquals(200, reply.status)
        assertEquals("on the same server", String(reply.body))
        assertEquals(server.base + "/here", reply.url)
        val to = File(temporaryFolder(), "song.mp3")
        assertEquals(200, runBlocking { Requests.download(server.base + "/moved", to, headers = listOf(secret), sameServer = true) })
        assertArrayEquals("on the same server".toByteArray(), to.readBytes())
    }

    @Test
    fun anyOtherRequestFollowsWhereItIsSent() {
        // A station's list, a podcast feed or the Cover Art Archive answer from wherever they point.
        val reply = runBlocking { Requests.data(server.base + "/away") }
        assertEquals(200, reply.status)
        assertEquals("collected", String(reply.body))
        assertEquals(1, elsewhere().size)
    }

    @Test
    fun aLoginStaysWithTheHostItIsFor() {
        // A private podcast's feed may send the app on. The password does not go along.
        val reply = runBlocking { Requests.data(server.base + "/away", headers = listOf("User-Agent" to "1Pod/0.1", secret)) }
        assertEquals("collected", String(reply.body))
        assertNull(elsewhere().single().header("Authorization"))
        assertEquals("1Pod/0.1", elsewhere().single().header("User-Agent"))
        val to = File(temporaryFolder(), "episode.mp3")
        assertEquals(200, runBlocking { Requests.download(server.base + "/away", to, headers = listOf(secret)) })
        assertTrue(elsewhere().all { it.header("Authorization") == null })
        runBlocking { Requests.start(server.base + "/away", listOf(secret), 10.0, count = 100) }
        assertEquals(3, elsewhere().size)
        assertTrue(elsewhere().all { it.header("Authorization") == null })
        // On the same host it is sent again.
        TestWeb.sent.clear()
        assertEquals(200, runBlocking { Requests.data(server.base + "/moved", headers = listOf(secret)) }.status)
        assertEquals(listOf(secret.second, secret.second), TestWeb.sent.map { it.header("Authorization") })
    }

    @Test
    fun onlyTheFirstOfAnAnswerIsReadToSeeWhatItIs() {
        val started = System.currentTimeMillis()
        val answer = runBlocking { Requests.start(server.base + "/live", emptyList(), 10.0, count = 1000) }
        assertTrue("a station goes on for ever", System.currentTimeMillis() - started < 5000)
        assertEquals(200, answer.status)
        assertArrayEquals(ByteArray(1000) { 7 }, answer.head)
        assertEquals("Relay FM", answer.header("icy-name"))
        assertNull("it does not say how long it is", answer.byteLength)
        assertEquals(18L, runBlocking { Requests.start(server.base + "/here", emptyList(), 10.0, count = 5) }.byteLength)
        assertEquals(404, runBlocking { Requests.start(server.base + "/none", emptyList(), 10.0, count = 5) }.status)
    }
}
