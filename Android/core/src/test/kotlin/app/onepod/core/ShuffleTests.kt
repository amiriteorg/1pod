package app.onepod.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/ShuffleTests.swift.

class ShuffleTests {
    @Test fun testTheCenterPlaysAndTheRingSteersByWhereItIsTouched() {
        assertEquals(ShuffleControl.playPause, shuffleControl(0.0, 0.0, 0.35))
        assertEquals(ShuffleControl.playPause, shuffleControl(0.3, -0.1, 0.35))
        assertEquals(ShuffleControl.volumeUp, shuffleControl(0.0, -0.7, 0.35))
        assertEquals(ShuffleControl.volumeDown, shuffleControl(0.1, 0.8, 0.35))
        assertEquals(ShuffleControl.previous, shuffleControl(-0.7, 0.2, 0.35))
        assertEquals(ShuffleControl.next, shuffleControl(0.7, -0.2, 0.35))
    }

    @Test fun testATouchPastTheRingStillCountsAndTheDiagonalCountsAsVolume() {
        assertEquals(ShuffleControl.next, shuffleControl(1.4, 0.1, 0.35))
        assertEquals(ShuffleControl.volumeUp, shuffleControl(-0.2, -1.6, 0.35))
        assertEquals(ShuffleControl.volumeDown, shuffleControl(0.6, 0.6, 0.35))
        assertEquals(ShuffleControl.volumeUp, shuffleControl(-0.6, -0.6, 0.35))
        // Just outside the center button is the ring, not the button.
        assertEquals(ShuffleControl.next, shuffleControl(0.36, 0.0, 0.35))
    }

    @Test fun testTheSwitchGoesRoundAndSaysHowSongsPlay() {
        assertEquals(ShuffleSwitch.inOrder, ShuffleSwitch.off.next)
        assertEquals(ShuffleSwitch.shuffle, ShuffleSwitch.inOrder.next)
        assertEquals(ShuffleSwitch.off, ShuffleSwitch.shuffle.next)
        assertNull(ShuffleSwitch.off.order)
        assertEquals(ShuffleMode.off, ShuffleSwitch.inOrder.order)
        assertEquals(ShuffleMode.songs, ShuffleSwitch.shuffle.order)
    }

    @Test fun testTheVolumeMovesInSixteenthsAndStopsAtTheEnds() {
        assertEquals(9.0 / 16, shuffleVolume(0.5, 1))
        assertEquals(6.0 / 16, shuffleVolume(0.5, -2))
        assertEquals(1.0, shuffleVolume(1.0, 1))
        assertEquals(0.0, shuffleVolume(0.0, -1))
        // A volume between steps lands on the nearest one first.
        assertEquals(8.0 / 16, shuffleVolume(0.52, 0))
    }

    @Test fun testAPickGoesOnAtTheEndAndComesOffWhenPickedAgain() {
        val album = WatchPick.Album(AlbumKey("The Wires", "Static Hearts"))
        var picks: List<WatchPick> = listOf(WatchPick.Smart(SmartPlaylist.todaysMix))
        picks = toggled(album, picks)
        picks = toggled(WatchPick.Podcast("https://example.com/feed"), picks)
        assertEquals(listOf(WatchPick.Smart(SmartPlaylist.todaysMix), album, WatchPick.Podcast("https://example.com/feed")), picks)
        picks = toggled(album, picks)
        assertEquals(listOf(WatchPick.Smart(SmartPlaylist.todaysMix), WatchPick.Podcast("https://example.com/feed")), picks)
    }

    @Test fun testEachListKeepsItsOrderAndOnlyItsFiles() {
        val a = sampleTrack(id = "a", title = "A")
        val b = sampleTrack(id = "b", title = "B")
        val stream = sampleTrack(id = "server-c", title = "C")
        val gone = sampleTrack(id = "e", title = "E").copy(available = false)
        val sizes = mapOf("a" to 10L, "b" to 20L, "e" to 5L)
        val lists = watchLists(listOf(WatchList("Mix", listOf(b, a, stream, b, gone))), { sizes[it.id.rawValue] }, budget = 1_000, limit = 10)
        assertEquals(listOf("Mix"), lists.map { it.title })
        assertEquals(listOf("b", "a"), lists[0].tracks.map { it.id.rawValue })
    }

    @Test fun testBooksAndEpisodesGoToTheWatchToo() {
        val part = sampleTrack(id = "book-1", title = "Part 1").copy(format = AudioFormat.m4b)
        val lists = watchLists(listOf(WatchList("The Book", listOf(part))), { 400L }, budget = 1_000, limit = 10)
        assertEquals(listOf("book-1"), lists.first().tracks.map { it.id.rawValue })
    }

    @Test fun testAFileInTwoListsIsCountedOnceAndAnEmptyListIsNotSent() {
        val a = sampleTrack(id = "a", title = "A")
        val b = sampleTrack(id = "b", title = "B")
        val c = sampleTrack(id = "c", title = "C")
        val sizes = mapOf("a" to 60L, "b" to 30L, "c" to 30L)
        val lists = watchLists(listOf(
            WatchList("One", listOf(a, b)),
            WatchList("Two", listOf(a, c)),
            WatchList("Streams", listOf(sampleTrack(id = "server-x", title = "X"))),
        ), { sizes[it.id.rawValue] }, budget = 100, limit = 10)
        // a and b take 90 of 100: c does not fit, but a, already sent, is in the second list too.
        assertEquals(listOf("One", "Two"), lists.map { it.title })
        assertEquals(listOf("a"), lists[1].tracks.map { it.id.rawValue })
    }

    @Test fun testATrackTooBigIsPassedOverAndSmallerOnesAfterItStillGo() {
        val list = (0 until 5).map { sampleTrack(id = "s$it", title = "S$it") }
        val sizes = mapOf("s0" to 40L, "s1" to 70L, "s2" to 30L, "s3" to 30L, "s4" to 1L)
        val chosen = watchLists(listOf(WatchList("L", list)), { sizes[it.id.rawValue] }, budget = 100, limit = 10)
        assertEquals(listOf("s0", "s2", "s3"), chosen[0].tracks.map { it.id.rawValue })
        val capped = watchLists(listOf(WatchList("L", list)), { 1L }, budget = 100, limit = 2)
        assertEquals(listOf("s0", "s1"), capped[0].tracks.map { it.id.rawValue })
    }

    @Test fun testLongTracksGoOnWhereTheyWereLeftAndSongsStartAgain() {
        assertEquals(754.0, watchResume(754.0, 3_600.0))
        assertEquals(0.0, watchResume(3_590.0, 3_600.0))
        assertEquals(0.0, watchResume(95.0, 240.0))
        assertEquals(0.0, watchResume(null, 3_600.0))
    }

    @Test fun testTheSyncPlanSendsWhatIsMissingAndRemovesWhatIsNotWanted() {
        val plan = watchSyncPlan(listOf("c", "a", "b", "a"), setOf("a", "x", "w"), setOf("b"))
        assertEquals(listOf("c"), plan.send)
        assertEquals(listOf("w", "x"), plan.remove)
        assertEquals(WatchSyncPlan(emptyList(), listOf("a")), watchSyncPlan(emptyList(), setOf("a"), emptySet()))
    }

    @Test fun testTheButtonSaysTheSongAndWhoItIsBy() {
        assertEquals("Velvet, by Copper Line", spokenTitle(sampleTrack(id = "a", title = "Velvet", artist = "Copper Line")))
        assertEquals("Velvet", spokenTitle(sampleTrack(id = "a", title = "Velvet", artist = " ")))
        assertEquals("Velvet", spokenTitle(sampleTrack(id = "a", title = "Velvet", artist = "Unknown artist")))
        assertTrue(spokenTitle(null).contains("Settings, Advanced, Apple Watch"))
    }
}
