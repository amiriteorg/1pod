package app.onepod.core

import java.net.URI
import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/MusicServerTests.swift. Web addresses are
// Strings in the Kotlin port; where the Swift reads a URL's scheme, host or path, these tests
// read them with java.net.URI, and URLComponents' query items with `queryItems` below.

class MusicServerTests {
    private val account = ServerAccount(server = "https://music.example.org/nd", user = "ana", token = "26719a1196d2a940705a59634eb18eab", salt = "c19b2d")

    /** URLComponents' `queryItems`: the query split at `&` and `=`, percent escapes decoded, a plus sign left as it is. */
    private fun queryItems(url: String): List<Pair<String, String>> {
        val query = URI(url).rawQuery ?: return emptyList()
        fun decoded(text: String) = URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8)
        return query.split("&").map { item ->
            val equals = item.indexOf('=')
            if (equals < 0) decoded(item) to "" else decoded(item.substring(0, equals)) to decoded(item.substring(equals + 1))
        }
    }

    @Test fun testOnlyAnHTTPSAddressIsAccepted() {
        assertEquals("https://music.example.org", musicServerURL("music.example.org"))
        assertEquals("https://music.example.org:4533", musicServerURL("  https://music.example.org:4533/  "))
        // Pasted from the address bar of the server's own player.
        assertEquals("https://music.example.org", musicServerURL("https://music.example.org/app/#/album"))
        assertEquals("https://home.example.org/navidrome", musicServerURL("https://home.example.org/navidrome/app/"))
        assertEquals("https://music.example.org", musicServerURL("https://ana:secret@music.example.org/rest"))
        // The token rides on every request, so it is not sent in the clear.
        assertNull(musicServerURL("http://music.example.org"))
        assertNull(musicServerURL("http://192.168.1.20:4533"))
        assertNull(musicServerURL("ftp://music.example.org"))
        assertNull(musicServerURL("   "))
        assertNull(musicServerURL("https://"))
    }

    @Test fun testARedirectIsFollowedOnlyToTheSameServer() {
        val asked = "https://music.example.org/rest/ping.view?u=me&t=token"
        fun follows(text: String) = sameServer(text, asked)
        assertTrue(follows("https://music.example.org/rest/ping"))
        assertTrue(follows("https://MUSIC.example.org/navidrome/rest/ping"), "the host in any case")
        assertFalse(follows("http://music.example.org/rest/ping"), "not over plain HTTP")
        assertFalse(follows("https://elsewhere.example.net/collect"))
        assertFalse(follows("https://example.org/rest/ping"), "not the domain above it")
        assertFalse(follows("https://music.example.org.elsewhere.net/rest/ping"))
        assertFalse(follows("https://me:token@elsewhere.example.net/"))
        assertFalse(follows("ftp://music.example.org/rest/ping"))
    }

    @Test fun testThePasswordIsTurnedIntoATokenAndNotKept() {
        // The example from the API's own documentation: password "sesame", salt "c19b2d".
        val made = assertNotNull(ServerAccount.of(server = account.server, user = " ana ", password = "sesame", salt = "c19b2d"))
        assertEquals("26719a1196d2a940705a59634eb18eab", made.token)
        assertEquals("ana", made.user)
        val stored = storedJson.encodeToString(ServerAccount.serializer(), made)
        assertFalse(stored.contains("sesame"))
        assertEquals(made, storedJson.decodeFromString(ServerAccount.serializer(), stored))
        assertNull(ServerAccount.of(server = account.server, user = "ana", password = "", salt = "c19b2d"))
        assertNull(ServerAccount.of(server = account.server, user = "  ", password = "sesame", salt = "c19b2d"))
        assertNull(ServerAccount.of(server = account.server, user = "ana", password = "sesame", salt = "x"))
        assertNull(ServerAccount.of(server = account.server, user = "ana", password = "sesame", salt = "c19b2d&u=admin"))
    }

    @Test fun testEveryRequestGoesToThatServerWithTheAccountOnIt() {
        val url = assertNotNull(serverRequestURL(account, "getAlbum", listOf("id" to "al-1 & 2+3")))
        assertEquals("https", URI(url).scheme)
        assertEquals("music.example.org", URI(url).host)
        assertEquals("/nd/rest/getAlbum.view", URI(url).path)
        val items = queryItems(url)
        // As Dictionary(uniqueKeysWithValues:), which stops on a name given twice.
        val query = LinkedHashMap<String, String>()
        for ((name, value) in items) check(query.put(name, value) == null) { "Duplicate query item $name" }
        assertEquals(mapOf("u" to "ana", "t" to account.token, "s" to "c19b2d", "v" to "1.16.1", "c" to "1Pod", "f" to "json", "id" to "al-1 & 2+3"), query)
        // What is in an id cannot add a parameter of its own or turn into a space.
        assertTrue(url.contains("id=al-1%20%26%202%2B3"))
        // A view's name is a plain word. Anything else is not asked for.
        assertNull(serverRequestURL(account, "../admin"))
        assertNull(serverRequestURL(account, ""))

        val song = ServerSong(id = "s9", title = "T", artist = "A", album = "B", albumArtist = "", track = 1, disc = 1, seconds = 10, suffix = "flac", byteLength = 5, cover = "al-1")
        val stream = assertNotNull(serverSongURL(account, song = song))
        assertEquals("/nd/rest/stream.view", URI(stream).path)
        assertTrue(stream.contains("id=s9"))
        assertTrue(stream.contains("format=raw"), "the file as it is, not a re-encoded copy")
        assertFalse(stream.contains("f=json"))
        val cover = assertNotNull(serverCoverURL(account, cover = "al-1", size = 9000))
        assertEquals("/nd/rest/getCoverArt.view", URI(cover).path)
        assertTrue(cover.contains("size=1500"))
        assertNull(serverCoverURL(account, cover = ""))
    }

    @Test fun testSignInAnswersAreTold() {
        assertNull(parseServerPing("""{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome"}}""".toByteArray()))
        assertEquals(ServerFailure.WrongPassword, parseServerPing("""{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}""".toByteArray()))
        assertEquals(ServerFailure.NotAllowed("Token authentication not supported for LDAP users"), parseServerPing("""{"subsonic-response":{"status":"failed","error":{"code":41,"message":"Token authentication not supported for LDAP users"}}}""".toByteArray()))
        assertEquals(ServerFailure.Other("A generic error"), parseServerPing("""{"subsonic-response":{"status":"failed","error":{"code":0,"message":"A generic error"}}}""".toByteArray()))
        // A web page, a different service, or nothing at all is not this kind of server.
        assertEquals(ServerFailure.NotThisKindOfServer, parseServerPing("<html>Welcome to nginx</html>".toByteArray()))
        assertEquals(ServerFailure.NotThisKindOfServer, parseServerPing("""{"ocs":{"meta":{"status":"ok"}}}""".toByteArray()))
        assertEquals(ServerFailure.NotThisKindOfServer, parseServerPing(ByteArray(0)))
    }

    @Test fun testArtistsAlbumsAndSongsAreReadInOrder() {
        val artists = """
        {"subsonic-response":{"status":"ok","artists":{"ignoredArticles":"The","index":[
          {"name":"A","artist":[{"id":"ar-1","name":"Alicia Keys","albumCount":2,"coverArt":"ar-1"}]},
          {"name":"T","artist":[{"id":7,"name":"Tears for Fears","albumCount":"3"},{"id":"","name":"Nobody"},{"id":"ar-9"}]}
        ]}}}
        """.trimIndent().toByteArray()
        assertEquals(
            listOf(
                ServerArtist(id = "ar-1", name = "Alicia Keys", albumCount = 2),
                ServerArtist(id = "7", name = "Tears for Fears", albumCount = 3),
                ServerArtist(id = "ar-9", name = "Unknown artist", albumCount = 0),
            ),
            parseServerArtists(artists).get(),
        )
        assertEquals(emptyList(), parseServerArtists("""{"subsonic-response":{"status":"ok","artists":{}}}""".toByteArray()).get())

        val artist = """
        {"subsonic-response":{"status":"ok","artist":{"id":"ar-2","name":"Tears for Fears","album":[
          {"id":"al-3","name":"The Seeds of Love","artist":"Tears for Fears","year":1989,"songCount":8,"coverArt":"al-3"},
          {"id":"al-1","name":"The Hurting","artist":"Tears for Fears","year":1983,"songCount":10},
          {"id":"al-0","name":"Undated","artist":"Tears for Fears","songCount":1},
          {"id":"al-2","name":"Songs from the Big Chair","artist":"Tears for Fears","year":1985,"songCount":8}
        ]}}}
        """.trimIndent().toByteArray()
        val albums = parseServerArtist(artist).get()
        assertEquals(listOf("The Hurting", "Songs from the Big Chair", "The Seeds of Love", "Undated"), albums.map { it.name })
        assertEquals("al-3", albums[2].cover)
        assertNull(albums[0].cover)
        assertNull(albums[3].year)

        val list = """{"subsonic-response":{"status":"ok","albumList2":{"album":[{"id":"al-5","name":"ALICIA","artist":"Alicia Keys","year":2020,"songCount":15}]}}}""".toByteArray()
        assertEquals(listOf("ALICIA"), parseServerAlbums(list).get().map { it.name })
        assertEquals(emptyList(), parseServerAlbums("""{"subsonic-response":{"status":"ok","albumList2":{}}}""".toByteArray()).get())

        val album = """
        {"subsonic-response":{"status":"ok","album":{"id":"al-2","name":"Songs from the Big Chair","artist":"Tears for Fears","song":[
          {"id":"s-3","title":"Everybody Wants to Rule the World","artist":"Tears for Fears","album":"Songs from the Big Chair","track":3,"discNumber":1,"duration":251,"suffix":"FLAC","size":31457280,"coverArt":"al-2"},
          {"id":"s-b1","title":"Bonus","artist":"Tears for Fears","album":"Songs from the Big Chair","track":1,"discNumber":2,"duration":"200","suffix":"mp3","size":"5000000"},
          {"id":"s-1","title":" Shout ","artist":"Tears for Fears","album":"Songs from the Big Chair","track":1,"duration":393,"suffix":"flac","size":49000000},
          {"id":"d-1","title":"A folder","isDir":true},
          {"id":"s-x"}
        ]}}}
        """.trimIndent().toByteArray()
        val songs = parseServerAlbum(album).get()
        assertEquals(listOf("s-x", "s-1", "s-3", "s-b1"), songs.map { it.id })
        assertEquals("Shout", songs[1].title)
        assertEquals(251, songs[2].seconds)
        assertEquals(AudioFormat.flac, songs[2].format)
        assertEquals(31_457_280L, songs[2].byteLength)
        assertEquals(2, songs[3].disc)
        assertEquals(5_000_000L, songs[3].byteLength)
        assertEquals("Untitled", songs[0].title)
        assertEquals(AudioFormat.mp3, songs[0].format)

        val lists = """{"subsonic-response":{"status":"ok","playlists":{"playlist":[{"id":"pl-1","name":"Road trip","songCount":12},{"id":"pl-2"}]}}}""".toByteArray()
        assertEquals(listOf(ServerPlaylist(id = "pl-1", name = "Road trip", songCount = 12), ServerPlaylist(id = "pl-2", name = "Untitled", songCount = 0)), parseServerPlaylists(lists).get())
        val one = """{"subsonic-response":{"status":"ok","playlist":{"id":"pl-1","name":"Road trip","entry":[{"id":"s-9","title":"Second","track":2},{"id":"s-8","title":"First","track":9}]}}}""".toByteArray()
        assertEquals(listOf("Second", "First"), parseServerPlaylist(one).get().map { it.title }, "a playlist keeps its own order")

        // A refusal, or something else entirely, is a failure and not an empty list.
        val refused = """{"subsonic-response":{"status":"failed","error":{"code":70,"message":"not found"}}}""".toByteArray()
        assertEquals(ServerFailure.NotFound, assertFailsWith<ServerFailure> { parseServerAlbum(refused).get() })
        assertEquals(ServerFailure.NotThisKindOfServer, assertFailsWith<ServerFailure> { parseServerArtists("oops".toByteArray()).get() })
        assertFails { parseServerAlbum("""{"subsonic-response":{"status":"ok"}}""".toByteArray()).get() }
    }

    @Test fun testAnAlbumKeptInSeveralCopiesListsEachSongOnce() {
        // What Navidrome 0.64.2 answers for one album of two songs that sits on the server as two
        // MP3 copies in different folders and one FLAC copy: one album, each song three times.
        val album = """
        {"subsonic-response":{"status":"ok","album":{"id":"al-1","name":"Two Songs","artist":"Band","songCount":6,"song":[
          {"id":"a-1","title":"First","artist":"Band","album":"Two Songs","track":1,"discNumber":1,"duration":181,"suffix":"mp3","size":4344000},
          {"id":"b-1","title":"First","artist":"Band","album":"Two Songs","track":1,"discNumber":1,"duration":181,"suffix":"mp3","size":4344000},
          {"id":"f-1","title":"first","artist":"BAND","album":"Two Songs","track":1,"discNumber":1,"duration":182,"suffix":"flac","size":21000000},
          {"id":"a-2","title":"Second","artist":"Band","album":"Two Songs","track":2,"discNumber":1,"duration":240,"suffix":"mp3","size":5760000},
          {"id":"b-2","title":"Second","artist":"Band","album":"Two Songs","track":2,"discNumber":1,"duration":240,"suffix":"mp3","size":5760000},
          {"id":"f-2","title":"Second","artist":"Band","album":"Two Songs","track":2,"discNumber":1,"duration":239,"suffix":"flac","size":27000000}
        ]}}}
        """.trimIndent().toByteArray()
        // The album page, playing from it and Keep on this phone all read this list.
        assertEquals(listOf("a-1", "a-2"), parseServerAlbum(album).get().map { it.id }, "each song once, as the copy the server lists first")

        fun song(id: String, title: String = "Shout", artist: String = "Tears for Fears", track: Int = 1, disc: Int = 1, seconds: Int = 393) =
            ServerSong(id = id, title = title, artist = artist, album = "Big Chair", albumArtist = "", track = track, disc = disc, seconds = seconds, suffix = "mp3", byteLength = 1, cover = null)
        val listed = listOf(
            song("1"),
            song("2", " shout ", artist = "tears for fears ", seconds = 395),
            song("3", seconds = 396),
            song("4", disc = 2),
            song("5", track = 2),
            song("6", "Shout (Live)"),
            song("7", artist = "Someone else"),
            song("8", seconds = 391),
        )
        // 2 is a copy of 1: case and spaces aside, and two seconds longer. 3 is three seconds
        // longer, so another recording. 8 is two seconds shorter than 1.
        assertEquals(listOf("1", "3", "4", "5", "6", "7"), distinctAlbumSongs(listed).map { it.id })
        assertEquals(emptyList(), distinctAlbumSongs(emptyList()))

        // A playlist is left as the server keeps it: a song twice in one is there twice on purpose.
        val twice = """{"subsonic-response":{"status":"ok","playlist":{"id":"pl-2","entry":[{"id":"s-1","title":"Shout","track":1,"duration":393},{"id":"s-2","title":"Mad World","track":2},{"id":"s-1","title":"Shout","track":1,"duration":393}]}}}""".toByteArray()
        assertEquals(listOf("s-1", "s-2", "s-1"), parseServerPlaylist(twice).get().map { it.id })
    }

    @Test fun testASearchFindsArtistsAlbumsAndSongs() {
        val answer = """
        {"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{
          "artist":[{"id":"ar-1","name":"Night Ferry","albumCount":3}],
          "album":[{"id":"al-1","name":"Night Bus","artist":"Ana Reis","year":2021,"songCount":9,"coverArt":"al-1"}],
          "song":[
            {"id":"s1","title":"Nightfall","artist":"Ana Reis","album":"Night Bus","track":2,"duration":201,"suffix":"flac","isDir":false},
            {"id":"s2","title":"Nightfall","artist":"Ana Reis","album":"Night Bus","track":2,"duration":202,"suffix":"mp3","isDir":false},
            {"id":"d1","title":"A folder","isDir":true}]}}}
        """.trimIndent().toByteArray()
        val found = parseServerSearch(answer).get()
        assertEquals(listOf(ServerArtist(id = "ar-1", name = "Night Ferry", albumCount = 3)), found.artists)
        assertEquals(listOf("Night Bus"), found.albums.map { it.name })
        assertEquals(listOf("s1"), found.songs.map { it.id }, "the copy is not listed again, and a folder is no song")
        // With nothing found, Navidrome leaves all three out.
        assertEquals(ServerFinds(), parseServerSearch("""{"subsonic-response":{"status":"ok","searchResult3":{}}}""".toByteArray()).get())
        assertEquals(ServerResult.Failure(ServerFailure.WrongPassword), parseServerSearch("""{"subsonic-response":{"status":"failed","error":{"code":40,"message":"no"}}}""".toByteArray()))
    }

    @Test fun testASongFromTheServerBecomesATrackAndAFiledPath() {
        val song = ServerSong(id = "s/../3", title = "Shout: 12\" Version / Edit", artist = "Tears for Fears", album = "..", albumArtist = "", track = 3, disc = 2, seconds = 393, suffix = "flac", byteLength = 49, cover = null)
        val track = assertNotNull(serverTrack(song))
        assertTrue(track.id.rawValue.startsWith("server-"))
        assertFalse(track.id.rawValue.contains("/"))
        assertEquals("Shout: 12\" Version / Edit", track.title)
        assertEquals(AudioFormat.flac, track.format)
        assertEquals(CollectionKind.owned, track.collection)
        // Nothing the server names can climb out of a folder or make one.
        val path = serverLibraryPath(song)
        assertEquals("Tears for Fears/Untitled/2-03 Shout- 12\" Version - Edit.flac", path)
        // Swift's split(separator:) leaves out empty pieces.
        val pieces = path.split("/").filter { it.isNotEmpty() }
        assertEquals(3, pieces.size)
        assertFalse(pieces.any { it == ".." || it == "." })
        val odd = ServerSong(id = "9", title = "", artist = "", album = " ", albumArtist = "Various Artists", track = 0, disc = 1, seconds = 0, suffix = "../sh", byteLength = 0, cover = null)
        assertEquals("Various Artists/Untitled/Untitled.sh", serverLibraryPath(odd))
        assertEquals("Various Artists/Untitled", serverTrack(odd)?.folder)
        // The same song is the same track every time, and two songs are two tracks.
        assertEquals(serverTrackID(song), serverTrackID(song))
        assertNotEquals(serverTrackID(song), serverTrackID(odd))
        val tags = serverTags(song)
        assertEquals(song.title, tags.title)
        assertEquals(3, tags.trackNumber)
        assertEquals(2, tags.disc)
        assertNull(tags.albumArtist)
        assertNull(serverTags(odd).trackNumber)
    }

    @Test fun testTheServerHasItsOwnPagesAndAHomeRowOnceSignedIn() {
        val track = sampleTrack(id = "a")
        fun home(settings: PlayerSettings): List<String> =
            menuRows(page = Page.Home(index = 0), tracks = listOf(track), collection = CollectionKind.owned, settings = settings).map { it.title }
        assertFalse(home(PlayerSettings()).contains("Music server"))
        assertEquals(listOf("Now Playing", "Music", "Audiobooks", "Podcasts", "Radio", "Music server", "Import", "Extras", "Settings"), home(PlayerSettings(server = true)))

        var state = NavigationState(surface = Surface.player, page = Page.Home(index = 5), collection = CollectionKind.owned, selectedTrackID = track.id, settings = PlayerSettings(server = true))
        state = reduce(state, NavCommand.Select, listOf(track)).state
        assertEquals(Page.Server(ServerPlace.root, index = 0), state.page)
        assertEquals("Music server", state.page.title)
        val album = ServerPlace(kind = ServerPlace.Kind.album, id = "al-2", title = "Songs from the Big Chair")
        assertEquals("Songs from the Big Chair", Page.Server(album, index = 4).title)
        assertEquals(4, Page.Server(album, index = 4).index)
        assertEquals(Page.Server(album, index = 1), Page.Server(album, index = 4).replacingIndex(1))
        assertEquals("album/al-2", album.key)
        assertEquals(Page.Home(index = 5), reduce(state, NavCommand.Menu, listOf(track)).state.page)
        // The setting survives being saved, and an older save without it reads as signed out.
        val saved = runCatching { storedJson.encodeToString(PlayerSettings.serializer(), PlayerSettings(server = true)) }.getOrNull()
        assertEquals(true, saved?.let { runCatching { storedJson.decodeFromString(PlayerSettings.serializer(), it) }.getOrNull() }?.server)
        assertEquals(false, runCatching { storedJson.decodeFromString(PlayerSettings.serializer(), "{}") }.getOrNull()?.server)
    }

    // MARK: Radio

    @Test fun testStationsAreReadAsTheServerListsThem() {
        // What Navidrome 0.64.2 sends.
        val data = """
        {"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","internetRadioStations":{"internetRadioStation":[
          {"id":"5aRlM35","name":"Quiet FM","streamUrl":"https://radio.example.org/live.mp3","homePageUrl":"https://radio.example.org/","coverArt":""},
          {"id":7,"name":" ","streamUrl":" http://old.example.org:8000/stream ","coverArt":"ra-7"},
          {"id":"x","name":"No address"},
          {"name":"No id","streamUrl":"https://a.example/s"}
        ]}}}
        """.trimIndent().toByteArray()
        assertEquals(
            listOf(
                ServerStation(id = "5aRlM35", name = "Quiet FM", address = "https://radio.example.org/live.mp3"),
                ServerStation(id = "7", name = "old.example.org", address = "http://old.example.org:8000/stream", cover = "ra-7"),
                ServerStation(id = "https://a.example/s", name = "No id", address = "https://a.example/s"),
            ),
            parseServerStations(data).get(),
        )
        assertEquals(emptyList(), parseServerStations("""{"subsonic-response":{"status":"ok","internetRadioStations":{}}}""".toByteArray()).get())
        assertFails { parseServerStations("""{"subsonic-response":{"status":"failed","error":{"code":50,"message":"no"}}}""".toByteArray()).get() }
        val place = ServerPlace(kind = ServerPlace.Kind.radio, title = "Radio")
        assertEquals(place, storedJson.decodeFromString(ServerPlace.serializer(), storedJson.encodeToString(ServerPlace.serializer(), place)))
    }

    @Test fun testAStationIsOnlyAskedOverHTTPS() {
        fun tried(address: String): List<String> = stationAddresses(address)
        assertEquals(listOf("https://radio.example.org/live.mp3?x=1"), tried("https://radio.example.org/live.mp3?x=1#top"))
        assertEquals(listOf("https://radio.example.org/live"), tried("http://radio.example.org/live"))
        assertEquals(listOf("https://radio.example.org/live"), tried("http://radio.example.org:80/live"))
        assertEquals(listOf("https://radio.example.org:8000/;stream.mp3", "https://radio.example.org/;stream.mp3"), tried("http://radio.example.org:8000/;stream.mp3"))
        assertEquals("https://radio.example.org:8000/live", tried("icy://radio.example.org:8000/live").firstOrNull())
        // Typed in capitals, as a scheme may be. The app reads a station's list only at an https address.
        assertEquals(listOf("https://radio.example.org/live.pls"), tried("HTTPS://radio.example.org/live.pls"))
        assertEquals(listOf("https://radio.example.org/live"), tried("HTTP://radio.example.org/live"))
        for (odd in listOf("", "radio.example.org/live", "file:///etc/passwd", "ftp://a.example/x", "rtmp://a.example/x", "https://", "javascript:alert(1)")) {
            assertEquals(emptyList(), tried(odd), odd)
        }
        for (address in listOf("http://a.example:8000/x", "https://b.example/y", "HTTPS://c.example/z", "Http://d.example:8000/w")) {
            assertTrue(stationAddresses(address).all { URI(it).scheme == "https" })
        }
        assertTrue(ServerStation(id = "a", name = "A", address = "http://a.example/x").isPlain)
        assertFalse(ServerStation(id = "a", name = "A", address = "https://a.example/x").isPlain)
    }

    @Test fun testListsThatNameAStreamAreRead() {
        assertEquals(listOf("https://a.example/1", "http://b.example:8000/2"), parseStationList("[playlist]\r\nNumberOfEntries=2\r\nFile1=https://a.example/1\r\nTitle1=One\r\nFile2=http://b.example:8000/2\r\nLength1=-1\r\n".toByteArray()))
        assertEquals(listOf("https://a.example/1"), parseStationList("#EXTM3U\n#EXTINF:-1,One\nhttps://a.example/1\n\nhttps://a.example/1\nnot an address\n".toByteArray()))
        assertEquals(listOf("https://a.example/1?a=1&b=2"), parseStationList("""<playlist><trackList><track><location>https://a.example/1?a=1&amp;b=2</location></track></trackList></playlist>""".toByteArray()))
        assertEquals(listOf("http://a.example/1"), parseStationList("""<asx version="3.0"><entry><REF HREF="http://a.example/1" /></entry></asx>""".toByteArray()))
        // An HLS list is the stream.
        assertEquals(emptyList(), parseStationList("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nhttps://a.example/low.m3u8\n".toByteArray()))
        assertEquals(emptyList(), parseStationList("File1=file:///etc/passwd\njavascript:alert(1)".toByteArray()))
        assertEquals(emptyList(), parseStationList(ByteArray(0)))
        assertEquals(8, parseStationList((0 until 50).joinToString("\n") { "https://a.example/$it" }.toByteArray()).size)
        for ((address, type, list) in listOf<Triple<String, String?, Boolean>>(
            Triple("https://a.example/x.pls", null, true), Triple("https://a.example/x.M3U", null, true), Triple("https://a.example/x.m3u8", "application/vnd.apple.mpegurl", false),
            Triple("https://a.example/x", "audio/x-scpls; charset=utf-8", true), Triple("https://a.example/x", "audio/x-mpegurl", true), Triple("https://a.example/x", "audio/mpeg", false),
        )) {
            assertEquals(list, isStationList(address, contentType = type), address)
        }
    }

    @Test fun testAStationPlaysOverHTTPSAndIsNotASongFromTheServer() {
        val station = ServerStation(id = "a/../b", name = "Quiet FM", address = "https://radio.example.org/live.mp3")
        val track = assertNotNull(stationTrack(station))
        assertTrue(track.id.isRadio)
        assertFalse(track.id.isFromServer)
        assertFalse(track.id.rawValue.contains("/"))
        assertEquals("Quiet FM", track.title)
        assertEquals("radio.example.org", track.album)
        val engine = ManualEngine()
        val controller = PlaybackController(engine = engine)
        assertEquals(
            PlaybackRefusal.NotLocal,
            assertFailsWith<PlaybackRefusal> { controller.play(track, url = "http://radio.example.org/live.mp3", collection = CollectionKind.owned) },
        )
        controller.play(track, url = station.address, collection = CollectionKind.owned)
        assertEquals(track.id, controller.track?.id)
        assertTrue(engine.isPlaying)
        assertNotEquals(track.id, stationTrack(ServerStation(id = "c", name = "C", address = "https://c.example"))?.id)
    }
}
