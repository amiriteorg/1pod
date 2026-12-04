package app.onepod.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/MediaLibraryTests.swift. The iPhone's iTunes
// library is the phone's media store here: `phone-` ids, `content://media/` addresses, and copy
// protection from IS_DRM. The cloud and Apple Music cases have no counterpart and are left out;
// what they also checked about audiobooks is kept. The media store row tests are new.
class MediaLibraryTests {
    private fun phoneTrackID(id: Long, audiobook: Boolean = false): TrackID =
        mediaLibraryTrackID(id, audiobook) ?: error("No id for $id")

    @Test fun testCatalogKeepsOnlyPlayableUnprotectedMusicAndCountsSkipped() {
        val owned1 = MediaLibraryItem(
            persistentID = 81985529216486895,
            title = "  Shout  ",
            artist = "Tears for Fears",
            album = "Songs from the Big Chair",
            albumArtist = "Tears for Fears",
            disc = 1,
            trackNumber = 1,
            duration = 393.5,
            mimeType = "audio/mp4",
            displayName = "Shout.m4a",
            dateAddedMillis = 2_000,
        )
        val owned2 = MediaLibraryItem(
            persistentID = 42,
            title = "Everybody Wants to Rule the World",
            artist = "Tears for Fears",
            album = "Songs from the Big Chair",
            disc = 0,
            trackNumber = 3,
            duration = 251.0,
            mimeType = "audio/mpeg",
            displayName = "Everybody.mp3",
            dateAddedMillis = 1_000,
        )
        val duplicateOfOwned2 = MediaLibraryItem(
            persistentID = 42,
            title = "Duplicate",
            mimeType = "audio/mpeg",
            displayName = "Duplicate.mp3",
            dateAddedMillis = 3_000,
        )
        // A copy-protected file stays out of 1Pod even though the phone lists it.
        val protected = MediaLibraryItem(
            persistentID = 101,
            title = "Subscription Track",
            artist = "Artist",
            album = "Album",
            mimeType = "audio/mp4",
            displayName = "Subscription.m4a",
            isProtected = true,
        )
        // A format 1Pod does not play.
        val windowsMedia = MediaLibraryItem(persistentID = 102, title = "Old Rip", mimeType = "audio/x-ms-wma", displayName = "Old Rip.wma")
        // No usable id.
        val missingID = MediaLibraryItem(persistentID = 0, title = "Missing Id", mimeType = "audio/mpeg", displayName = "Missing.mp3")
        val podcast = MediaLibraryItem(
            persistentID = 200,
            title = "Podcast Episode",
            mimeType = "audio/mpeg",
            displayName = "Episode.mp3",
            isMusic = false,
        )

        val scan = buildMediaLibraryCatalog(listOf(owned1, owned2, duplicateOfOwned2, protected, windowsMedia, missingID, podcast))

        // Oldest-first by dateAddedMillis so Recently Added lists newest additions at the top.
        assertEquals(listOf("Everybody Wants to Rule the World", "Shout"), scan.tracks.map { it.title })
        assertEquals(listOf(AudioFormat.mp3, AudioFormat.m4a), scan.tracks.map { it.format })
        assertEquals(listOf(1, 1), scan.tracks.map { it.disc })
        assertEquals(listOf("Phone music", "Phone music"), scan.tracks.map { it.folder })
        assertEquals(listOf(CollectionKind.owned, CollectionKind.owned), scan.tracks.map { it.collection })
        assertTrue(scan.tracks.all { it.id.isFromPhoneLibrary && !it.id.isPhoneAudiobook })
        assertEquals(1, scan.skippedProtected)
        assertEquals(2, scan.skippedUnavailable)
        assertEquals(3, scan.skippedTotal)

        val shoutID = phoneTrackID(81985529216486895)
        assertEquals("phone-81985529216486895", shoutID.rawValue)
        assertEquals(81985529216486895, mediaLibraryPersistentID(shoutID))
        assertEquals(393.5, scan.durations[shoutID])
        assertEquals("content://media/external/audio/media/81985529216486895", scan.urls[shoutID])
        assertEquals("Phone/Tears for Fears/Songs from the Big Chair/Shout.m4a", scan.tracks[1].relativePath)
        assertNull(mediaLibraryTrackID(0))
        assertNull(mediaLibraryTrackID(-5))
        assertNull(mediaLibraryPersistentID(id("orbit")))
        assertNull(mediaLibraryPersistentID(id("phone-")))
        assertNull(mediaLibraryPersistentID(id("phone-12a")))
        assertNull(mediaLibraryPersistentID(id("itunes-2a")))
    }

    @Test fun testCompilationsMissingMetadataAndSmartPlaylists() {
        val comp1 = MediaLibraryItem(
            persistentID = 1,
            title = "Track One",
            artist = "Artist A",
            album = "Night Drive",
            isCompilation = true,
            trackNumber = 1,
            duration = 180.0,
            mimeType = "audio/mp4",
            displayName = "one.m4a",
            dateAddedMillis = 100,
        )
        val comp2 = MediaLibraryItem(
            persistentID = 2,
            title = "Track Two",
            artist = "Artist B",
            album = "Night Drive",
            isCompilation = true,
            trackNumber = 2,
            duration = -5.0,
            mimeType = "audio/x-wav",
            displayName = "two.wav",
            dateAddedMillis = 200,
        )
        val bare = MediaLibraryItem(
            persistentID = 3,
            title = "   ",
            artist = "<unknown>",
            album = "",
            duration = Double.NaN,
            mimeType = "audio/x-aiff",
            displayName = "three.aif",
            dateAddedMillis = 300,
        )

        val scan = buildMediaLibraryCatalog(listOf(comp1, comp2, bare))
        assertEquals(3, scan.tracks.size)
        assertEquals("Various Artists", scan.tracks[0].albumArtist)
        assertEquals("Various Artists", scan.tracks[1].albumArtist)
        assertEquals("Untitled", scan.tracks[2].title)
        assertEquals("Unknown artist", scan.tracks[2].artist)
        assertEquals("Untitled", scan.tracks[2].album)
        assertNull(scan.durations[scan.tracks[1].id])
        assertNull(scan.durations[scan.tracks[2].id])

        // Compilations stay together as a single album on Album Shelf.
        val albums = groupAlbums(scan.tracks)
        val soundtrack = albums.firstOrNull { it.title == "Night Drive" }
        assertEquals("Various Artists", soundtrack?.artist)
        assertEquals(listOf("Artist A", "Artist B"), soundtrack?.tracks?.map { it.artist })

        // Search and smart playlists work identically on tracks from the phone.
        val index = SongIndex(scan.tracks)
        assertEquals(2, index.search("night drive").size)
        assertEquals(listOf("Untitled", "Track Two", "Track One"), smartPlaylist(SmartPlaylist.recentlyAdded, scan.tracks, emptyMap(), 20_000).map { it.title })
        assertEquals(listOf(AudioFormat.wav, AudioFormat.aif), smartPlaylist(SmartPlaylist.lossless, scan.tracks, emptyMap(), 20_000).map { it.format })

        var history: PlayHistory = emptyMap()
        history = setRating(history, scan.tracks[0].id, 5).first
        history = recordPlay(history, scan.tracks[0].id, 1_000)
        assertEquals(listOf(scan.tracks[0].id), smartPlaylist(SmartPlaylist.topRated, scan.tracks, history, 20_000).map { it.id })
        assertEquals(2, smartPlaylist(SmartPlaylist.unplayed, scan.tracks, history, 20_000).size)
    }

    @Test fun testPlaylistsKeepOrderAndExcludeUnplayableTracks() {
        val a = MediaLibraryItem(persistentID = 10, title = "A", mimeType = "audio/mp4", displayName = "a.m4a")
        val b = MediaLibraryItem(persistentID = 20, title = "B", mimeType = "audio/mpeg", displayName = "b.mp3")
        val drm = MediaLibraryItem(persistentID = 30, title = "DRM", mimeType = "audio/mp4", displayName = "drm.m4a", isProtected = true)
        val book = MediaLibraryItem(persistentID = 40, title = "Book", mimeType = "audio/mpeg", displayName = "book.mp3", isMusic = false, isAudiobook = true)

        val playlists = listOf(
            MediaLibraryPlaylistInput(500, "  Road Trip ", listOf(20, 30, 10, 20, 999, 40)),
            MediaLibraryPlaylistInput(501, "Protected Only", listOf(30)),
            MediaLibraryPlaylistInput(502, "   ", listOf(10)),
            MediaLibraryPlaylistInput(500, "Duplicate ID", listOf(10)),
            MediaLibraryPlaylistInput(0, "No ID", listOf(10)),
        )

        val scan = buildMediaLibraryCatalog(listOf(a, b, drm, book), playlists)
        assertEquals(1, scan.playlists.size)
        val roadTrip = scan.playlists.first()
        assertEquals(MediaLibraryPlaylistRef(id = "500", title = "Road Trip"), roadTrip.ref)
        assertEquals(listOf(phoneTrackID(20), phoneTrackID(10)), roadTrip.trackIDs)
    }

    @Test fun testPlaybackControllerAllowsTheMediaStoreForPhoneTracksOnlyAndRefusesNetwork() {
        val engine = ManualEngine()
        engine.duration = 210.0
        val controller = PlaybackController(engine)
        val item = MediaLibraryItem(
            persistentID = 77,
            title = "Owned Song",
            artist = "Artist",
            album = "Album",
            duration = 210.0,
            mimeType = "audio/mp4",
            displayName = "song.m4a",
        )
        val (track, localMediaURL) = mediaLibraryTrackAndURL(item) ?: error("Not taken")
        assertEquals(track, mediaLibraryTrack(item))
        assertTrue(mediaLibraryURLIsPlayable(localMediaURL))

        controller.play(track, localMediaURL, CollectionKind.owned)
        assertEquals(localMediaURL, engine.loadedURL)
        assertTrue(engine.isPlaying)
        controller.seekTo(45.0)
        assertEquals(45.0, engine.position)

        // A track of the phone's music library must never play from the network.
        assertFailsWith<PlaybackRefusal.NotLocal> { controller.play(track, "https://example.org/a.m4a", CollectionKind.owned) }
        assertFailsWith<PlaybackRefusal.NotLocal> { controller.play(track, "http://example.org/a.m4a", CollectionKind.owned) }
        // Nor from another app's content provider.
        assertFailsWith<PlaybackRefusal.NotLocal> { controller.play(track, "content://com.example.files/a.m4a", CollectionKind.owned) }

        // Ordinary owned UUID tracks cannot use the media store's addresses.
        val ordinary = sampleTrack(id = "uuid-1", title = "Local File")
        assertFailsWith<PlaybackRefusal.NotLocal> { controller.play(ordinary, localMediaURL, CollectionKind.owned) }

        // Checkpoint restoration works for media store addresses and refuses HTTPS.
        val restoredEngine = ManualEngine()
        restoredEngine.duration = 210.0
        val restored = PlaybackController(restoredEngine)
        restored.restore(
            PlaybackCheckpoint(collection = CollectionKind.owned, trackID = track.id, position = 45.0, wasPlaying = true),
            track,
            localMediaURL,
        )
        assertEquals(localMediaURL, restoredEngine.loadedURL)
        assertEquals(45.0, restoredEngine.position)
        assertFalse(restoredEngine.isPlaying)
        assertEquals(true, restored.checkpoint?.wasPlaying)

        assertFailsWith<PlaybackRefusal.NotLocal> {
            restored.restore(
                PlaybackCheckpoint(collection = CollectionKind.owned, trackID = track.id, position = 10.0, wasPlaying = false),
                track,
                "https://example.org/a.m4a",
            )
        }

        // Clearing resets playback state cleanly on disconnect.
        controller.clear()
        assertFalse(engine.isPlaying)
        assertNull(controller.track)
        assertNull(controller.collection)
        assertNull(controller.checkpoint)
    }

    @Test fun testNavigationAndSettingsForMediaLibrary() {
        val track = sampleTrack(id = "a")
        val offRows = menuRows(Page.ImportMusic(index = 0), listOf(track), CollectionKind.owned, PlayerSettings())
        assertEquals("Phone music", offRows[4].title)
        assertEquals("›", offRows[4].hint)
        assertEquals(MenuAction.OpenMediaLibrary, offRows[4].action)

        val onRows = menuRows(Page.ImportMusic(index = 0), listOf(track), CollectionKind.owned, PlayerSettings(mediaLibrary = true))
        assertEquals("On", onRows[4].hint)

        var state = NavigationState(surface = Surface.player, page = Page.ImportMusic(index = 4), collection = CollectionKind.owned, selectedTrackID = track.id)
        state = reduce(state, NavCommand.Select, listOf(track)).state
        assertEquals(Page.MediaLibrary(index = 0), state.page)
        assertEquals("Phone music", state.page.title)
        assertEquals(Page.MediaLibrary(index = 1), Page.MediaLibrary(index = 3).replacingIndex(1))
        assertEquals(Page.ImportMusic(index = 4), reduce(state, NavCommand.Menu, listOf(track)).state.page)

        val ref = MediaLibraryPlaylistRef(id = "500", title = "Favorites")
        val page = Page.MediaPlaylist(ref, index = 2)
        assertEquals("Favorites", page.title)
        assertEquals(2, page.index)
        assertEquals(Page.MediaPlaylist(ref, index = 0), page.replacingIndex(0))
        val encodedPage = storedJson.encodeToString(Page.serializer(), page)
        assertEquals(page, storedJson.decodeFromString(Page.serializer(), encodedPage))

        // Settings persist and older saves without them keep safe defaults.
        val saved = storedJson.encodeToString(PlayerSettings.serializer(), PlayerSettings(mediaLibrary = true, audiobookSpeed = AudiobookSpeed.x1_5))
        val reloaded = storedJson.decodeFromString(PlayerSettings.serializer(), saved)
        assertEquals(true, reloaded.mediaLibrary)
        assertEquals(AudiobookSpeed.x1_5, reloaded.audiobookSpeed)

        val legacy = storedJson.decodeFromString(PlayerSettings.serializer(), "{}")
        assertEquals(false, legacy.mediaLibrary)
        assertEquals(AudiobookSpeed.x1_0, legacy.audiobookSpeed)
    }

    @Test fun testAudiobooksFromTheMediaStore() {
        val song = MediaLibraryItem(persistentID = 10, title = "Song", artist = "Artist", album = "Album", duration = 200.0, mimeType = "audio/mpeg", displayName = "song.mp3", dateAddedMillis = 1_000)
        // In the phone's Audiobooks folder: IS_AUDIOBOOK and not IS_MUSIC.
        val book = MediaLibraryItem(
            persistentID = 40,
            title = "Chaptered Book",
            artist = "Author",
            album = null,
            duration = 7200.0,
            mimeType = "audio/mp4",
            displayName = "book",
            isMusic = false,
            isAudiobook = true,
            dateAddedMillis = 4_000,
        )
        // An .m4b among the music is a book too, as on the iPhone, though its id says song.
        val m4bInMusic = MediaLibraryItem(persistentID = 50, title = "Loose Book", mimeType = "audio/mp4", displayName = "loose.m4b", dateAddedMillis = 5_000)
        // Both flags: music wins.
        val both = MediaLibraryItem(persistentID = 60, title = "Both", mimeType = "audio/mpeg", displayName = "both.mp3", isMusic = true, isAudiobook = true, dateAddedMillis = 6_000)

        val scan = buildMediaLibraryCatalog(listOf(song, book, m4bInMusic, both))
        assertEquals(listOf("Song", "Both"), scan.tracks.map { it.title })
        assertEquals(listOf("Chaptered Book", "Loose Book"), scan.audiobooks.map { it.title })

        val bookTrack = scan.audiobooks[0]
        assertEquals(phoneTrackID(40, audiobook = true), bookTrack.id)
        assertEquals("phone-book-40", bookTrack.id.rawValue)
        assertTrue(bookTrack.id.isPhoneAudiobook)
        assertTrue(bookTrack.isAudiobook)
        assertEquals(AudioFormat.m4b, bookTrack.format)
        assertEquals("Chaptered Book", bookTrack.album)
        assertEquals("Phone audiobooks", bookTrack.folder)
        assertEquals("Audiobooks/Author/Chaptered Book/Chaptered Book.m4b", bookTrack.relativePath)
        assertEquals(40, mediaLibraryPersistentID(bookTrack.id))
        assertEquals("content://media/external/audio/media/40", scan.urls[bookTrack.id])
        assertEquals(7200.0, scan.durations[bookTrack.id])

        val loose = scan.audiobooks[1]
        assertEquals("phone-50", loose.id.rawValue)
        assertTrue(loose.isAudiobook)

        // Books are not songs, so they are not in a playlist.
        val withList = buildMediaLibraryCatalog(listOf(song, book), listOf(MediaLibraryPlaylistInput(900, "Mixed", listOf(10, 40))))
        assertEquals(listOf(phoneTrackID(10)), withList.playlists.first().trackIDs)
    }

    @Test fun testMediaStoreRowsBecomeItems() {
        val row = MediaStoreRow(
            id = 7,
            title = "Song",
            artist = "<unknown>",
            album = "Album",
            albumArtist = null,
            albumID = 99,
            compilation = "1",
            track = 2005,
            durationMillis = 183_500,
            mimeType = "audio/flac",
            displayName = "song.flac",
            isMusic = 1,
            isAudiobook = 0,
            isDrm = 0,
            dateAddedSeconds = 1_700_000_000,
            genre = "(17)",
        )
        val item = mediaLibraryItem(row)
        assertEquals(7, item.persistentID)
        assertEquals(2, item.disc)
        assertEquals(5, item.trackNumber)
        assertEquals(183.5, item.duration)
        assertEquals(1_700_000_000_000, item.dateAddedMillis)
        assertTrue(item.isCompilation)
        assertTrue(item.isMusic)
        assertFalse(item.isAudiobook)
        assertFalse(item.isProtected)
        assertEquals(99, item.albumID)

        val track = mediaLibraryTrack(item) ?: error("Not taken")
        assertEquals("Unknown artist", track.artist)
        assertEquals("Various Artists", track.albumArtist)
        assertEquals("Rock", track.genre)
        assertEquals(AudioFormat.flac, track.format)
        assertTrue(track.compilation)

        assertTrue(mediaLibraryItem(MediaStoreRow(id = 8, isDrm = 1)).isProtected)
        assertEquals(0.0, mediaLibraryItem(MediaStoreRow(id = 8, durationMillis = -1)).duration)
    }

    @Test fun testDiscAndTrackNumbersComeFromTheTagFirst() {
        assertEquals(Pair(1, 3), mediaStoreNumbers(track = 3, cdTrackNumber = null, discNumber = null))
        assertEquals(Pair(2, 7), mediaStoreNumbers(track = 2007, cdTrackNumber = null, discNumber = null))
        assertEquals(Pair(2, 3), mediaStoreNumbers(track = 2003, cdTrackNumber = "3/12", discNumber = "2/2"))
        assertEquals(Pair(1, 9), mediaStoreNumbers(track = 0, cdTrackNumber = " 09 ", discNumber = "0"))
        assertEquals(Pair(1, 0), mediaStoreNumbers(track = 0, cdTrackNumber = "A1", discNumber = "side B"))
        assertEquals(Pair(1, 0), mediaStoreNumbers(track = -4, cdTrackNumber = null, discNumber = null))
        assertEquals(Pair(3, 4), mediaStoreNumbers(track = 1004, cdTrackNumber = null, discNumber = "3"))

        assertTrue(mediaStoreFlag("1"))
        assertTrue(mediaStoreFlag(" 2 "))
        assertTrue(mediaStoreFlag("TRUE"))
        assertFalse(mediaStoreFlag("0"))
        assertFalse(mediaStoreFlag(""))
        assertFalse(mediaStoreFlag(null))
        assertFalse(mediaStoreFlag("no"))
    }

    @Test fun testFormatsComeFromTheExtensionThenTheMIMEType() {
        assertEquals(AudioFormat.mp3, mediaLibraryFormat("audio/mpeg", "a.MP3"))
        assertEquals(AudioFormat.aif, mediaLibraryFormat("audio/x-aiff", "a.aif"))
        assertEquals(AudioFormat.aiff, mediaLibraryFormat("audio/x-aiff", "a"))
        // The extension says more than the MIME type: an .m4b and an .m4a are both audio/mp4.
        assertEquals(AudioFormat.m4b, mediaLibraryFormat("audio/mp4", "book.m4b"))
        assertEquals(AudioFormat.m4a, mediaLibraryFormat("audio/mp4", "song.mp4"))
        assertEquals(AudioFormat.m4b, mediaLibraryFormat("audio/mp4", "book.mp4", audiobook = true))
        assertEquals(AudioFormat.flac, mediaLibraryFormat("audio/x-flac", null))
        assertEquals(AudioFormat.ogg, mediaLibraryFormat("application/ogg", "a.oga"))
        assertEquals(AudioFormat.opus, mediaLibraryFormat("audio/opus", "a.opus"))
        assertEquals(AudioFormat.wav, mediaLibraryFormat("audio/vnd.wave", "a"))
        assertEquals(AudioFormat.aac, mediaLibraryFormat("audio/aac", "a.adts"))
        assertEquals(AudioFormat.mp3, mediaLibraryFormat("Audio/MPEG; charset=binary", ".hidden"))
        assertNull(mediaLibraryFormat("audio/x-ms-wma", "a.wma"))
        assertNull(mediaLibraryFormat("audio/amr", "a.amr"))
        assertNull(mediaLibraryFormat(null, "noextension"))
        assertNull(mediaLibraryFormat(null, null))
    }

    @Test fun testOnlyTheMediaStoreIsAPhoneLibraryAddress() {
        assertTrue(mediaLibraryURLIsPlayable(mediaLibraryURL(5)))
        assertFalse(mediaLibraryURLIsPlayable("content://com.example.files/5"))
        assertFalse(mediaLibraryURLIsPlayable("content://mediafake/external/audio/media/5"))
        assertFalse(mediaLibraryURLIsPlayable("file:///sdcard/Music/a.mp3"))
        assertFalse(mediaLibraryURLIsPlayable("https://example.org/a.mp3"))
        assertFalse(mediaLibraryURLIsPlayable(null))
    }

    @Test fun testPathPartsAreSafe() {
        val item = MediaLibraryItem(
            persistentID = 9,
            title = "../Up: and / out\u0000.",
            artist = "AC/DC",
            album = "  .. ",
            mimeType = "audio/mpeg",
            displayName = "x.mp3",
        )
        val track = mediaLibraryTrack(item) ?: error("Not taken")
        assertEquals("Phone/AC-DC/Untitled/-Up- and - out.mp3", track.relativePath)
        assertEquals("..", track.album)
    }

    @Test fun testStatusNoticesCoverEveryScanOutcome() {
        val track = sampleTrack(id = "phone-1", title = "One")
        val book = sampleTrack(id = "phone-book-1", title = "Book")
        assertEquals("1 song from Phone music", mediaLibraryNotice(MediaLibraryScan(tracks = listOf(track))))
        assertEquals("2 songs from Phone music", mediaLibraryNotice(MediaLibraryScan(tracks = listOf(track, sampleTrack(id = "phone-2")))))
        assertEquals("1 song, 1 audiobook from Phone music", mediaLibraryNotice(MediaLibraryScan(tracks = listOf(track), audiobooks = listOf(book))))
        assertEquals("2 audiobooks from Phone music", mediaLibraryNotice(MediaLibraryScan(audiobooks = listOf(book, sampleTrack(id = "phone-book-2")))))
        assertEquals("1 song from Phone music · 4 copy-protected skipped", mediaLibraryNotice(MediaLibraryScan(tracks = listOf(track), skippedProtected = 4)))
        assertEquals("1 song from Phone music · 3 unplayable skipped", mediaLibraryNotice(MediaLibraryScan(tracks = listOf(track), skippedUnavailable = 3)))
        assertEquals("1 song from Phone music · 5 protected or unplayable skipped", mediaLibraryNotice(MediaLibraryScan(tracks = listOf(track), skippedProtected = 2, skippedUnavailable = 3)))
        assertEquals("Only copy-protected songs found on this phone.", mediaLibraryNotice(MediaLibraryScan(skippedProtected = 5)))
        assertEquals("No songs on this phone that 1Pod can play.", mediaLibraryNotice(MediaLibraryScan(skippedUnavailable = 5)))
        assertEquals("No songs on this phone that 1Pod can play.", mediaLibraryNotice(MediaLibraryScan(skippedProtected = 2, skippedUnavailable = 3)))
        assertEquals("No songs in this phone's music library.", mediaLibraryNotice(MediaLibraryScan.empty))
    }
}
