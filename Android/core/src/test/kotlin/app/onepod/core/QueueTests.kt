package app.onepod.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/QueueTests.swift.

/**
 * The same numbers every run, so a shuffled order can be checked. Swift's struct is passed
 * `inout`, so one generator's state runs on from call to call; here it is one object. Its
 * wrapping `&+` and `&*` are plain Long arithmetic, and `>>` on the unsigned bits is `ushr`.
 */
private class SeededNumbers(var state: Long) : RandomNumberGenerator {
    override fun next(): Long {
        state += 0x9E37_79B9_7F4A_7C15uL.toLong()
        var z = state
        z = (z xor (z ushr 30)) * 0xBF58_476D_1CE4_E5B9uL.toLong()
        z = (z xor (z ushr 27)) * 0x94D0_49BB_1331_11EBuL.toLong()
        return z xor (z ushr 31)
    }
}

class QueueTests {
    /** Swift's `URL(fileURLWithPath: "/tmp/<id>.mp3")`, as the address the engine is given. */
    private fun url(track: Track): String? = File("/tmp/${track.id.rawValue}.mp3").toPath().toUri().toString()

    @Test fun testShuffleAndRepeatAreKeptAndOldSettingsStillOpen() {
        val old = storedJson.decodeFromString<PlayerSettings>("{}")
        assertEquals(ShuffleMode.off, old.shuffle)
        assertEquals(RepeatMode.off, old.repeatMode)
        val chosen = PlayerSettings(shuffle = ShuffleMode.albums, repeatMode = RepeatMode.one)
        val saved = storedJson.encodeToString(chosen)
        assertTrue(saved.contains("\"repeat\":\"one\""))
        assertEquals(chosen, storedJson.decodeFromString<PlayerSettings>(saved))
    }

    @Test fun testAListPlaysInItsOrderOrShuffledFromTheChosenSong() {
        val list = (1..6).map { sampleTrack(id = "t$it", title = "T$it", album = if (it <= 3) "One" else "Two", number = it) }
        val rng = SeededNumbers(state = 7)

        val plain = playOrder(list, from = 2, shuffle = ShuffleMode.off, using = rng)
        assertEquals(list.map { it.id.rawValue }, plain.tracks.map { it.id.rawValue })
        assertEquals(2, plain.index)

        val songs = playOrder(list, from = 4, shuffle = ShuffleMode.songs, using = rng)
        assertEquals(0, songs.index)
        assertEquals("t5", songs.tracks.firstOrNull()?.id?.rawValue, "the chosen song plays first")
        assertEquals(list.map { it.id.rawValue }.toSet(), songs.tracks.map { it.id.rawValue }.toSet(), "every song once")
        assertEquals(list.size, songs.tracks.size)
        assertNotEquals(listOf("t5", "t1", "t2", "t3", "t4", "t6"), songs.tracks.map { it.id.rawValue }, "the rest is shuffled")

        val albums = (1..4).flatMap { album ->
            (1..3).map { sampleTrack(id = "a$album-$it", title = "S$it", album = "Album $album", number = it) }
        }
        val byAlbum = playOrder(albums, from = 4, shuffle = ShuffleMode.albums, using = rng)
        val ids = byAlbum.tracks.map { it.id.rawValue }
        assertEquals(listOf("a2-2", "a2-3"), ids.take(2), "the chosen album plays from the chosen song")
        assertEquals("a2-1", ids.lastOrNull(), "and its songs before that one come last")
        assertEquals(12, ids.size)
        // Each other album plays whole and in order.
        for (album in listOf(1, 3, 4)) {
            val start = ids.indexOf("a$album-1")
            assertEquals(listOf("a$album-1", "a$album-2", "a$album-3"), ids.subList(start, start + 3))
        }

        assertEquals(emptyList(), playOrder(emptyList(), from = 0, shuffle = ShuffleMode.songs, using = rng).tracks)
    }

    @Test fun testAListStopsGoesRoundOrRepeatsTheSongAtItsEnd() {
        val list = listOf("a", "b", "c").map { sampleTrack(id = it, title = it.uppercase()) }
        val engine = ManualEngine()
        val player = PlaybackController(engine)

        player.play(list[2], url = url(list[2])!!, collection = CollectionKind.owned, at = 2)
        player.advanceAfterEnd(tracks = list, url = ::url, repeatMode = RepeatMode.off)
        assertEquals("c", player.track?.id?.rawValue)
        assertFalse(engine.isPlaying, "with repeat off the list stops at its end")

        player.play(list[2], url = url(list[2])!!, collection = CollectionKind.owned, at = 2)
        player.advanceAfterEnd(tracks = list, url = ::url, repeatMode = RepeatMode.all)
        assertEquals("a", player.track?.id?.rawValue, "repeat all goes round to the start")
        assertEquals(0, player.listIndex)
        assertTrue(engine.isPlaying)

        engine.position = 29.0
        player.advanceAfterEnd(tracks = list, url = ::url, repeatMode = RepeatMode.one)
        assertEquals("a", player.track?.id?.rawValue, "repeat one plays the same song again")
        assertEquals(0.0, engine.position)
        assertTrue(engine.isPlaying)
    }

    @Test fun testASongListedTwiceIsPlayedTwiceAndTheListGoesOn() {
        // A B A C: after the second A comes C. Finding the song by its id went back to the first A.
        val a = sampleTrack(id = "a", title = "A")
        val b = sampleTrack(id = "b", title = "B")
        val c = sampleTrack(id = "c", title = "C")
        val list = listOf(a, b, a, c)
        val engine = ManualEngine()
        val player = PlaybackController(engine)
        player.play(a, url = url(a)!!, collection = CollectionKind.owned, at = 0)
        val heard = mutableListOf("a")
        repeat(3) {
            player.advanceAfterEnd(tracks = list, url = ::url)
            heard += player.track!!.id.rawValue
        }
        assertEquals(listOf("a", "b", "a", "c"), heard)
        assertEquals(3, player.listIndex)

        player.skip(delta = -1, tracks = list, url = ::url)
        assertEquals(2, player.listIndex, "previous goes back to the second A, not the first")
        player.skip(delta = 1, tracks = list, url = ::url)
        assertEquals("c", player.track?.id?.rawValue)
    }

    @Test fun testAPageListsTheSongsItPlaysThrough() {
        val first = sampleTrack(id = "1", title = "First", album = "Low Tide", artist = "Mira", number = 2)
        val opener = sampleTrack(id = "2", title = "Opener", album = "Low Tide", artist = "Mira", number = 1)
        val other = sampleTrack(id = "3", title = "Else", album = "High Tide", artist = "Mira", number = 1, folder = "High")
        val tracks = listOf(first, other, opener)
        val album = groupAlbums(tracks).first { it.title == "Low Tide" }
        assertEquals(listOf("Opener", "First"), listedTracks(Page.Album(album.key, index = 0), tracks).map { it.title }, "in the album's own order")
        assertEquals(3, listedTracks(Page.ArtistSongs("Mira", index = 0), tracks).size)
        assertEquals(emptyList(), listedTracks(Page.Artist("Mira", index = 0), tracks), "an artist with albums lists albums")
        assertEquals(listOf("Else"), listedTracks(Page.Folder("High", index = 0), tracks).map { it.title })
        assertEquals(emptyList(), listedTracks(Page.Home(index = 0), tracks))
    }

    @Test fun testShuffleAndRepeatAreSetInSettingsAndSongsCanBeShuffled() {
        val tracks = listOf(sampleTrack(id = "a"), sampleTrack(id = "b"))
        var state = NavigationState(surface = Surface.player, page = Page.Settings(index = 0), collection = CollectionKind.owned, selectedTrackID = tracks[0].id)
        val rows = menuRows(Page.Settings(index = 0), tracks, CollectionKind.owned, state.settings)
        assertEquals(listOf("Shuffle", "Repeat"), rows.take(2).map { it.title })
        assertEquals(listOf("Off", "Off"), rows.take(2).map { it.hint })
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(ShuffleMode.songs, state.settings.shuffle)
        state = reduce(state, NavCommand.Select, tracks).state
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(ShuffleMode.off, state.settings.shuffle, "Off, Songs, Albums, then Off again")
        state = state.copy(page = Page.Settings(index = 1))
        state = reduce(state, NavCommand.Select, tracks).state
        assertEquals(RepeatMode.one, state.settings.repeatMode)

        val music = menuRows(Page.Music(index = 0), tracks, CollectionKind.owned, state.settings)
        assertEquals("Shuffle Songs", music.lastOrNull()?.title)
        val onMusic = state.copy(page = Page.Music(index = music.size - 1))
        val step = reduce(onMusic, NavCommand.Select, tracks)
        assertEquals(TransportRequest.ShuffleAll, step.effect.transport)
        assertEquals(Page.NowPlaying(seekMode = false), step.state.page)
        assertNull(reduce(onMusic, NavCommand.Select, emptyList()).effect.transport, "nothing to shuffle, nothing plays")
    }

    @Test fun testWhatIsMadeReadyIsWhatPlaysNext() {
        val songs = (1..5).map { sampleTrack(id = "t$it", title = "T$it", number = it).copy(available = it != 3) }
        val list = songs + songs[0]
        // The file of the fourth cannot be found.
        val files = { track: Track -> if (track.id.rawValue == "t4") null else url(track) }
        for (mode in listOf(RepeatMode.off, RepeatMode.all, RepeatMode.one)) {
            for (start in listOf(0, 1, 4, 5)) {
                val engine = ManualEngine()
                val player = PlaybackController(engine)
                player.play(list[start], url = url(list[start])!!, collection = CollectionKind.owned, at = start)
                val ready = player.following(tracks = list, url = files, repeatMode = mode)
                player.advanceAfterEnd(tracks = list, url = files, repeatMode = mode)
                if (ready != null) {
                    assertEquals(ready, engine.loadedURL, "$mode from $start")
                    assertTrue(engine.isPlaying)
                } else {
                    assertEquals(url(list[start]), engine.loadedURL, "nothing else was to follow, $mode from $start")
                }
            }
        }
        // From the first: the second. From the second, past two that cannot play: the fifth.
        val player = PlaybackController(ManualEngine())
        assertNull(player.following(tracks = list, url = files), "nothing plays")
        player.play(list[1], url = url(list[1])!!, collection = CollectionKind.owned, at = 1)
        assertEquals(url(list[4]), player.following(tracks = list, url = files))
        assertNull(player.following(tracks = list, url = files, repeatMode = RepeatMode.one))
        assertNull(player.following(tracks = listOf(list[1]), url = files, repeatMode = RepeatMode.all), "one song going round")
        assertNull(player.following(tracks = emptyList(), url = files, repeatMode = RepeatMode.all))
    }

    @Test fun testTheListComesBackAfterTheAppWasClosed() {
        val songs = (1..5).map { sampleTrack(id = "t$it", title = "T$it", album = "One", number = it) }
        val library = songs.associateBy { it.id }
        val ids = songs.map { it.id }
        // Shuffled, and saved to a file and back.
        val playing = SavedQueue(tracks = listOf(ids[3], ids[0], ids[4]), source = listOf(ids[0], ids[3], ids[4]), index = 1)
        val saved = storedJson.decodeFromString<SavedQueue>(storedJson.encodeToString(playing))
        val back = assertNotNull(saved.restored(playing = ids[0], from = library))
        assertEquals(listOf(ids[3], ids[0], ids[4]), back.tracks.map { it.id })
        assertEquals(1, back.index)
        assertEquals(listOf(ids[0], ids[3], ids[4]), back.source?.map { it.id })

        // A song that is gone is left out, and the place moves with the one playing.
        val fewer = library - ids[3]
        val left = assertNotNull(saved.restored(playing = ids[0], from = fewer))
        assertEquals(listOf(ids[0], ids[4]), left.tracks.map { it.id })
        assertEquals(0, left.index)
        assertEquals(listOf(ids[0], ids[4]), left.source?.map { it.id })

        // The place was saved before the last skips: the song says where it is.
        assertEquals(2, saved.restored(playing = ids[4], from = library)?.index)
        // Something else was playing, or the song itself is gone.
        assertNull(saved.restored(playing = ids[1], from = library))
        assertNull(saved.restored(playing = ids[3], from = fewer))
    }

    @Test fun testASongListedTwiceComesBackAtItsPlace() {
        val songs = (1..3).map { sampleTrack(id = "t$it", title = "T$it", album = "One", number = it) }
        val library = songs.associateBy { it.id }
        val ids = songs.map { it.id }
        val saved = SavedQueue(tracks = listOf(ids[0], ids[1], ids[0], ids[2]), index = 2)
        assertEquals(2, saved.restored(playing = ids[0], from = library)?.index)
        val fewer = library - ids[1]
        assertEquals(1, saved.restored(playing = ids[0], from = fewer)?.index)
        assertNull(assertNotNull(saved.restored(playing = ids[0], from = library)).source)
    }
}
