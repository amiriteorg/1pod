package app.onepod.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/SongMenuTests.swift. Swift's private
// `id(_:)` is the shared `id` in Support.kt.

class SongMenuTests {
    // MARK: Playlists the listener makes

    // UserPlaylists is a value whose changes return the new value, so each Swift `mutating` call
    // here is an assignment back to `lists`.
    @Test fun testPlaylistsAreMadeFilledRenamedAndKept() {
        var lists = UserPlaylists()
        val (afterFirst, first) = lists.create(id = "p1")
        lists = afterFirst
        val (afterSecond, second) = lists.create(id = "p2")
        lists = afterSecond
        assertEquals(listOf("Playlist 1", "Playlist 2"), listOf(first.name, second.name))
        lists = lists.add(listOf(id("a"), id("b"), id("a")), playlist = "p1")
        assertEquals(listOf("a", "b", "a"), lists.list("p1")?.trackIDs?.map { it.rawValue }, "a song can be in a playlist twice")
        lists = lists.remove(place = 2, playlist = "p1")
        assertEquals(listOf("a", "b"), lists.list("p1")?.items)
        lists = lists.rename("p2", name = "  Road trip ")
        lists = lists.rename("p1", name = "   ")
        assertEquals(listOf("Playlist 1", "Road trip"), lists.sorted.map { it.name }, "a blank name is not taken")
        lists = lists.delete("p2")
        assertEquals(listOf("p1"), lists.lists.map { it.id })
        val (afterThird, third) = lists.create(id = "p3")
        lists = afterThird
        assertEquals("Playlist 2", third.name, "a freed name is used again")

        lists = lists.addToOnTheGo(listOf(id("c"), id("d")))
        lists = lists.remove(place = 0, playlist = null)
        assertEquals(listOf("d"), lists.onTheGo)
        val (afterSave, savedOrNull) = lists.saveOnTheGo(id = "otg")
        lists = afterSave
        val saved = assertNotNull(savedOrNull)
        assertEquals("On-The-Go 1", saved.name)
        assertEquals(listOf("d"), saved.items)
        assertTrue(lists.onTheGo.isEmpty(), "saving empties On-The-Go")
        val (afterEmptySave, none) = lists.saveOnTheGo()
        lists = afterEmptySave
        assertNull(none, "an empty On-The-Go is not saved")

        lists = lists.addToOnTheGo(listOf(id("a")))
        lists = lists.forget(setOf(id("a")))
        assertEquals(listOf("b"), lists.list("p1")?.items, "a deleted song leaves every playlist")
        assertTrue(lists.onTheGo.isEmpty())

        val data = storedJson.encodeToString(UserPlaylists.serializer(), lists)
        assertEquals(lists, storedJson.decodeFromString(UserPlaylists.serializer(), data))
        assertEquals(UserPlaylists(), storedJson.decodeFromString(UserPlaylists.serializer(), "{}"))
    }

    // MARK: Deleting from the phone

    @Test fun testASongDeletedFromThePhoneIsGoneWithItsFileAndCover() {
        val root = Fixture.makeRoot()
        try {
            val store = LibraryStore(root)
            store.import(
                listOf(
                    ImportSource(relativePath = "Rips/glass.mp3", modifiedAtMillis = 1, file = File(Fixture.audio, "glass.mp3")),
                    ImportSource(relativePath = "Rips/orbit.flac", modifiedAtMillis = 2, file = File(Fixture.audio, "orbit.flac")),
                ),
            )
            val tracks = store.ownedTracks()
            val glass = assertNotNull(tracks.firstOrNull { it.format == AudioFormat.mp3 })
            val file = store.fileURL(glass.id)
            assertTrue(file.exists())

            assertEquals(listOf(glass.id), store.delete(listOf(glass.id, id("not-there"))))
            assertFalse(file.exists(), "the file is gone")
            assertEquals(listOf(AudioFormat.flac), store.ownedTracks().map { it.format })
            assertNull(store.hasArtwork(glass.id), "and so is anything kept about its cover")
            store.close()

            // A file nothing refers to, as a delete that stopped halfway leaves, is cleared on opening.
            val orphan = File(root, "owned/left-behind.mp3")
            orphan.writeBytes("x".toByteArray(Charsets.UTF_8))
            val reopened = LibraryStore(root)
            assertFalse(orphan.exists())
            val kept = assertNotNull(reopened.ownedTracks().firstOrNull())
            assertTrue(reopened.fileURL(kept.id).exists(), "a song still in the library keeps its file")
            reopened.close()
        } finally {
            root.deleteRecursively()
        }
    }

    // MARK: Holding the center

    @Test fun testHoldingTheCenterOpensWhatCanBeDoneWithASongOrAnAlbum() {
        val tracks = listOf(sampleTrack(id = "a", title = "A", album = "One"), sampleTrack(id = "b", title = "B", album = "Two"))
        val album = groupAlbums(tracks)[0]
        var state = NavigationState(surface = Surface.player, page = Page.Album(album.key, index = 0), collection = CollectionKind.owned, selectedTrackID = tracks[0].id)

        var held = reduce(state, NavCommand.Hold, tracks)
        assertEquals(Page.SongMenu(id("a"), index = 0), held.state.page)
        assertEquals(Page.Album(album.key, index = 0), held.state.backStack.lastOrNull(), "MENU goes back to the album")
        assertNull(held.effect.transport, "holding plays nothing")

        state = state.copy(page = Page.Albums(index = 1))
        held = reduce(state, NavCommand.Hold, tracks)
        assertEquals(Page.AlbumMenu(groupAlbums(tracks)[1].key, index = 0), held.state.page)

        state = state.copy(page = Page.Shelf(index = 0))
        assertEquals(Page.AlbumMenu(album.key, index = 0), reduce(state, NavCommand.Hold, tracks).state.page)

        state = state.copy(page = Page.NowPlaying(seekMode = false))
        assertEquals(Page.SongMenu(id("a"), index = 0), reduce(state, NavCommand.Hold, tracks).state.page)

        state = state.copy(page = Page.Settings(index = 0))
        assertEquals(Page.Settings(index = 0), reduce(state, NavCommand.Hold, tracks).state.page, "held on a setting, nothing happens")

        var demo = state
        demo = demo.copy(collection = CollectionKind.demo)
        demo = demo.copy(page = Page.Songs(index = 0))
        assertEquals(Page.Songs(index = 0), reduce(demo, NavCommand.Hold, tracks).state.page, "the demo songs are not the listener's to change")

        assertTrue(menuRows(page = Page.SongMenu(id("a"), index = 0), tracks = tracks, collection = CollectionKind.owned, settings = PlayerSettings()).isEmpty(), "the app supplies its rows")
    }
}
