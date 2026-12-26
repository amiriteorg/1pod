package app.onepod.player

import app.onepod.core.CloudAccount
import app.onepod.core.CloudItem
import app.onepod.core.cloudListingBody
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * CloudLibrary against a stand-in Nextcloud over TLS: the one written here, or, when
 * ONEPOD_MOCK_NEXTCLOUD names it, the mock-nextcloud.py the iPhone work was checked with.
 */
class NextcloudTests {
    private val main = TestMain()
    private val root = temporaryFolder()
    private val files = File(root, "files/tester")
    private lateinit var server: CloudStandIn
    private val cache = temporaryFolder()
    private val keychain = testKeychain()
    private val opened = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        TestWeb.install()
        TestWeb.reset()
        FakePicture.install()
        File(files, "Album/CD2").mkdirs()
        File(files, "Album/01 First.mp3").writeBytes(ByteArray(40_000) { (it % 251).toByte() })
        File(files, "Album/02 Second.mp3").writeBytes(ByteArray(1000) { 2 })
        File(files, "Album/cover.jpg").writeBytes(FakePicture.bytes("folder", 2000))
        File(files, "Album/notes.txt").writeText("not a song")
        File(files, "Album/CD2/01 Third.flac").writeBytes(ByteArray(500) { 3 })
        File(files, "Loose.mp3").writeBytes(ByteArray(300) { 4 })
        server = System.getenv("ONEPOD_MOCK_NEXTCLOUD")?.takeIf { File(it).isFile }?.let { PythonNextcloud(File(it), root) } ?: KotlinNextcloud(root)
        println("Nextcloud stand-in: ${server::class.simpleName} at ${server.base}")
    }

    @After
    fun tearDown() {
        main.close()
        server.close()
        TestWeb.reset()
    }

    private fun library(): CloudLibrary = CloudLibrary(cache, CloudKeychain(keychain), { opened += it }, main.scope)

    private fun signedIn(): CloudLibrary {
        CloudKeychain(keychain).save(CloudAccount(server = server.base, user = "tester", appPassword = "app-pass"))
        return library()
    }

    private val authorization = "Basic " + Base64.getEncoder().encodeToString("tester:app-pass".toByteArray())

    @Test
    fun signingInHappensInTheBrowserAndKeepsAnAppPassword() {
        val cloud = library()
        assertNull(cloud.account)
        main.run { cloud.connect("localhost:${server.port}") }
        assertTrue(cloud.signingIn)
        main.until(what = "the browser") { opened.isNotEmpty() }
        assertEquals(listOf(server.base + "/login/v2/flow/abc"), opened)
        assertEquals("Finish signing in in your browser, then come back here.", main.run { cloud.note })
        main.until(what = "the sign-in") { cloud.account != null }
        assertEquals(CloudAccount(server = server.base, user = "tester", appPassword = "app-pass"), cloud.account?.copy(userID = null))
        // The account's id is asked for once, of the same server. The Python stand-in has no answer for it.
        if (server is KotlinNextcloud) assertEquals("tester", cloud.account?.userID)
        assertEquals("kept in the keychain", cloud.account, CloudKeychain(keychain).load())
        assertEquals("localhost", cloud.host)
        main.until(what = "the top folder") { cloud.listings[""] != null && !cloud.signingIn }
        assertEquals(listOf("Album", "Loose.mp3"), cloud.listings[""]!!.map { it.path })
        assertEquals("", cloud.note)

        val start = TestWeb.sent.first()
        assertEquals("POST", start.method)
        assertEquals(server.base + "/index.php/login/v2", start.url)
        assertEquals("1Pod (Android)", start.header("User-Agent"))
        if (server is KotlinNextcloud) {
            val asked = TestWeb.sent.single { it.url.contains("/ocs/") }
            assertEquals("GET", asked.method)
            assertEquals(server.base + "/ocs/v1.php/cloud/user?format=json", asked.url)
            assertEquals("true", asked.header("OCS-APIRequest"))
            assertEquals(authorization, asked.header("Authorization"))
        }
        val polls = TestWeb.sent.filter { it.url.endsWith("/login/v2/poll") }
        assertTrue(polls.isNotEmpty())
        for (poll in polls) {
            assertEquals("POST", poll.method)
            assertEquals("token=tok", String(poll.body!!))
            assertEquals("application/x-www-form-urlencoded", poll.header("Content-Type"))
        }
        val listing = TestWeb.sent.last()
        assertEquals("PROPFIND", listing.method)
        assertEquals(server.base + "/remote.php/dav/files/tester", listing.url)
        assertEquals("1", listing.header("Depth"))
        assertEquals(authorization, listing.header("Authorization"))
        assertArrayEquals(cloudListingBody, listing.body)
        everyRequestWentToTheServerAlone()
    }

    @Test
    fun signingInWithAnEmailAddressListsTheAccountsOwnFolder() {
        val email = KotlinNextcloud(root, loginName = "tester@example.org")
        try {
            val cloud = library()
            main.run { cloud.connect("localhost:${email.port}") }
            main.until(what = "the sign-in") { cloud.account != null }
            assertEquals("tester@example.org", cloud.account?.user)
            assertEquals("tester", cloud.account?.userID)
            main.until(what = "the top folder") { cloud.listings[""] != null || "" in cloud.failed }
            assertEquals(listOf("Album", "Loose.mp3"), cloud.listings[""]?.map { it.path })
            assertTrue(email.requests.contains("PROPFIND /remote.php/dav/files/tester"))
            assertFalse(email.requests.any { it.contains("tester@example.org") })
            val song = CloudItem(path = "Loose.mp3", isFolder = false)
            assertArrayEquals(File(files, "Loose.mp3").readBytes(), main.run { cloud.file(song) }.readBytes())
            val signedInAs = "Basic " + Base64.getEncoder().encodeToString("tester@example.org:app-pass".toByteArray())
            assertTrue(TestWeb.sent.filter { it.url.startsWith(email.base) && it.url.contains("/remote.php/") }.all { it.header("Authorization") == signedInAs })
        } finally {
            email.close()
        }
    }

    @Test
    fun anAccountKeptFromBeforeAsksForItsIDOnce() {
        val email = KotlinNextcloud(root, loginName = "tester@example.org")
        try {
            // Kept by a version that did not ask: the name signed in with is all there is.
            CloudKeychain(keychain).save(CloudAccount(server = email.base, user = "tester@example.org", appPassword = "app-pass"))
            val cloud = library()
            assertNull(cloud.account?.userID)
            main.run { cloud.list("") }
            main.until(what = "the top folder") { cloud.listings[""] != null || "" in cloud.failed }
            assertEquals(listOf("Album", "Loose.mp3"), cloud.listings[""]?.map { it.path })
            assertEquals("tester", cloud.account?.userID)
            assertEquals("kept from then on", "tester", CloudKeychain(keychain).load()?.userID)
            main.run { cloud.list("Album") }
            main.until(what = "the album") { cloud.listings["Album"] != null }
            assertEquals(1, email.requests.count { it.startsWith("GET /ocs/") })

            // A server that does not say keeps the name signed in with, and is asked once while the app is open.
            CloudKeychain(keychain).save(CloudAccount(server = email.base, user = "tester@example.org", appPassword = "app-pass"))
            email.answersWho = false
            val older = library()
            main.run { older.list("") }
            main.until(what = "the top folder") { older.listings[""] != null || "" in older.failed }
            main.run { older.list("Album") }
            main.until(what = "the album") { older.listings["Album"] != null || "Album" in older.failed }
            assertNull(older.account?.userID)
            assertEquals(2, email.requests.count { it.startsWith("GET /ocs/") })
        } finally {
            email.close()
        }
    }

    @Test
    fun aPlainAddressIsRefused() {
        val cloud = library()
        main.run { cloud.connect("http://cloud.example.org") }
        assertEquals("The address has to start with https.", cloud.note)
        main.run { cloud.connect("   ") }
        assertEquals("That does not look like a server address.", cloud.note)
        assertFalse(cloud.signingIn)
        assertTrue(TestWeb.sent.isEmpty())
    }

    @Test
    fun foldersAreListedAndFilesFetchedOnce() {
        val cloud = signedIn()
        main.run { cloud.list("Album") }
        main.until(what = "the listing") { cloud.listings["Album"] != null }
        val items = cloud.listings["Album"]!!
        assertEquals(listOf("Album/CD2", "Album/01 First.mp3", "Album/02 Second.mp3"), items.map { it.path })
        assertTrue(items[0].isFolder)
        assertEquals(40_000L, items[1].byteLength)

        // Asked for twice while it is on its way, it is fetched once.
        val first = items[1]
        assertFalse(cloud.isLocal(first))
        val fetched = main.run { listOf(async { cloud.file(first) }, async { cloud.file(first) }).awaitAll() }
        assertEquals(fetched[0], fetched[1])
        assertEquals(cloud.local(first), fetched[0])
        assertTrue(fetched[0].name.matches(Regex("[0-9a-f]+-[0-9a-f]+\\.mp3")))
        assertArrayEquals(File(files, "Album/01 First.mp3").readBytes(), fetched[0].readBytes())
        assertEquals(1, server.requests.count { it == "GET /remote.php/dav/files/tester/Album/01 First.mp3" })
        assertTrue(cloud.isLocal(first))
        // On the phone already, it is not fetched again.
        main.run { cloud.file(first) }
        assertEquals(1, server.requests.count { it.startsWith("GET ") && it.endsWith("01 First.mp3") })
        cloud.forget(first)
        assertFalse(cloud.isLocal(first))

        // A file that is not there is an error, and leaves nothing behind.
        val missing = CloudItem(path = "Album/03 Gone.mp3", isFolder = false)
        assertNotNull(runCatching { main.run { cloud.file(missing) } }.exceptionOrNull())
        assertFalse(cloud.isLocal(missing))
        assertTrue(TestWeb.sent.filter { it.method == "GET" }.all { it.header("Authorization") == authorization })
        everyRequestWentToTheServerAlone()
    }

    @Test
    fun everythingUnderAFolderIsFound() {
        val cloud = signedIn()
        val found = main.run { cloud.everything("") }
        assertEquals(listOf("Loose.mp3", "Album/01 First.mp3", "Album/02 Second.mp3", "Album/CD2/01 Third.flac"), found.files.map { it.path })
        assertEquals(0, found.missed)
        assertFalse(found.more)
        assertEquals(2, main.run { cloud.everything("", limit = 2) }.files.size)
        assertNotNull(cloud.listings["Album/CD2"])
    }

    @Test
    fun whatWasLeftOutOfAFolderIsCounted() {
        val stand = server as? KotlinNextcloud ?: return
        val cloud = signedIn()
        assertTrue("three of four", main.run { cloud.everything("", limit = 3) }.more)
        stand.refuses = "/CD2"
        val found = main.run { cloud.everything("") }
        assertEquals(3, found.files.size)
        assertEquals(1, found.missed)
        assertFalse(found.more)
        stand.refuses = "/Album"
        val none = main.run { cloud.everything("Album") }
        assertTrue(none.files.isEmpty())
        assertEquals("out of reach, not empty", 1, none.missed)
    }

    @Test
    fun aFolderOpenedLaterIsReadAgain() {
        val cloud = signedIn()
        var time = 1_000_000L
        cloud.now = { time }
        main.run { cloud.list("Album", fresh = true) }
        main.until(what = "the listing") { cloud.listings["Album"] != null }
        File(files, "Album/03 New.mp3").writeBytes(ByteArray(700) { 5 })
        time += 60_000
        main.run { cloud.list("Album", fresh = true) }
        time += 400_000
        main.run { cloud.list("Album") }
        assertTrue(cloud.loading.isEmpty())
        main.run { cloud.list("Album", fresh = true) }
        assertEquals("the old rows are shown until the new ones come", 3, cloud.listings["Album"]!!.size)
        main.until(what = "the new song") { cloud.listings["Album"]!!.size == 4 }

        // Out of reach, it keeps the rows it has.
        val stand = server as? KotlinNextcloud ?: return
        time += 400_000
        stand.refuses = "/Album"
        main.run { cloud.list("Album", fresh = true) }
        main.until(what = "the answer") { cloud.loading.isEmpty() }
        assertEquals(4, cloud.listings["Album"]!!.size)
        assertFalse("Album" in cloud.failed)
    }

    @Test
    fun aFileReplacedOnTheServerIsFetchedAgain() {
        val cloud = signedIn()
        val before = main.run { cloud.everything("") }.files.first { it.name == "Loose.mp3" }
        val kept = main.run { cloud.file(before) }
        File(files, "Loose.mp3").writeBytes(ByteArray(900) { 9 })
        val after = main.run { cloud.everything("") }.files.first { it.name == "Loose.mp3" }
        assertFalse(cloud.isLocal(after))
        assertArrayEquals(File(files, "Loose.mp3").readBytes(), main.run { cloud.file(after) }.readBytes())
        assertFalse("the copy from before is let go", kept.exists())
        assertTrue(cloud.isLocal(after))
    }

    @Test
    fun aFolderCoverIsFetchedOnceAndKept() {
        val cloud = signedIn()
        val song = CloudItem(path = "Album/01 First.mp3", isFolder = false)
        val disc = CloudItem(path = "Album/CD2/01 Third.flac", isFolder = false)
        assertNull(main.run { cloud.knownFolderCover(song) })
        val art = main.run { cloud.folderCover(song, "") }
        assertEquals("folder", FakePicture.label(art!!.bytes))
        assertEquals(1, server.requests.count { it == "GET /remote.php/dav/files/tester/Album/cover.jpg" })
        // Asked again, the server is not.
        val before = server.requests.size
        assertEquals(art, main.run { cloud.folderCover(song, "") })
        assertEquals(art, main.run { cloud.knownFolderCover(song) })
        assertEquals(before, server.requests.size)
        // One disc of the album shows the album's cover.
        assertEquals(art, main.run { cloud.folderCover(disc, "") })
        assertEquals("never above the folder being added", null, main.run { cloud.folderCover(disc, "Album/CD2") })

        // The app opened again: the cover kept on the phone is shown at once, and it is not fetched
        // again while it is the same picture.
        val again = library()
        assertEquals(art, main.run { again.knownFolderCover(song) })
        val requests = server.requests.size
        assertEquals(art, main.run { again.folderCover(song, "") })
        assertTrue(server.requests.drop(requests).none { it.startsWith("GET ") })

        // A new picture on the server is fetched.
        val cover = File(files, "Album/cover.jpg")
        cover.writeBytes(FakePicture.bytes("newer", 3000))
        cover.setLastModified(System.currentTimeMillis() + 60_000)
        val third = library()
        assertEquals("newer", FakePicture.label(main.run { third.folderCover(song, "") }!!.bytes))

        // Gone from the server, it is not shown any more.
        cover.delete()
        val fourth = library()
        assertNull(main.run { fourth.folderCover(song, "") })
        assertNull(main.run { library().knownFolderCover(song) })
        everyRequestWentToTheServerAlone()
    }

    @Test
    fun signingOutForgetsEverything() {
        val cloud = signedIn()
        val song = CloudItem(path = "Album/01 First.mp3", isFolder = false)
        main.run {
            cloud.file(song)
            cloud.folderCover(song, "")
        }
        assertTrue(cloud.isLocal(song))
        main.run { cloud.disconnect() }
        assertNull(cloud.account)
        assertNull(CloudKeychain(keychain).load())
        assertFalse(cloud.isLocal(song))
        assertTrue(cloud.listings.isEmpty())
        assertNull("kept covers go too", main.run { library().knownFolderCover(song) })
        assertTrue(File(cache, "1Pod-nextcloud").listFiles()!!.isEmpty())
    }

    @Test
    fun whatArrivesAfterSigningOutIsLetGo() {
        val standIn = server as? KotlinNextcloud ?: return
        val cloud = signedIn()
        val song = CloudItem(path = "Album/01 First.mp3", isFolder = false)
        main.run { cloud.list("") }
        main.until(what = "the top folder") { cloud.listings[""] != null }
        // A listing and a file on their way when the listener signs out.
        val held = java.util.concurrent.CountDownLatch(1)
        standIn.hold = held
        main.run { cloud.list("Album") }
        val fetched = main.run { main.scope.async { runCatching { cloud.file(song) } } }
        main.until(what = "both asked") { standIn.waiting.get() == 2 }
        main.run { cloud.disconnect() }
        held.countDown()
        main.until(what = "the fetch to end") { fetched.isCompleted }
        Thread.sleep(300)
        assertNull("the listing that came late is not shown", main.run { cloud.listings["Album"] })
        assertTrue(main.run { cloud.loading.isEmpty() })
        assertTrue(fetched.getCompleted().isFailure)
        val left = File(cache, "1Pod-nextcloud").walkTopDown().filter { it.isFile }.toList()
        assertTrue("nothing written for the old account: $left", left.isEmpty())
        // Signed in again as the same account, the file is not taken as fetched already.
        CloudKeychain(keychain).save(CloudAccount(server = server.base, user = "tester", appPassword = "app-pass", userID = "tester"))
        assertFalse(library().isLocal(song))
    }

    @Test
    fun aFileOnItsWayIsKnownToBeFetched() {
        val standIn = server as? KotlinNextcloud ?: return
        val cloud = signedIn()
        val song = CloudItem(path = "Album/02 Second.mp3", isFolder = false)
        val held = java.util.concurrent.CountDownLatch(1)
        standIn.hold = held
        val fetched = main.run { main.scope.async { cloud.file(song) } }
        main.until(what = "the file to be asked for") { standIn.waiting.get() == 1 }
        assertTrue(main.run { cloud.isFetching(song) })
        assertFalse(main.run { cloud.isLocal(song) })
        held.countDown()
        main.until(what = "the file") { fetched.isCompleted }
        assertFalse(main.run { cloud.isFetching(song) })
        assertTrue(main.run { cloud.isLocal(song) })
    }

    @Test
    fun aFileFetchedForOneAccountIsNotAnothers() {
        val cloud = signedIn()
        val song = CloudItem(path = "Album/01 First.mp3", isFolder = false)
        main.run { cloud.file(song) }
        assertTrue(cloud.isLocal(song))
        // Another account on the same server, with the same path, without signing out in between.
        CloudKeychain(keychain).save(CloudAccount(server = server.base, user = "someone", appPassword = "other-pass"))
        val other = library()
        assertFalse(other.isLocal(song))
        assertTrue(other.local(song) != cloud.local(song))
        // The same account, opened again, still has it.
        CloudKeychain(keychain).save(CloudAccount(server = server.base, user = "tester", appPassword = "app-pass", userID = "tester"))
        assertTrue(library().isLocal(song))
    }

    @Test
    fun cancellingTheSignInStopsAsking() {
        val cloud = library()
        main.run { cloud.connect("localhost:${server.port}") }
        main.until(what = "the browser") { opened.isNotEmpty() }
        main.run { cloud.cancelSignIn() }
        assertFalse(cloud.signingIn)
        assertEquals("", cloud.note)
        val asked = TestWeb.sent.size
        Thread.sleep(2600)
        assertEquals(asked, TestWeb.sent.size)
        assertNull(cloud.account)
    }

    private fun everyRequestWentToTheServerAlone() {
        for (sent in TestWeb.sent) {
            assertTrue(sent.url, sent.url.startsWith(server.base + "/"))
            assertFalse("no cache", sent.useCaches)
            assertEquals("1Pod (Android)", sent.header("User-Agent"))
        }
    }
}

/** A stand-in Nextcloud: login flow v2, and WebDAV listings and files of `root/files`. */
interface CloudStandIn : AutoCloseable {
    val port: Int
    val base: String get() = "https://localhost:$port"

    /** "METHOD /path" for each request, the path decoded, without its query. */
    val requests: List<String>
}

/** The stand-in written here, which also checks what the app sends. */
class KotlinNextcloud(private val root: File, private val loginName: String = "tester") : CloudStandIn {
    private val polls = AtomicInteger()
    private val dav = "/remote.php/dav/files/"
    private val password = "Basic " + Base64.getEncoder().encodeToString("$loginName:app-pass".toByteArray())

    /** Whether it says who is signed in. A server that does not answers 404. */
    @Volatile var answersWho = true

    /** When set, listings of the album and files wait for it before they are answered. */
    @Volatile var hold: java.util.concurrent.CountDownLatch? = null

    /** When set, listings of folders whose path ends in it fail. */
    @Volatile var refuses: String? = null

    /** How many requests are waiting for [hold]. */
    val waiting = AtomicInteger()
    private val server = StandIn { exchange ->
        val path = exchange.requestURI.path
        val body = exchange.requestBody.readBytes()
        val json = "application/json"
        when {
            exchange.requestMethod == "POST" && path == "/index.php/login/v2" -> reply(
                exchange,
                200,
                """{"poll":{"token":"tok","endpoint":"$base/index.php/login/v2/poll"},"login":"$base/login/v2/flow/abc"}""".toByteArray(),
                json,
            )
            exchange.requestMethod == "POST" && path == "/index.php/login/v2/poll" -> {
                // Not signed in yet the first time it is asked.
                if (String(body) != "token=tok" || polls.incrementAndGet() < 2) {
                    reply(exchange, 404, """[]""".toByteArray(), json)
                } else {
                    reply(exchange, 200, """{"server":"$base","loginName":"$loginName","appPassword":"app-pass"}""".toByteArray(), json)
                }
            }
            exchange.requestMethod == "GET" && path == "/ocs/v1.php/cloud/user" -> when {
                !answersWho -> reply(exchange, 404)
                exchange.requestHeaders.getFirst("Authorization") != password -> reply(exchange, 401)
                exchange.requestHeaders.getFirst("OCS-APIRequest") != "true" || exchange.requestURI.rawQuery != "format=json" -> reply(exchange, 400)
                else -> reply(
                    exchange,
                    200,
                    """{"ocs":{"meta":{"status":"ok","statuscode":100,"message":"OK"},"data":{"id":"tester","display-name":"Tester","email":"tester@example.org"}}}""".toByteArray(),
                    json,
                )
            }
            path.startsWith(dav) -> {
                if (exchange.requestHeaders.getFirst("Authorization") != password) return@StandIn reply(exchange, 401)
                val file = File(root, "files/" + path.removePrefix(dav)).canonicalFile
                if (!file.path.startsWith(File(root, "files").canonicalPath) || !file.exists()) return@StandIn reply(exchange, 404)
                hold?.takeIf { path.contains("/Album") }?.let { latch ->
                    waiting.incrementAndGet()
                    latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                }
                when (exchange.requestMethod) {
                    "PROPFIND" -> {
                        if (refuses?.let { path.endsWith(it) } == true) return@StandIn reply(exchange, 503)
                        if (exchange.requestHeaders.getFirst("Depth") != "1") return@StandIn reply(exchange, 400)
                        reply(exchange, 207, multistatus(file).toByteArray(), "application/xml; charset=utf-8")
                    }
                    "GET" -> if (file.isFile) reply(exchange, 200, file.readBytes(), "application/octet-stream") else reply(exchange, 405)
                    else -> reply(exchange, 405)
                }
            }
            else -> reply(exchange, 404)
        }
    }

    override val port: Int get() = server.port
    override val requests: List<String> get() = server.requests.map { it.substringBefore('?') }

    private fun multistatus(file: File): String {
        val dates = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
        val entries = listOf(file) + (if (file.isDirectory) file.listFiles()!!.sortedBy { it.name } else emptyList())
        val base = File(root, "files").canonicalFile
        return "<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\">" + entries.joinToString("") { entry ->
            val relative = entry.relativeTo(base).path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            val href = dav + relative + if (entry.isDirectory) "/" else ""
            val kind = if (entry.isDirectory) "<d:collection/>" else ""
            val length = if (entry.isDirectory) "" else "<d:getcontentlength>${entry.length()}</d:getcontentlength>"
            "<d:response><d:href>$href</d:href><d:propstat><d:prop><d:resourcetype>$kind</d:resourcetype>$length" +
                "<d:getlastmodified>${dates.format(Date(entry.lastModified()))}</d:getlastmodified></d:prop>" +
                "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        } + "</d:multistatus>"
    }

    override fun close() = server.close()
}

/** mock-nextcloud.py, run as it is, with the tests' certificate. */
class PythonNextcloud(script: File, root: File) : CloudStandIn {
    override val port: Int = ServerSocket(0).use { it.localPort }
    private val log = CopyOnWriteArrayList<String>()
    private val process = ProcessBuilder("python3", "-I", script.path, port.toString(), root.path, TestTLS.certificatePEM.path, TestTLS.keyPEM.path)
        .redirectOutput(File("/dev/null"))
        .start()

    init {
        Thread {
            process.errorStream.bufferedReader().forEachLine { log += it }
        }.apply { isDaemon = true }.start()
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            val up = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 200) } }.isSuccess
            if (up) break
            check(System.currentTimeMillis() < deadline && process.isAlive) { "mock-nextcloud.py did not start: $log" }
            Thread.sleep(50)
        }
    }

    // "1733300000.123 GET /remote.php/dav/files/tester/Album 207"
    override val requests: List<String>
        get() = log.mapNotNull { line ->
            val parts = line.split(' ')
            // The mock writes the path decoded already, and it can hold spaces.
            if (parts.size < 4 || parts[0].toDoubleOrNull() == null) null else parts[1] + " " + parts.subList(2, parts.size - 1).joinToString(" ")
        }

    override fun close() {
        process.destroy()
    }
}
