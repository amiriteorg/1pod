package app.onepod.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/AccountTests.swift.

/**
 * Signing in to Jellyfin, Plex and Audiobookshelf, and reading what they answer. The replies are
 * cut down from ones the projects' own demo servers and a local Plex gave.
 */
class AccountTests {
    private val server = "https://media.example.org/jf"

    /** The query's items, percent-decoded; of two with one name, the first. */
    private fun query(request: ServerRequest?): Map<String, String> {
        val items = request?.let { WebAddress.url(it.url)?.query }?.split("&") ?: emptyList()
        val found = LinkedHashMap<String, String>()
        for (item in items) found.putIfAbsent(WebAddress.percentDecode(item.substringBefore('='))!!, WebAddress.percentDecode(item.substringAfter('=', ""))!!)
        return found
    }

    private fun path(address: String?): String? = address?.let { WebAddress.url(it)?.urlPath }

    private fun host(address: String?): String? = address?.let { WebAddress.url(it)?.urlHost }

    private fun body(request: ServerRequest): JsonObject = Json.parseToJsonElement(String(assertNotNull(request.body), Charsets.UTF_8)) as JsonObject

    @Test fun testAnAccountKeptBeforeThereWereOtherKindsIsASubsonicOne() {
        val account = storedJson.decodeFromString(ServerAccount.serializer(), """{"server":"https:\/\/music.example.org","user":"sam","token":"abc","salt":"s1"}""")
        assertEquals(ServerKind.subsonic, account.kind)
        assertNull(account.userID)
        assertNull(account.addresses)
        val request = assertNotNull(serverRequest(account, ServerCall.Artists))
        assertEquals("GET", request.method)
        assertTrue(path(request.url)!!.startsWith("/rest/getArtists"), request.url)
        assertNull(serverRequest(account, ServerCall.SignOut), "there is no key to hand back")
        val plex = ServerAccount(kind = ServerKind.plex, server = server, user = "Attic", token = "t", salt = "", userID = "m1", device = "d", addresses = listOf(server))
        assertEquals(plex, storedJson.decodeFromString(ServerAccount.serializer(), storedJson.encodeToString(ServerAccount.serializer(), plex)))
    }

    // MARK: Jellyfin

    @Test fun testJellyfinIsToldFromOtherServersAndSignsIn() {
        assertEquals("https://jelly.example.org", musicServerURL("jelly.example.org/web/index.html"))
        assertEquals("https://media.example.org/jf/System/Info/Public", jellyfinCheckURL(server))
        assertTrue(isJellyfin("""{"ServerName":"Den","Version":"10.10.3","ProductName":"Jellyfin Server","Id":"a1"}""".toByteArray(), status = 200))
        assertFalse(isJellyfin("""{"ProductName":"Emby Server","Id":"a1"}""".toByteArray(), status = 200))
        assertFalse(isJellyfin("<html>".toByteArray(), status = 200))
        assertFalse(isJellyfin("""{"ProductName":"Jellyfin Server","Id":"a1"}""".toByteArray(), status = 503))

        assertNull(jellyfinSignInRequest(server, user = "  ", password = "x", device = "d1"))
        val request = assertNotNull(jellyfinSignInRequest(server, user = " sam ", password = "p\"w", device = "d1"))
        assertEquals("POST", request.method)
        assertEquals("https://media.example.org/jf/Users/AuthenticateByName", request.url)
        assertFalse(request.url.contains("p%22w"))
        assertFalse(assertNotNull(request.headers["Authorization"]).contains("Token"))
        assertEquals(JsonObject(mapOf("Username" to JsonPrimitive("sam"), "Pw" to JsonPrimitive("p\"w"))), body(request))

        val reply = """{"User":{"Name":"sam","Id":"u1"},"AccessToken":"k9","ServerId":"a1"}""".toByteArray()
        val account = parseJellyfinSignIn(reply, status = 200, server = server, device = "d1").get()
        assertEquals(ServerAccount(kind = ServerKind.jellyfin, server = server, user = "sam", token = "k9", salt = "", userID = "u1", device = "d1"), account)
        assertEquals(ServerResult.Failure(ServerFailure.WrongPassword), parseJellyfinSignIn(ByteArray(0), status = 401, server = server, device = "d1"))
        assertEquals(ServerResult.Failure(ServerFailure.NotThisKindOfServer), parseJellyfinSignIn("<html>".toByteArray(), status = 200, server = server, device = "d1"))
    }

    @Test fun testJellyfinAsksForItsOwnPagesAndReadsThem() {
        val account = ServerAccount(kind = ServerKind.jellyfin, server = server, user = "sam", token = "k9", salt = "", userID = "u1", device = "d1")
        val albums = assertNotNull(serverRequest(account, ServerCall.Albums("newest", size = 50, offset = 100)))
        assertEquals("/jf/Items", path(albums.url))
        assertEquals("100", query(albums)["startIndex"])
        assertEquals("DateCreated", query(albums)["sortBy"])
        assertTrue(assertNotNull(albums.headers["Authorization"]).endsWith("Token=\"k9\""))
        assertFalse(albums.url.contains("k9"))
        assertNull(serverRequest(account, ServerCall.Stations))
        assertNull(serverRequest(account, ServerCall.Album("../Users")), "an id is only ever an id")
        assertEquals("POST", serverRequest(account, ServerCall.Played("s1"))?.method)
        assertEquals("/jf/Sessions/Logout", path(serverRequest(account, ServerCall.SignOut)?.url))
        assertEquals("a+b", query(serverRequest(account, ServerCall.Search("a+b")))["searchTerm"])
        assertTrue(assertNotNull(serverRequest(account, ServerCall.Search("a+b"))).url.contains("a%2Bb"))

        val page = """
        {"Items":[
         {"Name":"Second","Id":"s2","Type":"Audio","IndexNumber":2,"ParentIndexNumber":1,"RunTimeTicks":2145600000,"Album":"Tides","AlbumId":"al1","AlbumPrimaryImageTag":"x","AlbumArtist":"Ada","Artists":["Ada"],"Container":"mov,mp4,m4a","MediaSources":[{"Container":"flac","Size":123}],"Genres":["Ambient"]},
         {"Name":"First","Id":"s1","Type":"Audio","IndexNumber":1,"ParentIndexNumber":1,"RunTimeTicks":600000000,"Album":"Tides","AlbumId":"al1","AlbumArtist":"Ada","Artists":["Ben"],"Container":"mov,mp4,m4a"},
         {"Name":"A film","Id":"v1","Type":"Movie"}],"StartIndex":0}
        """.trimIndent().toByteArray()
        val songs = readServerAlbum(ServerKind.jellyfin, page).get()
        assertEquals(listOf("First", "Second"), songs.map { it.title })
        assertEquals(214, songs[1].seconds)
        assertEquals("flac", songs[1].suffix)
        assertEquals("m4a", songs[0].suffix)
        assertEquals("al1", songs[1].cover)
        assertEquals("Ben", songs[0].artist)
        assertEquals(123L, songs[1].byteLength)
        assertEquals(listOf("al1"), readServerAlbums(ServerKind.jellyfin, page).get().map { it.id }, "the albums of the songs heard last, each once")
        assertEquals(ServerResult.Failure(ServerFailure.NotAllowed("Sign in again.")), readServerAlbums(ServerKind.jellyfin, ByteArray(0), status = 401))

        val sound = assertNotNull(serverSongURL(account, songs[1]))
        assertEquals("/jf/Audio/s2/stream", path(sound))
        assertTrue(sound.contains("static=true"))
        assertEquals("/jf/Items/al1/Images/Primary", path(serverCoverURL(account, cover = "al1")))
        assertNull(serverCoverURL(account, cover = "../secret"))
    }

    // MARK: Plex

    @Test fun testPlexSignsInOnItsOwnPageAndListsServers() {
        val start = assertNotNull(PlexService.start(device = "d1"))
        assertEquals("POST", start.method)
        assertEquals("https://plex.tv/api/v2/pins?strong=true", start.url)
        assertNull(start.headers["X-Plex-Token"])
        val pin = parsePlexPin("""{"id":3188573443,"code":"abc123","authToken":null,"expiresIn":1800}""".toByteArray())
        assertEquals(PlexPin(id = 3_188_573_443, code = "abc123", token = null), pin)
        assertEquals("app.plex.tv", host(PlexService.page(code = "abc123", device = "d1")))
        assertNull(PlexService.page(code = "a&b", device = "d1"))
        assertEquals("tok", parsePlexPin("""{"id":1,"code":"c","authToken":"tok"}""".toByteArray())?.token)
        assertNull(assertNotNull(parsePlexPin("""{"id":1,"code":"c","authToken":""}""".toByteArray())).token)

        val servers = parsePlexServers(
            """
            [{"name":"Friend","provides":"server","clientIdentifier":"m2","accessToken":"t2","owned":false,"connections":[{"uri":"https://f.plex.direct:32400","local":false,"relay":false}]},
             {"name":"Attic","provides":"server","clientIdentifier":"m1","accessToken":"t1","owned":true,"connections":[
               {"uri":"https://relay.plex.direct:8443","local":false,"relay":true},
               {"uri":"https://outside.plex.direct:32400","local":false,"relay":false},
               {"uri":"http://192.168.1.4:32400","local":true,"relay":false},
               {"uri":"https://home.plex.direct:32400","local":true,"relay":false}]},
             {"name":"TV","provides":"player","clientIdentifier":"p1","accessToken":"t3","owned":true,"connections":[]}]
            """.trimIndent().toByteArray(),
        )
        assertEquals(listOf("Attic", "Friend"), servers.map { it.name })
        assertEquals(listOf<String?>("home.plex.direct", "outside.plex.direct", "relay.plex.direct"), servers[0].addresses.map(::host))
        assertEquals("home.plex.direct", host(servers[0].account(device = "d1")?.server))
        assertTrue(isPlexServer("""{"MediaContainer":{"machineIdentifier":"m1"}}""".toByteArray(), status = 200, id = "m1"))
        assertFalse(isPlexServer("""{"MediaContainer":{"machineIdentifier":"m9"}}""".toByteArray(), status = 200, id = "m1"))
    }

    @Test fun testPlexIsReadAndItsFilesStayOnTheServer() {
        val account = ServerAccount(kind = ServerKind.plex, server = "https://home.plex.direct:32400", user = "Attic", token = "t1", salt = "", userID = "m1", device = "d1")
        val artists = assertNotNull(serverRequest(account, ServerCall.Artists))
        assertEquals("t1", artists.headers["X-Plex-Token"])
        assertFalse(artists.url.contains("t1"))
        val page = """
        {"MediaContainer":{"size":2,"Metadata":[
         {"ratingKey":"12","type":"track","title":"Two","index":2,"parentIndex":1,"parentTitle":"Tides","grandparentTitle":"Ada","duration":61000,"parentThumb":"/library/metadata/10/thumb/1","Media":[{"container":"mp3","Part":[{"key":"/library/parts/2/1/file.mp3","size":99,"container":"mp3"}]}]},
         {"ratingKey":"11","type":"track","title":"One","index":1,"parentIndex":1,"parentTitle":"Tides","grandparentTitle":"Various Artists","originalTitle":"Ben","duration":2000,"Media":[{"container":"mp4","Part":[{"key":"/library/parts/1/1/file","size":98}]}]},
         {"ratingKey":"13","type":"track","title":"Elsewhere","Media":[{"Part":[{"key":"//evil.example/x.mp3"}]}]}]}}
        """.trimIndent().toByteArray()
        val songs = readServerAlbum(ServerKind.plex, page).get()
        assertEquals(listOf("One", "Two"), songs.map { it.title }, "a file on another host is left out")
        assertEquals("Ben", songs[0].artist)
        assertEquals("m4a", songs[0].suffix)
        assertEquals(61, songs[1].seconds)
        val url = assertNotNull(serverSongURL(account, songs[1]))
        assertEquals("home.plex.direct", host(url))
        assertEquals("/library/parts/2/1/file.mp3", path(url))
        assertNull(serverCoverURL(account, cover = "https://evil.example/a.jpg"))
        val found = readServerSearch(
            ServerKind.plex,
            """{"MediaContainer":{"Hub":[{"type":"artist","Metadata":[{"ratingKey":"1","type":"artist","title":"Ada"}]},{"type":"album","Metadata":[{"ratingKey":"10","type":"album","title":"Tides","parentTitle":"Ada","year":2004}]},{"type":"movie"}]}}""".toByteArray(),
        ).get()
        assertEquals(listOf("Ada"), found.artists.map { it.name })
        assertEquals(2004, found.albums.firstOrNull()?.year)
    }

    // MARK: Audiobookshelf

    @Test fun testAudiobookshelfSignsInAndRenewsItsKey() {
        assertEquals("https://books.example.org/audiobookshelf", shelfServerURL("books.example.org/audiobookshelf/library/123"))
        assertEquals("https://books.example.org", shelfServerURL("https://books.example.org/"))
        val base = "https://books.example.org/abs"
        val request = assertNotNull(shelfSignInRequest(base, user = "sam", password = "pw"))
        assertEquals("https://books.example.org/abs/login", request.url)
        assertEquals("true", request.headers["x-return-tokens"])
        val reply = """{"user":{"id":"u","username":"sam","token":"old","accessToken":"a1","refreshToken":"r1"},"Source":"docker"}""".toByteArray()
        val account = parseShelfSignIn(reply, status = 200, server = base).get()
        assertEquals(ShelfAccount(server = base, user = "sam", token = "a1", refresh = "r1"), account)
        assertEquals("old", parseShelfSignIn("""{"user":{"username":"sam","token":"old"}}""".toByteArray(), status = 200, server = base).get().token, "a server from before there were two keys")
        assertEquals(ServerResult.Failure(ServerFailure.WrongPassword), parseShelfSignIn(ByteArray(0), status = 401, server = base))
        assertEquals(ServerResult.Failure(ServerFailure.NotThisKindOfServer), parseShelfSignIn("<html>".toByteArray(), status = 200, server = base))
        val renew = assertNotNull(shelfRefreshRequest(account))
        assertEquals("r1", renew.headers["x-refresh-token"])
        assertNull(renew.headers["Authorization"])
        assertNull(shelfRefreshRequest(ShelfAccount(server = base, user = "sam", token = "old")))
        assertEquals("r1", shelfRequest(account, ShelfCall.SignOut)?.headers?.get("x-refresh-token"))
        assertNull(shelfRequest(account, ShelfCall.Book("../../login")))
    }

    @Test fun testAudiobookshelfLibrariesBooksAndFiles() {
        val libraries = """{"libraries":[{"id":"p1","name":"Shows","mediaType":"podcast"},{"id":"b1","name":"Books","mediaType":"book"}]}""".toByteArray()
        assertEquals(listOf("Books", "Shows"), parseShelfLibraries(libraries)?.map { it.title })
        assertEquals(listOf(ShelfPlace.Kind.books, ShelfPlace.Kind.shows), parseShelfLibraries(libraries)?.map { it.kind })
        assertNull(parseShelfLibraries("no".toByteArray()))

        val items = """
        {"results":[
         {"id":"i1","mediaType":"book","media":{"metadata":{"title":"The Tide","authorName":"Ada Reef"},"coverPath":"/c.jpg","duration":7300.5,"size":2048,"numAudioFiles":2}},
         {"id":"i2","mediaType":"book","media":{"metadata":{"title":"Only to read"},"numAudioFiles":0}},
         {"id":"i3","mediaType":"book","isMissing":true,"media":{"metadata":{"title":"Gone"},"numAudioFiles":1}},
         {"id":"i4","mediaType":"podcast","media":{"metadata":{"title":"A Show","author":"Ben","feedUrl":"http://feeds.example.org/a.xml"}}}],"total":9}
        """.trimIndent().toByteArray()
        val page = assertNotNull(parseShelfItems(items))
        assertEquals(listOf("i1", "i4"), page.items.map { it.id })
        assertEquals(4, page.read)
        assertEquals(9, page.total)
        assertEquals("https://feeds.example.org/a.xml", page.items[1].feed)

        val book = assertNotNull(
            parseShelfBook(
                """
                {"id":"i1","mediaType":"book","media":{"metadata":{"title":"The Tide","authorName":"Ada Reef"},"duration":300,
                 "audioFiles":[{"index":2,"ino":"72","metadata":{"filename":"02.mp3","size":20},"duration":200},{"index":1,"ino":"71","metadata":{"filename":"01.mp3","size":10},"duration":100,"metaTags":{"tagTitle":"Tag"}},{"index":3,"ino":"73","exclude":true,"metadata":{"filename":"03.mp3"}}],
                 "chapters":[{"title":"Ebb","start":0},{"title":"Flood","start":100}]}}
                """.trimIndent().toByteArray(),
            ),
        )
        assertEquals(listOf("71", "72"), book.files.map { it.id })
        assertEquals(listOf("Ebb", "Flood"), book.files.map { it.title })
        val account = ShelfAccount(server = "https://books.example.org/abs", user = "sam", token = "a1")
        assertEquals("/abs/api/items/i1/file/71/download", path(shelfFileURL(account, book = "i1", file = book.files[0])))
        val filed = shelfLibraryPath(book.item, book.files[1])
        assertTrue(filed.startsWith("Audiobooks/Ada Reef/The Tide/"), filed)
        assertTrue(filed.endsWith(".mp3"), filed)
        assertEquals(2, shelfTags(book.item, book.files[1]).trackNumber)
        assertEquals("The Tide", shelfTags(book.item, book.files[1]).album)
    }

    @Test fun testThePlaceInABookIsKeptInStepBothWays() {
        val a = id("a")
        val b = id("b")
        val link = ShelfLink(book = "i1", tracks = listOf(a, b), seconds = listOf(100.0, 200.0))
        val mine = AudiobookBookmark.of(trackID = b, position = 50.0, duration = 200.0, updatedAtMillis = 2000)
        fun there(position: Double, finished: Boolean = false, at: Long) = ShelfProgress(position = position, finished = finished, updatedMillis = at)
        assertEquals(there(150.0, at = 2000), link.progress(mine))
        assertNull(link.progress(AudiobookBookmark.of(trackID = id("z"), position = 1.0, duration = 2.0, updatedAtMillis = 1)))
        val place = link.bookmark(there(130.0, at = 3000))
        assertEquals(b, place?.trackID)
        assertEquals(30.0, place?.position)
        assertEquals(200.0, link.bookmark(there(999.0, at = 1))?.position, "never past the end")

        assertEquals(ShelfMove.Nothing, shelfMove(link, here = null, there = null))
        assertEquals(ShelfMove.Send(there(150.0, at = 2000)), shelfMove(link, here = mine, there = null))
        assertEquals(ShelfMove.Nothing, shelfMove(link, here = mine, there = there(152.0, at = 9000)))
        assertEquals(ShelfMove.Send(there(150.0, at = 2000)), shelfMove(link, here = mine, there = there(20.0, at = 1000)))
        val taken = assertIs<ShelfMove.Take>(shelfMove(link, here = mine, there = there(20.0, at = 3000)), "the later place wins").bookmark
        assertEquals(a, taken.trackID)
        val done = assertIs<ShelfMove.Take>(shelfMove(link, here = mine, there = there(300.0, finished = true, at = 3000)), "finished elsewhere").bookmark
        assertTrue(done.finished)

        val huge = assertNotNull(parseShelfBook("""{"id":"i1","mediaType":"book","media":{"numAudioFiles":1,"audioFiles":[{"ino":"7","duration":1e300,"metadata":{"filename":"1.mp3"}}]}}""".toByteArray()))
        assertEquals(36_000_000.0, huge.files[0].seconds)

        val account = ShelfAccount(server = "https://books.example.org", user = "sam", token = "a1")
        val keep = assertNotNull(shelfRequest(account, ShelfCall.Keep("i1", there(150.0, at = 1), duration = 300.0)))
        assertEquals("PATCH", keep.method)
        val body = body(keep)
        assertEquals(150.0, body["currentTime"]?.jsonPrimitive?.double)
        assertEquals(0.5, body["progress"]?.jsonPrimitive?.double)
        assertEquals(false, body["isFinished"]?.jsonPrimitive?.boolean)
        assertNull(shelfRequest(account, ShelfCall.Keep("i1", there(1.0, at = 1), duration = 0.0)))
        assertEquals(there(12.5, at = 1_700_000_000_000), parseShelfProgress("""{"currentTime":12.5,"isFinished":false,"lastUpdate":1700000000000}""".toByteArray()))
        assertNull(parseShelfProgress("Not Found".toByteArray()))
        // Added: a link is a file of the app's own, and is read back as it was written.
        assertEquals(link, storedJson.decodeFromString(ShelfLink.serializer(), storedJson.encodeToString(ShelfLink.serializer(), link)))
    }

    /**
     * The server's clock is not the phone's, so what it says of its own place is held against
     * what it said before, not against the phone's.
     */
    @Test fun testAServerWhoseClockIsWrongStillGetsTheLaterPlace() {
        val a = id("a")
        fun mine(position: Double, at: Long) = AudiobookBookmark.of(trackID = a, position = position, duration = 100.0, updatedAtMillis = at)
        fun there(position: Double, at: Long) = ShelfProgress(position = position, finished = false, updatedMillis = at)
        val ahead = ShelfLink(book = "i1", tracks = listOf(a), seconds = listOf(100.0), syncedMillis = 1000, serverMillis = 90_000)
        assertEquals(ShelfMove.Send(there(50.0, at = 2000)), shelfMove(ahead, here = mine(50.0, at = 2000), there = there(20.0, at = 90_000)), "nobody moved it there since")
        val behind = ShelfLink(book = "i1", tracks = listOf(a), seconds = listOf(100.0), syncedMillis = 80_000, serverMillis = 1000)
        val taken = assertIs<ShelfMove.Take>(shelfMove(behind, here = mine(20.0, at = 80_000), there = there(50.0, at = 2000)), "only the server's moved").bookmark
        assertEquals(50.0, taken.position)
        assertEquals(ShelfMove.Send(there(20.0, at = 95_000)), shelfMove(behind, here = mine(20.0, at = 95_000), there = there(50.0, at = 2000)), "both moved: the later one")
    }

    @Test fun testBooksAreKeptInStepAgainWhenTheSameAccountSignsInAgain() {
        val sam = ShelfAccount(server = "https://books.example.org", user = "sam", token = "a1")
        assertTrue(ShelfLinks.of(sam).books.isEmpty())
        val kept = ShelfLinks.of(sam).copy(books = mapOf("k" to ShelfLink(book = "i1", tracks = listOf(id("a")), seconds = listOf(100.0))))
        val saved = storedJson.encodeToString(ShelfLinks.serializer(), kept)
        assertFalse(saved.contains("example.org"), "signed out, it does not say where or who")
        val read = storedJson.decodeFromString(ShelfLinks.serializer(), saved)
        assertEquals(kept, ShelfLinks.of(sam.copy(token = "b2"), read))
        assertTrue(ShelfLinks.of(sam.copy(user = "ben", token = "c"), read).books.isEmpty())
        assertTrue(ShelfLinks.of(sam.copy(server = "https://other.example.org", token = "c"), read).books.isEmpty())
    }
}
