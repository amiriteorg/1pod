package app.onepod.core

import kotlin.test.Test
import kotlin.test.assertEquals

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/MorePagesTests.swift.

/** The pages for accounts, storage, radio and free recordings, and the settings that came with them. */
class MorePagesTests {
    @Test fun testTheNewPagesKeepTheirPlaceAndName() {
        val show = PodcastRef(feed = "f", title = "Show")
        val item = ArchiveItem(id = "i", title = "The Tide", creator = "Ada")
        val pages = listOf(
            Page.SettingsGroup(SettingsGroup.spoken, index = 2) to "Podcasts & Books", Page.Accounts(index = 2) to "Accounts", Page.Storage(index = 2) to "Storage", Page.StoragePart(StoragePart.books, index = 2) to "Audiobooks",
            Page.Advanced(index = 2) to "Advanced", Page.Radio(index = 2) to "Radio", Page.RadioGenres(index = 2) to "Genres", Page.RadioList(RadioList.Genre("Jazz"), index = 2) to "Jazz", Page.RadioSearch(index = 2) to "Search",
            Page.Archive(ArchiveShelf.books, index = 2) to "LibriVox", Page.ArchiveSearch(ArchiveShelf.music, index = 2) to "Search", Page.ArchiveItem(ArchiveShelf.books, item, index = 2) to "The Tide", Page.BookServer(ShelfPlace.root, index = 2) to "Audiobookshelf",
            Page.LatestEpisodes(index = 2) to "Latest Episodes", Page.PodcastMenu(show, index = 2) to "Show", Page.EpisodeMenu(show, "e", index = 2) to "Episode",
        )
        for ((page, title) in pages) {
            assertEquals(2, page.index, title)
            assertEquals(5, page.replacingIndex(5).index, title)
            assertEquals(page, page.replacingIndex(5).replacingIndex(2), title)
            assertEquals(title, page.title)
            // Added: each is written and read back, as Swift's Codable does without being asked.
            assertEquals(page, storedJson.decodeFromString(Page.serializer(), storedJson.encodeToString(Page.serializer(), page)), title)
        }
    }

    @Test fun testSpokenSettingsAreSetAndKept() {
        var state = NavigationState(surface = Surface.player, page = Page.SettingsGroup(SettingsGroup.spoken, index = 0), collection = CollectionKind.owned, selectedTrackID = null)
        val rows = menuRows(state.page, emptyList(), CollectionKind.owned, state.settings)
        assertEquals(listOf("Podcast speed", "Audiobook speed", "Smart rewind", "Auto-download", "Remove when heard"), rows.map { it.title })
        assertEquals(listOf("1.0×", "1.0×", "On", "Off", "Off"), rows.map { it.hint })
        for (row in rows.indices) {
            state = reduce(state.copy(page = Page.SettingsGroup(SettingsGroup.spoken, index = row)), NavCommand.Select, emptyList()).state
        }
        assertEquals(listOf("1.25×", "1.25×", "Off", "Newest", "On"), menuRows(state.page, emptyList(), CollectionKind.owned, state.settings).map { it.hint })
        assertEquals(state.settings, storedJson.decodeFromString(PlayerSettings.serializer(), storedJson.encodeToString(PlayerSettings.serializer(), state.settings)))
        // From home: Radio, Settings, Accounts and Storage are a press each.
        val home = NavigationState(surface = Surface.player, page = Page.Home(index = 4), collection = CollectionKind.owned, selectedTrackID = null)
        assertEquals(Page.Radio(index = 0), reduce(home, NavCommand.Select, emptyList()).state.page)
        assertEquals(Page.Accounts(index = 0), reduce(home.copy(page = Page.Settings(index = 5)), NavCommand.Select, emptyList()).state.page)
        assertEquals(Page.Storage(index = 0), reduce(home.copy(page = Page.Settings(index = 6)), NavCommand.Select, emptyList()).state.page)
    }

    /** Android only: what version 1.5 kept is read as it was, and the settings it did not know take their defaults. */
    @Test fun testTheSettingsOf15StillLoad() {
        val kept = """{"shell":"cobalt","wheel":"plum","lcd":"green","haptics":false,"clicks":true,"material":"metal","lookup":true,"dim":"auto","lowered":true,"hapticStrength":"strong","server":true,"mediaLibrary":true,"audiobookSpeed":"x1_5","shuffle":"albums","repeat":"all","lyricsServer":"https://lyrics.example.org","equalizer":"jazz","soundCheck":true}"""
        val settings = storedJson.decodeFromString(PlayerSettings.serializer(), kept)
        assertEquals(
            PlayerSettings(
                shell = ShellFinish.cobalt, wheel = WheelTint.plum, lcd = LCDAccent.green, haptics = false, clicks = true, material = ShellMaterial.metal,
                lookup = true, dim = DimMode.auto, lowered = true, hapticStrength = HapticStrength.strong, server = true, mediaLibrary = true,
                audiobookSpeed = AudiobookSpeed.x1_5, shuffle = ShuffleMode.albums, repeatMode = RepeatMode.all, lyricsServer = "https://lyrics.example.org",
                equalizer = EqualizerPreset.jazz, soundCheck = true, podcastSpeed = AudiobookSpeed.x1_0, smartRewind = true, autoDownload = AutoDownload.off, removeHeard = false,
            ),
            settings,
        )
        // A choice a later version added falls back, and the rest is kept.
        val later = storedJson.decodeFromString(PlayerSettings.serializer(), """{"shell":"cobalt","autoDownload":"everything","podcastSpeed":"x9","smartRewind":false}""")
        assertEquals(PlayerSettings(shell = ShellFinish.cobalt, smartRewind = false), later)
    }
}
