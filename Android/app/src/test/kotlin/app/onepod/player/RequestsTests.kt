package app.onepod.player

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
}
