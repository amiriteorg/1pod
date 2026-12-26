package app.onepod.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/ResumeTests.swift. ResumePoints is a value
// here: each change returns the new places, where Swift's struct changes in place.

class ResumeTests {
    @Test fun testWithNothingToComeBackToASongIsShownAndNotAnEpisodeOrABook() {
        val episode = sampleTrack(id = "e1", title = "Episode", album = "A show")
        val book = sampleTrack(id = "b1", title = "Chapter 1", album = "A book").copy(format = AudioFormat.m4b)
        val song = sampleTrack(id = "s1", title = "Song", album = "One")
        fun launched(owned: List<Track>, checkpoint: PlaybackCheckpoint? = null): NavigationState =
            NavigationState.launch(
                demo = emptyList(), owned = owned, savedCollection = CollectionKind.owned, checkpoint = checkpoint,
                settings = PlayerSettings(), isEpisode = { it.id == episode.id },
            )
        assertEquals(song.id, launched(listOf(episode, book, song)).selectedTrackID)
        // What was playing comes back, whatever it is.
        val place = PlaybackCheckpoint(collection = CollectionKind.owned, trackID = episode.id, position = 3.0, wasPlaying = false)
        assertEquals(episode.id, launched(listOf(song, episode), place).selectedTrackID)
        // With no song on the phone there is nothing to show, and the menu opens.
        assertNull(launched(listOf(episode, book)).selectedTrackID)
        assertEquals(Page.Home(index = 0), launched(listOf(episode, book)).page)
    }

    private val episode = id("ep-1")

    @Test fun testAnEpisodeGoesOnWhereItWasLeftAndSaysHowItStands() {
        var points = ResumePoints()
        assertEquals(ListenState.Unplayed, points.state(episode))
        assertNull(points.resume(episode))

        points = points.note(episode, position = 4.0, duration = 3600.0, atMillis = 1)
        assertNull(points.resume(episode), "the first seconds are not worth coming back to")
        assertEquals(ListenState.Unplayed, points.state(episode))

        points = points.note(episode, position = 1200.0, duration = 3600.0, atMillis = 2)
        assertEquals(1200.0, points.resume(episode))
        assertEquals(ListenState.InProgress(left = 2400.0), points.state(episode))

        points = points.note(episode, position = 3590.0, duration = 3600.0, atMillis = 3)
        assertNull(points.resume(episode), "nor are the last seconds")
        assertEquals(ListenState.Unplayed, points.state(episode), "being near the end is not having heard it")

        points = points.finished(episode, atMillis = 4)
        assertEquals(ListenState.Played, points.state(episode))
        assertNull(points.resume(episode), "a played episode starts from the beginning")

        points = points.note(episode, position = 600.0, duration = 3600.0, atMillis = 5)
        assertEquals(ListenState.InProgress(left = 3000.0), points.state(episode), "heard again, it is part heard again")

        points = points.mark(episode, played = true, atMillis = 6)
        assertEquals(ListenState.Played, points.state(episode))
        points = points.mark(episode, played = false, atMillis = 7)
        assertEquals(ListenState.Unplayed, points.state(episode))

        points = points.note(episode, position = Double.NaN, duration = 3600.0, atMillis = 8)
        points = points.note(episode, position = 900.0, duration = Double.POSITIVE_INFINITY, atMillis = 9)
        assertEquals(900.0, points.resume(episode), "a length that is not a number is not kept")

        val saved = storedJson.encodeToString(points)
        assertEquals(points, storedJson.decodeFromString<ResumePoints>(saved))
        assertEquals(ResumePoints(), storedJson.decodeFromString<ResumePoints>("{}"))

        points = points.forget(setOf(episode))
        assertEquals(ListenState.Unplayed, points.state(episode))
    }

    /**
     * Adapted: Swift saved a TrackID as `{"rawValue":"b1"}`. Android saves it as a plain string,
     * on purpose, and has no bookmarks written by an older version. The bookmark from before is
     * therefore the Android form without the `finished` key, which is what the test is about.
     */
    @Test fun testABookCanBeFinishedAndBookmarksFromBeforeStillOpen() {
        val old = """{"book":{"trackID":"b1","position":620,"duration":3600,"updatedAtMillis":5}}"""
        val marks = storedJson.decodeFromString<AudiobookBookmarks>(old)
        val mark = assertNotNull(marks["book"])
        assertFalse(mark.finished)
        assertTrue(mark.isResumable)

        val track = sampleTrack(id = "b1", title = "Book")
        val book = Audiobook(key = BookKey(author = "A", title = "Book"), title = "Book", author = "A", tracks = listOf(track))
        val done = AudiobookBookmark.of(trackID = track.id, position = 0.0, duration = 3600.0, updatedAtMillis = 6, finished = true)
        assertFalse(done.isResumable, "a finished book starts from the beginning")
        assertEquals("Finished", audiobookRowHint(book, bookmark = done))
        assertEquals(done, storedJson.decodeFromString<AudiobookBookmark>(storedJson.encodeToString(done)))
    }

    @Test fun testThePlaceIsNotedWhilePlayingNotOnlyWhenPressed() {
        val engine = ManualEngine()
        val player = PlaybackController(engine)
        val track = sampleTrack(id = "t")
        player.play(track, url = File("/tmp/t.mp3").toPath().toUri().toString(), collection = CollectionKind.owned)
        engine.position = 1234.0
        assertEquals(0.0, player.checkpoint?.position, "playing on does not move the saved place by itself")
        player.remember()
        assertEquals(1234.0, player.checkpoint?.position)
        assertEquals(true, player.checkpoint?.wasPlaying)
    }
}
