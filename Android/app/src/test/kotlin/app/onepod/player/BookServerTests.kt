package app.onepod.player

import app.onepod.core.ShelfAccount
import app.onepod.core.ShelfLink
import app.onepod.core.ShelfPlace
import app.onepod.core.ShelfProgress
import app.onepod.core.TrackID
import com.sun.net.httpserver.HttpExchange
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** BookServer against a stand-in Audiobookshelf over TLS, whose keys are spent when the test says so. */
class BookServerTests {
    private val main = TestMain()
    private val root = temporaryFolder()
    private val keychain = testKeychain()

    /** The key the server takes now: `key1`, then `key2` and so on, each given for the one before. */
    private val key = AtomicInteger(1)
    private val renewals = AtomicInteger()
    private val kept = CopyOnWriteArrayList<String>()

    @Volatile
    private var refuses = false

    /** Holds back the books of a library until it is opened. */
    @Volatile
    private var gate: CountDownLatch? = null
    private val server = StandIn { exchange -> answer(this, exchange) }

    private fun answer(stand: StandIn, exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
        fun json(text: String) = stand.reply(exchange, 200, text.toByteArray(), "application/json")
        when {
            path == "/login" -> return if (body.contains("\"s3cret\"")) json("""{"user":{"username":"${if (body.contains("\"ben\"")) "ben" else "ann"}","accessToken":"key${key.get()}","refreshToken":"next${key.get()}"}}""") else stand.reply(exchange, 401)
            path == "/auth/refresh" -> {
                renewals.incrementAndGet()
                Thread.sleep(150)
                if (refuses || exchange.requestHeaders.getFirst("x-refresh-token") != "next${key.get() - 1}") return stand.reply(exchange, 401)
                return json("""{"user":{"username":"ann","accessToken":"key${key.get()}","refreshToken":"next${key.get()}"}}""")
            }
            exchange.requestHeaders.getFirst("Authorization") != "Bearer key${key.get()}" -> return stand.reply(exchange, 401)
        }
        if (path == "/api/libraries/b1/items") gate?.await(10, TimeUnit.SECONDS)
        when (path) {
            "/api/libraries" -> json("""{"libraries":[{"id":"p1","name":"Shows","mediaType":"podcast"},{"id":"b1","name":"Books","mediaType":"book"}]}""")
            "/api/libraries/b1/items" -> json("""{"results":[{"id":"i1","mediaType":"book","media":{"metadata":{"title":"The Tide","authorName":"Ada Reef"},"coverPath":"/c.jpg","numAudioFiles":1}}],"total":1}""")
            "/api/items/i1" -> json("""{"id":"i1","mediaType":"book","media":{"metadata":{"title":"The Tide"},"audioFiles":[{"index":1,"ino":"71","metadata":{"filename":"01.mp3","size":10},"duration":100}]}}""")
            "/api/me/progress/i1" -> if (exchange.requestMethod == "PATCH") {
                kept += body
                stand.reply(exchange, 200)
            } else {
                json("""{"currentTime":12.5,"isFinished":false,"lastUpdate":1700000000000}""")
            }
            "/logout" -> stand.reply(exchange, 200)
            else -> stand.reply(exchange, 404, "Not Found".toByteArray(), "text/plain")
        }
    }

    @Before
    fun setUp() {
        TestWeb.install()
        TestWeb.reset()
        FakePicture.install()
    }

    @After
    fun tearDown() {
        main.close()
        server.close()
        TestWeb.reset()
    }

    private fun books() = BookServer(root, keychain, main.scope)

    private fun signedIn(): BookServer {
        val books = books()
        main.run { books.connect(server.base, "ann", "s3cret") }
        main.until(what = "the sign-in") { books.account != null && books.libraries != null && books.loading.isEmpty() }
        return books
    }

    @Test
    fun signingInKeepsTheKeysAndNotThePassword() {
        val books = books()
        main.run { books.connect("http://localhost:${server.port}", "ann", "s3cret") }
        assertEquals("The address has to start with https.", books.note)
        main.run { books.connect(server.base, " ", "s3cret") }
        assertEquals("Enter your name and password.", books.note)
        main.run { books.connect(server.base, "ann", "wrong") }
        assertTrue(books.signingIn)
        main.until(what = "the answer") { !books.signingIn }
        assertEquals("The name or the password is wrong.", books.note)
        assertNull(books.account)

        main.run { books.connect(server.base, "ann", "s3cret") }
        main.until(what = "the libraries") { books.libraries != null }
        assertEquals(ShelfAccount(server = server.base, user = "ann", token = "key1", refresh = "next1"), books.account)
        assertEquals(listOf("Books", "Shows"), books.libraries!!.map { it.title })
        assertFalse(String(keychain.load("app.1pod.player.audiobookshelf", "account")!!).contains("s3cret"))
        assertEquals("the app opened again is still signed in", books.account, books().account)
        assertTrue(TestWeb.sent.all { it.url.startsWith(server.base + "/") && it.header("User-Agent") == "1Pod" })
    }

    @Test
    fun aLibraryAndABookAreRead() {
        val books = signedIn()
        val library = books.libraries!![0]
        main.run { books.load(library) }
        main.until(what = "the books") { books.items[library.key] != null }
        val item = books.items[library.key]!!.single()
        assertEquals("The Tide", item.title)
        val place = ShelfPlace(ShelfPlace.Kind.book, id = item.id, title = item.title)
        main.run { books.load(place) }
        main.until(what = "the book") { books.details[item.id] != null }
        val file = books.details[item.id]!!.files.single()
        val request = main.run { books.fileRequest(file, of = item.id) }!!
        assertEquals(server.base + "/api/items/i1/file/71/download", request.address)
        assertTrue("Authorization" to "Bearer key1" in request.headers)
        assertFalse("the key is not in the address", request.address.contains("key1"))
        // A long book is still coming when the key is spent: its next file is asked for with the next key.
        key.set(2)
        assertTrue("Authorization" to "Bearer key2" in main.run { books.fileRequest(file, of = item.id) }!!.headers)

        val gone = ShelfPlace(ShelfPlace.Kind.books, id = "none", title = "None")
        main.run { books.load(gone) }
        main.until(what = "the failure") { books.loading.isEmpty() }
        assertTrue(gone.key in books.failed)
    }

    @Test
    fun aSpentKeyIsRenewedOnceForAllThatFindItSpent() {
        val books = signedIn()
        key.set(2)
        val library = books.libraries!![0]
        main.run {
            books.load(library)
            books.load(ShelfPlace(ShelfPlace.Kind.book, id = "i1", title = "The Tide"))
        }
        main.until(what = "both") { books.items[library.key] != null && books.details["i1"] != null }
        assertEquals(1, renewals.get())
        assertEquals("key2", books.account!!.token)
        assertEquals("next2", books().account!!.refresh)

        // One the server will not renew leaves the account as it is, and the place says it could not load.
        key.set(4)
        refuses = true
        main.run { books.load(library, force = true) }
        main.until(what = "the answer") { books.loading.isEmpty() }
        assertTrue(library.key in books.failed)
        assertEquals("key2", books.account!!.token)
        assertNotNull(books.items[library.key])
    }

    @Test
    fun aPlaceTakenOffTheFinishedOnesIsToldTwice() {
        val books = signedIn()
        val link = ShelfLink(book = "i1", tracks = listOf(TrackID.of("a")!!), seconds = listOf(100.0))
        val place = ShelfProgress(position = 25.0, finished = false, updatedMillis = 5)
        assertEquals(12.5, main.run { books.progress("i1") }!!.progress!!.position, 0.0)
        val none = main.run { books.progress("i2") }
        assertNotNull("asked, and not begun there", none)
        assertNull(none!!.progress)

        assertTrue(main.run { books.keep(place, link, there = null) })
        assertEquals(1, kept.size)
        assertEquals(25.0, Json.parseToJsonElement(kept[0]).jsonObject["currentTime"]!!.jsonPrimitive.content.toDouble(), 0.0)
        // The server lets go of the place that comes with taking a book off the finished ones.
        assertTrue(main.run { books.keep(place, link, there = ShelfProgress(position = 100.0, finished = true, updatedMillis = 1)) })
        assertEquals(3, kept.size)
        assertEquals(kept[1], kept[2])
        assertTrue(main.run { books.keep(place.copy(finished = true), link, there = ShelfProgress(position = 100.0, finished = true, updatedMillis = 1)) })
        assertEquals(4, kept.size)
        server.close()
        assertNull("could not be asked", main.run { books.progress("i1") })
        assertFalse(main.run { books.keep(place, link, there = null) })
    }

    @Test
    fun signingOutForgetsTheAccountAndPutsItsBooksAside() {
        val books = signedIn()
        val link = ShelfLink(book = "i1", tracks = listOf(TrackID.of("a")!!), seconds = listOf(100.0))
        main.run { books.link("tide", link) }
        assertEquals(mapOf("tide" to link), books().links)
        main.run { books.disconnect() }
        assertNull(books.account)
        assertNull(books.libraries)
        assertTrue(books.links.isEmpty())
        assertNull(books().account)
        assertTrue(books().links.isEmpty())
        val file = File(root, "shelf.json").readText()
        assertFalse("nothing on the phone says whose they are: $file", file.contains("ann") || file.contains("localhost") || file.contains(server.base))
        main.until(what = "the server being told") { server.requests.contains("POST /logout") }
        val told = TestWeb.sent.first { it.path == "/logout" }
        assertEquals("next1", told.header("x-refresh-token"))

        // Another account has none of them; the same one, signing in again, has them back.
        main.run { books.connect(server.base, "ben", "s3cret") }
        main.until(what = "Ben's sign-in") { books.account != null }
        assertTrue(books.links.isEmpty())
        main.run { books.disconnect() }
        assertEquals(mapOf("tide" to link), signedIn().links)
    }

    @Test
    fun anAnswerForAnAccountThatSignedOutIsNotShownToTheNext() {
        val books = signedIn()
        val library = books.libraries!![0]
        val held = CountDownLatch(1)
        gate = held
        main.run { books.load(library) }
        main.until(what = "the question") { server.requests.any { it.startsWith("GET /api/libraries/b1/items") } }
        main.run { books.disconnect() }
        gate = null
        main.run { books.connect(server.base, "ben", "s3cret") }
        main.until(what = "Ben's libraries") { books.libraries != null && books.loading.isEmpty() }
        held.countDown()
        Thread.sleep(500)
        assertEquals("ben", main.run { books.account!!.user })
        assertTrue("Ann's books are not Ben's", main.run { books.items.isEmpty() })
        main.run { books.load(library) }
        main.until(what = "his own") { books.items[library.key] != null }
    }
}
