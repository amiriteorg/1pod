package app.onepod.player

import app.onepod.core.ServerKind
import app.onepod.core.ServerPlace
import app.onepod.core.ServerSong
import com.sun.net.httpserver.HttpExchange
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** MusicServer against a stand-in Subsonic server over TLS, which checks the token as Navidrome does. */
class MusicServerTests {
    private val main = TestMain()
    private val cache = temporaryFolder()
    private val keychain = testKeychain()
    private val coversNow = AtomicInteger()
    private val coversMost = AtomicInteger()
    private val slowCover = java.util.concurrent.CountDownLatch(1)
    private val slowAsked = java.util.concurrent.atomic.AtomicBoolean()
    /** The songs on every album, and how many albums the server gives before its connection breaks. */
    @Volatile private var songTitles = listOf("One", "Two", "Three")
    @Volatile private var breaksAt = Int.MAX_VALUE
    private val slowPing = java.util.concurrent.CountDownLatch(1)
    private val server = StandIn { exchange -> subsonic(this, exchange) }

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

    /** The pages opened in the browser. */
    private val opened = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun music(): MusicServer = MusicServer(cache, ServerKeychain(keychain), main.scope) { opened += it }

    private fun signedIn(): MusicServer {
        val music = music()
        main.run { music.connect(server.base, "ann", "s3cret+pass") }
        main.until(what = "the sign-in") { music.account != null }
        return music
    }

    @Test
    fun signingInKeepsTheKeyAndNotThePassword() {
        val music = music()
        val changes = AtomicInteger()
        music.onAccountChange = { changes.incrementAndGet() }
        main.run { music.connect("localhost:${server.port}", "ann", "wrong") }
        assertEquals("Contacting localhost…", music.note)
        assertTrue(music.signingIn)
        main.until(what = "the answer") { !music.signingIn }
        assertEquals("The name or the password is wrong.", music.note)
        assertNull(music.account)

        main.run { music.connect(server.base + "/elsewhere", "ann", "s3cret+pass") }
        main.until(what = "the answer") { !music.signingIn }
        assertEquals("That address answered, but it is not a Jellyfin, Navidrome or Subsonic server.", music.note)

        main.run { music.connect("http://localhost:${server.port}", "ann", "s3cret+pass") }
        assertEquals("The address has to start with https.", music.note)
        main.run { music.connect(server.base, "  ", "s3cret+pass") }
        main.until(what = "the answer") { !music.signingIn }
        assertEquals("Enter your name and password.", music.note)

        main.run { music.connect(server.base, "ann", "s3cret+pass") }
        main.until(what = "the sign-in") { music.account != null }
        assertEquals("", music.note)
        assertEquals(1, changes.get())
        assertEquals("localhost", music.host)
        val kept = ServerKeychain(keychain).load()!!
        assertEquals(music.account, kept)
        assertEquals(md5("s3cret+pass" + kept.salt), kept.token)
        assertTrue(kept.salt.matches(Regex("[a-z0-9]{16}")))
        // The app opened again is still signed in.
        assertEquals(kept, music().account)
        everyRequestWasPlain()
    }

    @Test
    fun placesAreListedAPageAtATime() {
        val music = signedIn()
        assertEquals(MusicServer.rootEntries, music.entries(ServerPlace.root))
        val albums = ServerPlace(ServerPlace.Kind.albums, id = "alphabeticalByName", title = "Albums")
        main.run { music.list(albums) }
        main.until(what = "the albums") { music.entries(albums) != null }
        val entries = music.entries(albums)!!
        assertEquals(520, entries.size)
        val first = entries[0] as ServerEntry.Place
        assertEquals(ServerPlace(ServerPlace.Kind.album, id = "al-0", title = "Album 0"), first.place)
        assertEquals("Artist 0", first.hint)
        assertEquals("cv-0", first.cover)
        val pages = server.requests.filter { it.contains("/rest/getAlbumList2.view") }
        assertEquals(2, pages.size)
        assertTrue(pages[0].contains("offset=0") && pages[1].contains("offset=500") && pages[1].contains("size=500"))

        val album = first.place
        main.run { music.list(album) }
        main.until(what = "the songs") { music.entries(album) != null }
        assertEquals(listOf("One", "Two", "Three"), music.songs(album).map { it.title })
        assertTrue(music.stations(album).isEmpty())

        val radio = ServerPlace(ServerPlace.Kind.radio, title = "Radio")
        main.run { music.list(radio) }
        main.until(what = "the stations") { music.entries(radio) != null }
        assertEquals(listOf("Relay FM"), music.stations(radio).map { it.name })

        // A place the server cannot open says why.
        val gone = ServerPlace(ServerPlace.Kind.playlist, id = "gone", title = "Gone")
        main.run { music.list(gone) }
        main.until(what = "the failure") { music.failed[gone.key] != null }
        assertEquals("The server did not find that.", music.failed[gone.key])
        everyRequestWasPlain()
    }

    @Test
    fun aPlaceOpenedLaterIsReadAgain() {
        val music = signedIn()
        var time = 1_000_000L
        music.now = { time }
        val album = ServerPlace(ServerPlace.Kind.album, id = "al-1", title = "Album 1")
        fun asked() = server.requests.count { it.contains("/rest/getAlbum.view") }
        fun titles() = music.songs(album).map { it.title }
        main.run { music.list(album, fresh = true) }
        main.until(what = "the songs") { music.entries(album) != null }
        songTitles = listOf("One", "Two", "Three", "Four")
        time += 60_000
        main.run { music.list(album, fresh = true) }
        time += 400_000
        // Going back to it leaves it as it was.
        main.run { music.list(album) }
        assertTrue(music.loading.isEmpty())
        assertEquals(1, asked())

        main.run { music.list(album, fresh = true) }
        assertEquals("the old rows are shown until the new ones come", listOf("One", "Two", "Three"), titles())
        main.until(what = "the new rows") { titles().size == 4 }
        assertEquals(2, asked())

        // Out of reach, it keeps the rows it has.
        time += 400_000
        songTitles = emptyList()
        breaksAt = 0
        main.run { music.list(album, fresh = true) }
        main.until(what = "the answer") { music.loading.isEmpty() }
        assertTrue("asked, and perhaps once more by Java itself when the connection broke", asked() >= 3)
        assertEquals(4, titles().size)
        assertNull(music.failed[album.key])
    }

    @Test
    fun randomAlbumsAreOthersEveryTime() {
        val music = signedIn()
        val random = ServerPlace(ServerPlace.Kind.albums, id = "random", title = "Random Albums")
        main.run { music.list(random, fresh = true) }
        main.until(what = "the albums") { music.entries(random) != null }
        main.run { music.list(random, fresh = true) }
        assertNull("not the ones from before", music.entries(random))
        main.until(what = "the albums") { music.entries(random) != null }
    }

    @Test
    fun aListCutShortSaysSo() {
        val music = signedIn()
        val albums = ServerPlace(ServerPlace.Kind.albums, id = "alphabeticalByName", title = "Albums")
        breaksAt = 500
        main.run { music.list(albums) }
        main.until(what = "the albums") { music.entries(albums) != null && music.loading.isEmpty() }
        assertEquals(500, music.entries(albums)!!.size)
        assertEquals("Could not load the rest.", music.failed[albums.key])
        breaksAt = Int.MAX_VALUE
        main.run { music.list(albums, force = true) }
        main.until(what = "all of them") { music.entries(albums)!!.size == 520 && music.loading.isEmpty() }
        assertNull(music.failed[albums.key])
    }

    @Test
    fun anotherAddressTriedAtOnceIsStillBeingAsked() {
        val music = music()
        main.run { music.connect(server.base + "/slow", "ann", "s3cret+pass") }
        main.until(what = "the first request") { server.requests.any { it.startsWith("/slow") || it.contains("/slow/") } }
        main.run { music.connect(server.base + "/slow", "ann", "other") }
        main.run { }
        Thread.sleep(200)
        assertTrue("the second attempt is still on its way", main.run { music.signingIn })
        slowPing.countDown()
        main.until(what = "the answer") { !music.signingIn }
    }

    @Test
    fun aSearchAsksOnceTheTypingStops() {
        val music = signedIn()
        main.run { music.query = "n" }
        assertFalse("one letter is too little to ask for", music.searching)
        main.run { "ight".forEach { music.query += it } }
        assertTrue(music.searching)
        main.until(what = "the finds") { !music.searching }
        assertEquals(listOf("Artist", "Album"), music.results.filterIsInstance<ServerEntry.Place>().map { it.hint })
        assertEquals(ServerPlace(ServerPlace.Kind.album, id = "al-1", title = "Night Bus"), (music.results[1] as ServerEntry.Place).place)
        assertEquals("Nightfall", (music.results[2] as ServerEntry.Song).song.title)
        assertEquals("", music.searchNote)
        val asked = server.requests.filter { it.contains("/rest/search3.view") }
        assertEquals("not a request for every letter", 1, asked.size)
        assertTrue(asked[0], asked[0].contains("query=night") && asked[0].contains("songCount=40"))

        main.run { music.query = "zzz" }
        main.until(what = "the answer") { !music.searching }
        assertTrue(music.results.isEmpty())
        assertEquals("Nothing on the server matches.", music.searchNote)
        main.run { music.query = "broken" }
        main.until(what = "the answer") { !music.searching }
        assertEquals("The search is out of order", music.searchNote)

        // Signing out forgets what was looked for, and stops asking.
        main.run {
            music.query = "night"
            music.disconnect()
        }
        assertEquals("", music.query)
        assertFalse(music.searching)
        Thread.sleep(900)
        assertEquals(3, server.requests.count { it.contains("/rest/search3.view") })
        everyRequestWasPlain()
    }

    @Test
    fun coversComeAFewAtATimeAndAreKept() {
        val music = signedIn()
        val ids = (0 until 10).map { "cv-$it" }
        assertEquals(CoverState.None, main.run { music.cover(null) })
        val asked = main.run { ids.map { music.cover(it) } }
        assertTrue(asked.all { it == CoverState.Pending })
        main.until(what = "every cover") { ids.all { music.cover(it) is CoverState.Ready } }
        assertTrue("several at once, but at most four, not ${coversMost.get()}", coversMost.get() in 2..4)
        assertEquals(10, server.requests.count { it.contains("/rest/getCoverArt.view") && it.contains("size=600") })
        val image = main.run { music.cover("cv-3").image as FakeImage }
        assertEquals("cover cv-3", FakePicture.label(image.bytes))
        assertEquals(10, File(cache, "1Pod-server/covers").listFiles()!!.size)

        // The app opened again reads them back from the phone.
        val again = music()
        val before = server.requests.size
        main.run { again.cover("cv-3") }
        main.until(what = "the kept cover") { again.cover("cv-3") is CoverState.Ready }
        assertEquals(before, server.requests.size)

        // One the server does not have is not asked for again at once.
        main.run { music.cover("missing") }
        main.until(what = "the miss") { music.cover("missing") == CoverState.None }
        assertEquals(1, server.requests.count { it.contains("id=missing") })
        everyRequestWasPlain()
    }

    @Test
    fun songsStreamDownloadAndAreReported() {
        val music = signedIn()
        val song = ServerSong(
            id = "so-1", title = "One", artist = "A", album = "B", albumArtist = "", track = 1, disc = 1,
            seconds = 10, suffix = "fl/ac", byteLength = 4000, cover = "cv-1",
        )
        val stream = music.streamURL(song)!!
        assertTrue(stream.startsWith(server.base + "/rest/stream.view?"))
        assertTrue(stream.contains("id=so-1") && stream.contains("format=raw"))

        val into = temporaryFolder()
        val file = main.run { music.download(song, File(into, "Keep")) }
        assertTrue(file.name.matches(Regex("[0-9A-F-]{36}\\.flac")))
        assertArrayEquals(songBytes("so-1"), file.readBytes())
        val missing = song.copy(id = "gone")
        assertNotNull(runCatching { main.run { music.download(missing, into) } }.exceptionOrNull())
        assertEquals(listOf(file.name), File(into, "Keep").list()!!.toList())

        assertEquals("cover cv-1", FakePicture.label(main.run { music.coverBytes("cv-1") }!!))
        assertTrue(server.requests.last().contains("size=1200"))

        main.run { music.scrobble(song) }
        main.until(what = "the report") { server.requests.any { it.contains("/rest/scrobble.view") } }
        val report = server.requests.first { it.contains("/rest/scrobble.view") }
        assertTrue(report.contains("id=so-1") && report.contains("submission=true"))
        everyRequestWasPlain()
    }

    @Test
    fun aStationListIsReadAndAStreamIsNot() {
        val music = signedIn()
        val found = main.run { music.addresses(server.base + "/radio/list.pls") }
        assertEquals(listOf("https://radio.example.org:8000/live", "https://radio.example.org/live"), found.distinct())
        // A station that answers with sound goes on for ever. It is not read.
        val started = System.currentTimeMillis()
        assertTrue(main.run { music.addresses(server.base + "/radio/live") }.isEmpty())
        assertTrue(System.currentTimeMillis() - started < 5000)
        // Only HTTPS is asked.
        val asked = TestWeb.sent.size
        assertTrue(main.run { music.addresses("http://localhost:${server.port}/radio/list.pls") }.isEmpty())
        assertEquals(asked, TestWeb.sent.size)
    }

    @Test
    fun signingOutForgetsEverything() {
        val music = signedIn()
        val changes = AtomicInteger()
        music.onAccountChange = { changes.incrementAndGet() }
        main.run { music.cover("cv-1") }
        main.until(what = "the cover") { music.cover("cv-1") is CoverState.Ready }
        main.run { music.disconnect() }
        assertNull(music.account)
        assertNull(ServerKeychain(keychain).load())
        assertEquals(1, changes.get())
        assertEquals(CoverState.None, main.run { music.cover("cv-1") })
        assertTrue(File(cache, "1Pod-server/covers").list()!!.isEmpty())
        assertNull(music.streamURL(ServerSong("x", "t", "a", "b", "", 1, 1, 1, "mp3", 1)))
    }

    @Test
    fun aCoverThatComesAfterSigningOutIsNotKept() {
        val music = signedIn()
        main.run { music.cover("slow") }
        main.until(what = "the cover to be asked") { slowAsked.get() }
        main.run { music.disconnect() }
        slowCover.countDown()
        Thread.sleep(500)
        assertTrue("nothing written for the old account", File(cache, "1Pod-server/covers").list()!!.isEmpty())
        assertEquals(CoverState.None, main.run { music.cover("slow") })
    }

    /** Every request went to the server, with the name the app goes by, and none from a cache. */
    private fun everyRequestWasPlain() {
        assertTrue(TestWeb.sent.isNotEmpty())
        for (sent in TestWeb.sent) {
            assertTrue(sent.url, sent.url.startsWith(server.base + "/"))
            assertEquals("1Pod (Android)", sent.header("User-Agent"))
            assertFalse(sent.useCaches)
        }
    }

    private fun songBytes(id: String) = ("song $id ").repeat(500).toByteArray()

    private fun md5(text: String): String = MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun subsonic(stand: StandIn, exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val query = (exchange.requestURI.rawQuery ?: "").split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        fun ok(body: String) = stand.reply(exchange, 200, """{"subsonic-response":{"status":"ok","version":"1.16.1"$body}}""".toByteArray(), "application/json")
        fun error(code: Int, message: String) =
            stand.reply(exchange, 200, """{"subsonic-response":{"status":"failed","error":{"code":$code,"message":"$message"}}}""".toByteArray(), "application/json")
        when {
            path.startsWith("/slow/") -> {
                slowPing.await(10, java.util.concurrent.TimeUnit.SECONDS)
                return error(40, "Wrong username or password")
            }
            path == "/radio/list.pls" -> return stand.reply(
                exchange, 200, "[playlist]\nFile1=http://radio.example.org:8000/live\nFile2=https://radio.example.org/live\n".toByteArray(), "audio/x-scpls",
            )
            path == "/radio/live" -> {
                exchange.responseHeaders.add("Content-Type", "audio/mpeg")
                exchange.sendResponseHeaders(200, 0)
                try {
                    exchange.responseBody.use { out -> while (true) out.write(ByteArray(4096)) }
                } catch (_: IOException) {
                }
                return
            }
            !path.startsWith("/rest/") -> return stand.reply(exchange, 404, "<html>Not here</html>".toByteArray(), "text/html")
        }
        val view = path.removePrefix("/rest/").removeSuffix(".view")
        if (query["u"] != "ann" || query["t"] != md5("s3cret+pass" + query["s"]) || query["v"] != "1.16.1" || query["c"] != "1Pod") {
            return error(40, "Wrong username or password")
        }
        val raw = query["f"] == null
        when (view) {
            "ping" -> ok("")
            "getAlbumList2" -> {
                val offset = query["offset"]!!.toInt()
                val size = query["size"]!!.toInt()
                if (offset >= breaksAt) return exchange.close()
                val albums = (offset until minOf(offset + size, 520)).joinToString(",") {
                    """{"id":"al-$it","name":"Album $it","artist":"Artist $it","coverArt":"cv-$it","songCount":3}"""
                }
                ok(""","albumList2":{"album":[$albums]}""")
            }
            "getAlbum" -> {
                if (songTitles.isEmpty()) return exchange.close()
                // Out of order, as a server may list them.
                val songs = songTitles.mapIndexed { at, title -> """{"id":"so-${at + 1}","title":"$title","track":${at + 1},"suffix":"mp3"}""" }.reversed()
                ok(""","album":{"id":"${query["id"]}","name":"Album","song":[${songs.joinToString(",")}]}""")
            }
            "search3" -> when (query["query"]) {
                "night" -> ok(
                    ""","searchResult3":{"artist":[{"id":"ar-1","name":"Night Ferry","albumCount":3}],""" +
                        """"album":[{"id":"al-1","name":"Night Bus","artist":"Ana Reis"}],"song":[{"id":"so-1","title":"Nightfall","artist":"Ana Reis","suffix":"mp3"}]}""",
                )
                "broken" -> error(0, "The search is out of order")
                else -> ok(""","searchResult3":{}""")
            }
            "getInternetRadioStations" -> ok(""","internetRadioStations":{"internetRadioStation":[{"id":"1","name":"Relay FM","streamUrl":"https://radio.example.org/live"}]}""")
            "getPlaylist" -> error(70, "Playlist not found")
            "getCoverArt" -> {
                check(raw)
                val id = query["id"]!!
                if (id == "slow") {
                    slowAsked.set(true)
                    slowCover.await(10, java.util.concurrent.TimeUnit.SECONDS)
                }
                val now = coversNow.incrementAndGet()
                coversMost.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                Thread.sleep(150)
                coversNow.decrementAndGet()
                if (id == "missing") stand.reply(exchange, 404) else stand.reply(exchange, 200, FakePicture.bytes("cover $id"), "image/jpeg")
            }
            "stream" -> {
                check(raw && query["format"] == "raw")
                val id = query["id"]!!
                if (id == "gone") stand.reply(exchange, 404) else stand.reply(exchange, 200, songBytes(id), "audio/flac")
            }
            "scrobble" -> ok("")
            else -> error(0, "Unknown view $view")
        }
    }

    // MARK: Jellyfin and Plex

    private class Den {
        val requests = java.util.concurrent.CopyOnWriteArrayList<Triple<String, String, String>>()
    }

    /** A stand-in Jellyfin server, which takes one name and one password. */
    private fun jellyfin(den: Den) = StandIn { exchange ->
        val path = exchange.requestURI.path
        val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
        val login = exchange.requestHeaders.getFirst("Authorization") ?: ""
        den.requests += Triple(path, login, body)
        when {
            path == "/System/Info/Public" -> reply(exchange, 200, """{"ServerName":"Den","ProductName":"Jellyfin Server","Id":"a1"}""".toByteArray(), "application/json")
            path == "/Users/AuthenticateByName" && body.contains("\"s3cret\"") ->
                reply(exchange, 200, """{"User":{"Name":"Ann","Id":"u1"},"AccessToken":"key1"}""".toByteArray(), "application/json")
            path == "/Users/AuthenticateByName" -> reply(exchange, 401)
            !login.contains("Token=\"key1\"") -> reply(exchange, 401)
            path == "/Artists/AlbumArtists" -> reply(exchange, 200, """{"Items":[{"Id":"ar1","Name":"Ada","Type":"MusicArtist"}]}""".toByteArray(), "application/json")
            path == "/Sessions/Logout" -> reply(exchange, 204)
            else -> reply(exchange, 404)
        }
    }

    @Test
    fun aJellyfinServerIsRecognisedAndGivesAKey() {
        val den = Den()
        jellyfin(den).use { jellyfin ->
            val music = music()
            main.run { music.connect(jellyfin.base, "ann", "wrong") }
            main.until(what = "the answer") { !music.signingIn }
            assertEquals("The name or the password is wrong.", music.note)
            assertNull(music.account)
            main.run { music.connect(jellyfin.base, "ann", "s3cret") }
            main.until(what = "the sign-in") { music.account != null }
            val account = music.account!!
            assertEquals(ServerKind.jellyfin, account.kind)
            assertEquals("key1", account.token)
            assertEquals(account, ServerKeychain(keychain).load())
            assertFalse(String(keychain.load("app.1pod.player.musicserver", "account")!!).contains("s3cret"))
            assertTrue("no other kind of server is asked for", jellyfin.requests.none { it.contains("/rest/") })

            val artists = ServerPlace(ServerPlace.Kind.artists, title = "Artists")
            main.run { music.list(artists) }
            main.until(what = "the artists") { music.entries(artists) != null }
            assertEquals(listOf("Ada"), music.entries(artists)!!.map { (it as ServerEntry.Place).place.title })

            // The key is handed back, and forgotten here whether that works or not.
            main.run { music.disconnect() }
            assertNull(ServerKeychain(keychain).load())
            main.until(what = "the key going back") { den.requests.any { it.first == "/Sessions/Logout" && it.second.contains("key1") } }
        }
    }

    /** Plex's own service, with `servers` on the account, signed in to when it is asked the second time. */
    private fun plex(servers: String) {
        val asked = AtomicInteger()
        TestWeb.canned["plex.tv"] = { sent ->
            val body = when {
                sent.path == "/api/v2/pins" -> """{"id":7,"code":"abc123","authToken":null}"""
                sent.path == "/api/v2/pins/7" -> """{"id":7,"code":"abc123","authToken":${if (asked.incrementAndGet() > 1) "\"plexkey\"" else "null"}}"""
                sent.path == "/api/v2/resources" && sent.header("X-Plex-Token") == "plexkey" -> servers
                else -> "{}"
            }
            TestWeb.Canned(200, body.toByteArray(), "application/json")
        }
    }

    private fun attic(id: String) = StandIn { exchange ->
        val token = exchange.requestHeaders.getFirst("X-Plex-Token")
        when {
            exchange.requestURI.path == "/identity" -> reply(exchange, 200, """{"MediaContainer":{"machineIdentifier":"$id"}}""".toByteArray(), "application/json")
            token != "t-$id" -> reply(exchange, 401)
            exchange.requestURI.path == "/library/all" ->
                reply(exchange, 200, """{"MediaContainer":{"Metadata":[{"ratingKey":"1","type":"artist","title":"Ada"}]}}""".toByteArray(), "application/json")
            else -> reply(exchange, 404)
        }
    }

    private fun entry(id: String, name: String, vararg addresses: String) =
        """{"name":"$name","provides":"server","clientIdentifier":"$id","accessToken":"t-$id","owned":true,"connections":[${addresses.joinToString(",") { """{"uri":"$it","local":true,"relay":false}""" }}]}"""

    @Test
    fun plexIsSignedInToInTheBrowser() {
        attic("m1").use { attic ->
            // An address where another server answers is passed over.
            attic("m9").use { other ->
                plex("[" + entry("m1", "Attic", other.base, attic.base) + "]")
                val music = music()
                main.run { music.connectPlex() }
                main.until(what = "the browser") { opened.isNotEmpty() }
                assertTrue(opened.single().startsWith("https://app.plex.tv/auth#?clientID=") && opened.single().contains("code=abc123"))
                assertEquals("Finish signing in in your browser, then come back here.", music.note)
                main.until(what = "the sign-in") { music.account != null }
                val account = music.account!!
                assertEquals(ServerKind.plex, account.kind)
                assertEquals(attic.base, account.server)
                assertEquals("t-m1", account.token)
                assertEquals("", music.note)
                val artists = ServerPlace(ServerPlace.Kind.artists, title = "Artists")
                main.run { music.list(artists) }
                main.until(what = "the artists") { music.entries(artists) != null }
                assertEquals(1, music.entries(artists)!!.size)
                // The account's own key goes to Plex alone, and no key to a server that is not the one.
                assertTrue(TestWeb.sent.filter { it.host != "plex.tv" }.none { it.header("X-Plex-Token") == "plexkey" || it.url.contains("plexkey") })
                assertTrue(TestWeb.sent.filter { it.url.startsWith(other.base) }.all { it.header("X-Plex-Token") == null })
            }
        }
    }

    @Test
    fun oneOfSeveralPlexServersIsChosen() {
        attic("m1").use { attic ->
            plex("[" + entry("m2", "Cellar", "https://localhost:1") + "," + entry("m1", "Attic", attic.base) + "]")
            val music = music()
            main.run { music.connectPlex() }
            main.until(what = "the servers") { music.plexChoices.size == 2 }
            assertEquals("Choose a server.", music.note)
            main.until(what = "the rest") { !music.signingIn }
            main.run { music.choosePlex(music.plexChoices.first { it.name == "Cellar" }) }
            main.until(what = "the answer") { !music.signingIn }
            assertEquals("Could not reach Cellar. Is it on, and open to this network?", music.note)
            assertNull(music.account)
            main.run { music.choosePlex(music.plexChoices.first { it.name == "Attic" }) }
            main.until(what = "the sign-in") { music.account != null }
            assertEquals("Attic", music.account!!.user)
            assertTrue(music.plexChoices.isEmpty())
        }
    }

    @Test
    fun plexSignInStopsWhenTheSheetIsClosed() {
        plex("[]")
        val music = music()
        main.run { music.connectPlex() }
        main.until(what = "the browser") { opened.isNotEmpty() }
        main.run { music.cancelSignIn() }
        assertFalse(music.signingIn)
        val asked = TestWeb.sent.size
        Thread.sleep(2500)
        assertEquals(asked, TestWeb.sent.size)
        assertEquals("", music.note)
    }
}
