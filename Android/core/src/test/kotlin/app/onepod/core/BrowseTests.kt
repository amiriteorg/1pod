package app.onepod.core

import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/BrowseTests.swift.

class BrowseTests {
    // MARK: Genre and compilation in tags

    @Test fun testGenresAreReadTheWayTaggersWriteThem() {
        assertEquals("Rock", cleanGenre("Rock"))
        assertEquals("Rock", cleanGenre("(17)"))
        assertEquals("Rock", cleanGenre("17"))
        assertEquals("Classic", cleanGenre("(17)Classic"), "the name after the number is the one meant")
        assertEquals("Pop", cleanGenre("(13)(17)"))
        assertEquals("Indie", cleanGenre("Indie\u0000Folk"), "several genres: the first")
        assertEquals("Jazz", cleanGenre(" Jazz ; Soul"))
        assertEquals("Remix", cleanGenre("RX"))
        assertEquals("Cover", cleanGenre("(CR)"))
        assertEquals("R&B/Soul", cleanGenre("R&B/Soul"), "a slash is part of a genre's name")
        assertNull(cleanGenre("  "))
        assertNull(cleanGenre("(255)"), "a number past the list is no genre")
    }

    private fun frame(id: String, text: String): ByteArray {
        val body = byteArrayOf(3) + text.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        val size = body.size
        val header = id.toByteArray(Charsets.UTF_8) + byteArrayOf(
            (size ushr 24).toByte(), ((size shr 16) and 0xFF).toByte(), ((size shr 8) and 0xFF).toByte(), (size and 0xFF).toByte(), 0, 0,
        )
        return header + body
    }

    private fun id3(frames: ByteArray, version: Int = 3): ByteArray {
        val size = frames.size
        val synchsafe = byteArrayOf(((size shr 21) and 0x7F).toByte(), ((size shr 14) and 0x7F).toByte(), ((size shr 7) and 0x7F).toByte(), (size and 0x7F).toByte())
        return "ID3".toByteArray(Charsets.UTF_8) + byteArrayOf(version.toByte(), 0, 0) + synchsafe + frames
    }

    @Test fun testGenreAndCompilationComeFromID3VorbisAndTheOldTag() {
        val tagged = readTags(prefix = id3(frame("TIT2", "Song") + frame("TCON", "(17)") + frame("TCMP", "1")))
        assertEquals("Rock", tagged.genre)
        assertEquals(true, tagged.compilation)

        val plain = readTags(prefix = id3(frame("TIT2", "Song") + frame("TCON", "Trip-Hop")))
        assertEquals("Trip-Hop", plain.genre)
        assertNull(plain.compilation)

        // ID3v1 at the end of a file: the genre is its last byte.
        var old = ByteArray(4096)
        var tail = "TAG".toByteArray(Charsets.UTF_8) + "Old Song".toByteArray(Charsets.UTF_8) + ByteArray(22)
        tail += ByteArray(30) + ByteArray(30) + ByteArray(4) + ByteArray(30)
        tail += byteArrayOf(13)
        assertEquals(128, tail.size)
        old += tail
        assertEquals("Pop", readTags(prefix = old).genre)

        // FLAC with a Vorbis comment.
        fun le32(value: Int): ByteArray = byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte(), ((value shr 16) and 0xFF).toByte(), ((value shr 24) and 0xFF).toByte())
        val comments = listOf("TITLE=Flac Song", "GENRE=Jazz", "COMPILATION=1")
        val vorbis = ByteArrayOutputStream()
        vorbis.write(le32(6) + "vendor".toByteArray(Charsets.UTF_8) + le32(comments.size))
        for (comment in comments) vorbis.write(le32(comment.toByteArray(Charsets.UTF_8).size) + comment.toByteArray(Charsets.UTF_8))
        val vorbisBytes = vorbis.toByteArray()
        var flac = "fLaC".toByteArray(Charsets.UTF_8)
        flac += byteArrayOf(0, 0, 0, 34) + ByteArray(34)
        flac += byteArrayOf(0x84.toByte(), ((vorbisBytes.size shr 16) and 0xFF).toByte(), ((vorbisBytes.size shr 8) and 0xFF).toByte(), (vorbisBytes.size and 0xFF).toByte()) + vorbisBytes
        val read = readTags(prefix = flac)
        assertEquals("Flac Song", read.title)
        assertEquals("Jazz", read.genre)
        assertEquals(true, read.compilation)

        val described = describeTrack(relativePath = "A/b.flac", tags = read)
        assertEquals("Jazz", described.genre)
        assertTrue(described.compilation)
    }

    // MARK: A library from before genres were kept

    @Test fun testALibraryFromBeforeGenresOpensAndReadsThemOnce() {
        val root = Fixture.makeRoot()
        try {
            File(root, "owned").mkdirs()
            File(root, "owned/old.mp3").writeBytes("audio".toByteArray(Charsets.UTF_8))
            // The tables as version 1.2.1 left them.
            val old = SQL(File(root, "index.sqlite").path)
            old.execute(
                """
                CREATE TABLE tracks (
                  id TEXT PRIMARY KEY NOT NULL, relative_path TEXT NOT NULL, byte_length INTEGER NOT NULL,
                  modified_millis INTEGER NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL,
                  album_artist TEXT NOT NULL, disc INTEGER NOT NULL, track_number INTEGER NOT NULL, format TEXT NOT NULL,
                  stored_name TEXT NOT NULL, pending_partial TEXT, added_at INTEGER NOT NULL
                );
                CREATE TABLE meta (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL);
                INSERT INTO meta(key, value) VALUES('schema', '1'), ('art_reader', '3');
                INSERT INTO tracks VALUES('old-1', 'Rips/old.mp3', 5, 1, 'Old Song', 'Old Band', 'Old Album', '', 1, 1, 'mp3', 'owned/old.mp3', NULL, 1);
                """.trimIndent(),
            )
            old.close()

            val store = LibraryStore(root)
            val before = store.ownedTracks()
            assertEquals(listOf("Old Song"), before.map { it.title }, "the library opens with its songs")
            assertEquals("", before.firstOrNull()?.genre)
            assertEquals(listOf("old-1"), store.detailsBacklog().map { it.id.rawValue }, "its songs are read once for genre")

            assertTrue(store.settle(AudioTags(genre = "(17)", compilation = true), id("old-1")))
            val after = store.ownedTracks()
            assertEquals("Rock", after.firstOrNull()?.genre)
            assertEquals(true, after.firstOrNull()?.compilation)
            assertEquals("Old Song", after.firstOrNull()?.title, "a name the tags gave is kept")
            assertTrue(store.detailsBacklog().isEmpty())
            // Read again later, a genre already found is not changed.
            assertFalse(store.settle(AudioTags(genre = "Pop"), id("old-1")))
            store.close()

            val reopened = LibraryStore(root)
            assertEquals("Rock", reopened.ownedTracks().firstOrNull()?.genre)
            assertTrue(reopened.detailsBacklog().isEmpty())
            reopened.close()
        } finally {
            root.deleteRecursively()
        }
    }

    // MARK: Browsing

    private fun song(
        id: String,
        title: String,
        album: String = "Album",
        artist: String = "Artist",
        albumArtist: String? = null,
        genre: String = "",
        compilation: Boolean = false,
        path: String? = null,
        folder: String = "Album",
    ): Track {
        var track = sampleTrack(id = id, title = title, album = album, artist = artist, folder = folder)
        track = track.copy(albumArtist = albumArtist ?: artist, genre = genre, compilation = compilation)
        if (path != null) track = track.copy(relativePath = path)
        return track
    }

    @Test fun testSongsArtistsAndAlbumsReadAToZ() {
        val tracks = listOf(
            song("1", "Track 10", album = "Zebra", artist = "The Zombies"),
            song("2", "Track 2", album = "apple", artist = "Abba"),
            song("3", "The Ocean", album = "The Beach", artist = "Étienne"),
            song("4", "an Angel", album = "Middle", artist = "Abba"),
        )
        val index = LibraryIndex(tracks)
        assertEquals(listOf("an Angel", "The Ocean", "Track 2", "Track 10"), index.songs.map { it.title }, "without The or An, numbers by value")
        assertEquals(listOf("Abba", "Étienne", "The Zombies"), index.artists, "each once; The is passed over, accents too")
        assertEquals(listOf("apple", "The Beach", "Middle", "Zebra"), index.albums.map { it.title })

        val rows = menuRows(page = Page.Songs(index = 0), tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings())
        assertEquals(index.songs.map { it.title }, rows.map { it.title })
        assertEquals(index.songs.map { it.title }, listedTracks(Page.Songs(index = 0), tracks).map { it.title }, "a song chosen there plays on A to Z")
        assertEquals("Abba", menuRows(page = Page.Albums(index = 0), tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings()).firstOrNull()?.hint)
    }

    @Test fun testGenresCompilationsAndFoldersHaveTheirOwnPages() {
        val tracks = listOf(
            song("1", "Shout", album = "Big Chair", artist = "Tears for Fears", genre = "Rock"),
            song("2", "Mad World", album = "The Hurting", artist = "Tears for Fears", genre = "rock"),
            song("3", "So What", album = "Kind of Blue", artist = "Miles Davis", genre = "Jazz"),
            song("4", "Hits One", album = "Now 50", artist = "Someone", albumArtist = "Various Artists"),
            song("5", "Marked", album = "Mixed", artist = "Another", compilation = true),
            song("6", "Ten", path = "Rips/10 Ten.mp3", folder = "Rips"),
            song("7", "Two", path = "Rips/2 Two.mp3", folder = "Rips"),
        )
        val index = LibraryIndex(tracks)
        assertEquals(listOf("Jazz", "Rock"), index.genres, "Rock and rock are one genre")
        assertEquals(listOf("Mad World", "Shout"), index.songsInGenre("ROCK").map { it.title })
        assertEquals(listOf("Big Chair", "The Hurting"), index.albumsInGenre("Rock").map { it.title })
        assertEquals(listOf("Mixed", "Now 50"), index.compilations.map { it.title })
        assertEquals(listOf("Two", "Ten"), index.songsInFolder("Rips").map { it.title }, "2 before 10")

        val music = menuRows(page = Page.Music(index = 0), tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings())
        assertEquals(listOf("Album Shelf", "Playlists", "Artists", "Albums", "Compilations", "Songs", "Genres", "Folders", "Search", "Shuffle Songs"), music.map { it.title })
        val bare = menuRows(page = Page.Music(index = 0), tracks = listOf(song("8", "Plain")), collection = CollectionKind.owned, settings = PlayerSettings())
        assertFalse(bare.any { it.title == "Genres" || it.title == "Compilations" }, "no empty pages")

        var state = NavigationState(surface = Surface.player, page = Page.Music(index = 6), collection = CollectionKind.owned, selectedTrackID = tracks[0].id)
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(Page.Genres(index = 0), state.page)
        state = reduce(state, NavCommand.Wheel(1), tracks).state
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(Page.Genre("Rock", index = 0), state.page)
        assertEquals(listOf("All songs", "Big Chair", "The Hurting"), menuRows(page = state.page, tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings()).map { it.title })
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(Page.GenreSongs("Rock", index = 0), state.page)
        val played = reduce(state, NavCommand.Select, tracks)
        assertEquals(TransportRequest.Play(id("2")), played.effect.transport)
        assertEquals(listOf("Mad World", "Shout"), listedTracks(state.page, tracks).map { it.title })

        // After an import, MENU goes back to Music with Songs highlighted, wherever Songs now is.
        val imported = reduce(NavigationState(surface = Surface.player, page = Page.ImportMusic(index = 0), collection = CollectionKind.demo, selectedTrackID = null), NavCommand.ImportFinished(added = 3, loaded = null), tracks)
        assertEquals(Page.Music(index = 5), imported.state.backStack.lastOrNull())
    }

    @Test fun testANameInAnotherUnicodeFormIsTheSameName() {
        // "é" as one scalar, and as "e" followed by a combining accent: the same text to Swift.
        val artist = "Beyonc\u00E9"
        val decomposed = "Beyonce\u0301"
        val album = "D\u00E9j\u00E0 Vu"
        val albumDecomposed = "De\u0301ja\u0300 Vu"
        val genre = "\u00C9lectro"
        val genreDecomposed = "E\u0301lectro"
        val folder = "\u00C9t\u00E9"
        val folderDecomposed = "E\u0301te\u0301"
        val tracks = listOf(
            song("1", "Halo", album = album, artist = artist, genre = genre, folder = folder),
            song("2", "Irreplaceable", album = albumDecomposed, artist = decomposed, genre = genreDecomposed, folder = folderDecomposed),
            song("3", "Single Ladies", album = "Other", artist = decomposed, genre = genre, folder = folder),
        )
        val albums = groupAlbums(tracks)
        assertEquals(listOf(album, "Other"), albums.map { it.title }, "one album, under the first spelling")
        assertEquals(listOf("Halo", "Irreplaceable"), albums.first().tracks.map { it.title })
        val index = LibraryIndex(tracks)
        assertEquals(listOf(artist), index.artists)
        assertEquals(listOf(genre), index.genres)
        assertEquals(3, index.songsInGenre(genreDecomposed).size)
        assertEquals(2, index.albumsInGenre(genreDecomposed).size)
        assertEquals(listOf(folder), index.folders)
        assertEquals(3, index.songsInFolder(folderDecomposed).size)
        for (name in listOf(artist, decomposed)) {
            val rows = menuRows(page = Page.Artist(name, index = 0), tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings())
            assertEquals(listOf(album, "Other", "All songs", "About this artist"), rows.map { it.title })
            assertEquals(3, listedTracks(Page.ArtistSongs(name, index = 0), tracks).size)
        }
        assertEquals(2, listedTracks(Page.Album(AlbumKey(artist = decomposed, title = albumDecomposed), index = 0), tracks).size)
        // Shuffled by album, the album's songs stay together.
        val order = playOrder(tracks, from = 0, shuffle = ShuffleMode.albums).tracks.map { it.title }
        assertEquals(1, kotlin.math.abs(order.indexOf("Halo") - order.indexOf("Irreplaceable")))
    }

    @Test fun testNamesInOtherScriptsSortAsFoundationFoldsThem() {
        // Accents come off Latin letters, but a voiced kana keeps its mark and a Hangul syllable
        // stays whole. Case folds fully.
        assertEquals("olfarben", sortName("The \u00D6lfarben"))
        assertEquals("o", sortName("\u00D6"))
        assertEquals("strasse", sortName("Stra\u00DFe"))
        assertEquals("\u304C\u3063\u3053\u3046", sortName("\u304C\u3063\u3053\u3046"), "がっこう")
        assertEquals("\u30D1\u30F3", sortName("\u30D1\u30F3"), "パン")
        assertEquals("\uD55C\uAD6D", sortName("\uD55C\uAD6D"), "한국")
        assertEquals("\uD83D\uDE00 smile", sortName("\uD83D\uDE00 Smile"))
        // Keys compare by Unicode scalar: past U+FFFF, an emoji comes after a fullwidth letter.
        val names = listOf("\uD83D\uDE00 Smile", "\uFF3A", "\u304C\u3063\u3053\u3046", "\u304B\u3063\u3053\u3046", "\u3071\u3093",
            "\u306F\u306A", "\u3070\u3089", "\uD55C\uAE00", "\uAC00\uBC29", "\uD55C\uAD6D", "Oslo", "\u00D6lfarben", "Zebra", "\u00D6")
        assertEquals(
            listOf("\u00D6", "\u00D6lfarben", "Oslo", "Zebra", "\u304B\u3063\u3053\u3046", "\u304C\u3063\u3053\u3046",
                "\u306F\u306A", "\u3070\u3089", "\u3071\u3093", "\uAC00\uBC29", "\uD55C\uAD6D", "\uD55C\uAE00", "\uFF3A", "\uD83D\uDE00 Smile"),
            sortedByName(names) { it },
        )
    }

    @Test fun testTheIndexIsKeptWhileTheSameListIsAskedAbout() {
        val tracks = (0 until 2000).map { song("s$it", "Song $it") }
        val first = LibraryIndex.of(tracks)
        val started = System.nanoTime()
        repeat(200) { LibraryIndex.of(tracks) }
        assertTrue((System.nanoTime() - started) / 1e9 < 0.05, "asked again about the same list, nothing is sorted again")
        assertEquals(first.songs.size, LibraryIndex.of(tracks).songs.size)
        val changed = tracks.toMutableList()
        changed[0] = changed[0].copy(title = "Aardvark")
        assertEquals("Aardvark", LibraryIndex.of(changed).songs.firstOrNull()?.title, "a changed list is sorted afresh")
    }
}

class RecentItemsTests {
    @Test fun testTheLastUsedAreKeptAndTheLeastRecentlyUsedGoFirst() {
        val recent = RecentItems<Int>(capacity = 3)
        recent.set(1, "a")
        recent.set(2, "b")
        recent.set(3, "c")
        assertEquals(1, recent.value("a"), "using one makes it the newest")
        recent.set(4, "d")
        assertNull(recent.value("b"), "the least recently used went")
        assertEquals(listOf<Int?>(1, 3, 4), listOf(recent.value("a"), recent.value("c"), recent.value("d")))
        recent.set(5, "c")
        assertEquals(3, recent.count, "setting one again does not add a second")
        assertEquals(5, recent.value("c"))
        recent.remove("c")
        assertNull(recent.value("c"), "one taken out is gone")
        recent.set(6, "e")
        assertEquals(listOf<Int?>(1, 4, 6), listOf(recent.value("a"), recent.value("d"), recent.value("e")), "and leaves its place to another")
        recent.removeAll()
        assertEquals(0, recent.count)
        assertEquals(1, RecentItems<Int>(capacity = 0).capacity)
    }
}

class SongCopiesTests {
    private fun copy(
        id: String, title: String = "Shout", number: Int = 1, format: AudioFormat = AudioFormat.mp3, bytes: Long = 10,
        available: Boolean = true, album: String = "Big Chair", artist: String = "Tears for Fears", albumArtist: String = "",
    ) = Track(
        id = TrackID.of(id)!!, collection = CollectionKind.owned, relativePath = "$album/$id.${format.rawValue}", byteLength = bytes,
        modifiedAtMillis = 1, title = title, artist = artist, album = album, albumArtist = albumArtist, disc = 1,
        trackNumber = number, format = format, folder = album, available = available,
    )

    @Test fun testASongHeldMoreThanOnceIsListedOnce() {
        // In the order the library added them, then the phone's own library.
        val tracks = listOf(
            copy("mp3"),
            copy("mad", "Mad World", number = 2),
            copy("flac", "SHOUT", format = AudioFormat.flac),
            copy("mp3-again", "shout"),
            copy("phone-1", "Shout", format = AudioFormat.m4a, bytes = 0),
        )
        assertEquals(listOf("mad", "flac"), withoutCopies(tracks).map { it.id.rawValue }, "the lossless file stays, where it was")
        assertEquals(listOf("mp3", "mp3-again", "phone-1"), songCopies(tracks).map { it.id.rawValue })

        // The app's own file before the phone's library; of two alike, the one added first.
        assertEquals(listOf("a"), withoutCopies(listOf(copy("phone-2", bytes = 0), copy("a"), copy("b"))).map { it.id.rawValue })
        assertEquals(listOf("phone-3"), withoutCopies(listOf(copy("phone-3", bytes = 0), copy("phone-4", "shout", bytes = 0))).map { it.id.rawValue })
        // A copy that can play before one whose file is gone.
        assertEquals(listOf("here"), withoutCopies(listOf(copy("gone", format = AudioFormat.flac, available = false), copy("here"))).map { it.id.rawValue })
        for (lossless in listOf(AudioFormat.wav, AudioFormat.aiff, AudioFormat.aif, AudioFormat.alac)) {
            assertEquals(listOf("whole"), withoutCopies(listOf(copy("lossy", format = AudioFormat.m4a), copy("whole", format = lossless))).map { it.id.rawValue }, lossless.rawValue)
        }
    }

    @Test fun testOnlyTheSameSongOnTheSameAlbumIsACopy() {
        val tracks = listOf(
            copy("1"),
            copy("2", number = 2),
            copy("3", album = "Live"),
            copy("4", "Shout (Live)"),
            copy("5", albumArtist = "Various Artists"),
            copy("6", artist = "Someone else"),
        )
        assertEquals(tracks, withoutCopies(tracks))
        assertTrue(songCopies(tracks).isEmpty())
        // With no number, the size has to match too.
        val unnumbered = listOf(copy("x", number = 0, bytes = 10), copy("y", number = 0, bytes = 11), copy("z", number = 0, bytes = 10))
        assertEquals(listOf("x", "y"), withoutCopies(unnumbered).map { it.id.rawValue })
        // The album artist, where there is one, is the artist songs are grouped by.
        assertEquals(listOf("p"), withoutCopies(listOf(copy("p", albumArtist = "Tears for Fears"), copy("q", artist = "TFF feat. Someone", albumArtist = "tears for fears"))).map { it.id.rawValue })
        // Parts of an audiobook can share a title, so books are left as they are.
        val book = listOf(copy("part-1", "Chapter", format = AudioFormat.m4b), copy("part-2", "Chapter", format = AudioFormat.m4b))
        assertEquals(book, withoutCopies(book))
    }

    /** Not a port: Swift compares Strings by canonical equivalence without being told to. */
    @Test fun testACopyIsKnownHoweverItsAccentsAreWritten() {
        // "é" as one character, as most taggers write it, and as "e" and an accent, as file names on a Mac have it.
        val composed = copy("composed", "Caf\u00E9", artist = "Beyonc\u00E9", album = "D\u00E9j\u00E0 vu")
        val decomposed = copy("decomposed", "Cafe\u0301", artist = "Beyonce\u0301", album = "De\u0301ja\u0300 vu")
        assertEquals(listOf("composed"), withoutCopies(listOf(composed, decomposed)).map { it.id.rawValue })
        assertEquals(listOf("composed", "decomposed"), SongCopies(listOf(composed, decomposed)).copies(decomposed).map { it.id.rawValue })
        // Another accent is another song.
        assertEquals(2, withoutCopies(listOf(composed, copy("other", "Caf\u00E8", artist = "Beyonc\u00E9", album = "D\u00E9j\u00E0 vu"))).size)
    }

    @Test fun testEveryCopyOfASongIsKnownWhicheverIsListed() {
        val tracks = listOf(
            copy("mp3"),
            copy("mad", "Mad World", number = 2),
            copy("flac", "SHOUT", format = AudioFormat.flac),
            copy("gone", available = false),
            copy("m4a", format = AudioFormat.m4a),
            copy("part-1", "Chapter", format = AudioFormat.m4b),
            copy("part-2", "Chapter", format = AudioFormat.m4b),
        )
        val copies = SongCopies(tracks)
        assertEquals(withoutCopies(tracks), copies.listed)
        assertEquals(listOf("mad", "flac", "part-1", "part-2"), copies.listed.map { it.id.rawValue })
        // Whichever copy is held, all of them are the song, the listed one first.
        for (held in listOf(tracks[0], tracks[2], tracks[3], tracks[4])) {
            assertEquals(listOf("flac", "mp3", "gone", "m4a"), copies.copies(held).map { it.id.rawValue }, held.id.rawValue)
        }
        assertEquals(listOf(tracks[1]), copies.copies(tracks[1]), "a song held once is itself alone")
        assertEquals(listOf(tracks[5]), copies.copies(tracks[5]), "parts of a book are not copies")
        val flac = tracks[2].id
        assertEquals(mapOf(tracks[0].id to flac, tracks[3].id to flac, tracks[4].id to flac), copies.listedAs)
        assertEquals(listOf(tracks[0]), SongCopies.none.copies(tracks[0]))
        assertTrue(SongCopies(listOf(tracks[1])).listedAs.isEmpty())
    }

    @Test fun testCopiesAreFoundQuicklyInALargeLibrary() {
        val tracks = mutableListOf<Track>()
        for (album in 0 until 1000) {
            for (number in 1..10) tracks.add(copy("a$album-$number", "Song $number", number = number, album = "Album $album"))
        }
        for (album in 0 until 100) {
            for (number in 1..10) tracks.add(copy("b$album-$number", "Song $number", number = number, format = AudioFormat.flac, album = "Album $album"))
        }
        val started = System.nanoTime()
        val listed = withoutCopies(tracks)
        val took = (System.nanoTime() - started) / 1e9
        assertEquals(10_000, listed.size)
        assertEquals(1_000, songCopies(tracks).size)
        assertTrue(took < 0.5, "11,000 tracks took $took seconds")
        println("withoutCopies: 11,000 tracks in ${"%.1f".format(took * 1000)} ms")
        val grouped = System.nanoTime()
        val copies = SongCopies(tracks)
        val groupedTook = (System.nanoTime() - grouped) / 1e9
        assertEquals(listed, copies.listed)
        assertEquals(1_000, copies.listedAs.size)
        assertTrue(groupedTook < 0.5, "SongCopies of 11,000 tracks took $groupedTook seconds")
        println("SongCopies: 11,000 tracks in ${"%.1f".format(groupedTook * 1000)} ms")
    }
}
