package app.onepod.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/SleepTimerTests.swift. Swift's Dates are
// milliseconds here.

class SleepTimerTests {
    @Test fun testTheTimerRunsDownFadesAndGoesOff() {
        val timer = SleepTimer()
        val start = 1_000_000L
        fun later(seconds: Double) = start + (seconds * 1000).toLong()
        assertNull(timer.left(start))
        assertEquals(1.0, timer.level(start))
        assertFalse(timer.isDue(start))
        timer.set(SleepSetting.min15, atMillis = start)
        assertEquals(840.0, timer.left(later(60.0)))
        assertEquals(1.0, timer.level(later(60.0)))
        assertEquals(0.5, timer.level(later(900 - SleepTimer.fade / 2)), 0.001)
        assertFalse(timer.isDue(later(899.0)))
        assertTrue(timer.isDue(later(900.0)))
        assertEquals(0.0, timer.level(later(1_000.0)))
        assertEquals(0.0, timer.left(later(1_000.0)))
        timer.set(SleepSetting.off, atMillis = later(1_000.0))
        assertFalse(timer.isDue(later(2_000.0)))
        assertEquals(1.0, timer.level(later(2_000.0)))
    }

    @Test fun testTheTimerCanWaitForTheSongToEnd() {
        val timer = SleepTimer()
        assertFalse(timer.trackEnded())
        timer.set(SleepSetting.endOfTrack, atMillis = 0)
        assertNull(timer.left(9_999_000))
        assertFalse(timer.isDue(9_999_000))
        assertTrue(timer.trackEnded())
        assertEquals(SleepSetting.off, timer.setting, "once")
        timer.set(SleepSetting.min30, atMillis = 0)
        assertFalse(timer.trackEnded(), "a timed one lets the list go on")
    }

    @Test fun testTheWheelStepsThroughTheTimesAndStopsAtTheEnds() {
        assertEquals(SleepSetting.endOfTrack, SleepSetting.off.stepped(by = 1))
        assertEquals(SleepSetting.min30, SleepSetting.off.stepped(by = 3))
        assertEquals(SleepSetting.off, SleepSetting.off.stepped(by = -1))
        assertEquals(SleepSetting.min120, SleepSetting.min120.stepped(by = 4))
        assertEquals(listOf("Off", "End of song", "15 min", "30 min", "45 min", "60 min", "90 min", "2 hours"), SleepSetting.entries.map { it.title })
        // A press goes round.
        assertEquals(SleepSetting.off, SleepSetting.min120.next)
    }

    @Test fun testAChapterPlayedThroughIsTheEndOfAPartOfABook() {
        val chapters = listOf(AudioChapter("One", start = 0.0), AudioChapter("Two", start = 100.0), AudioChapter("Three", start = 101.0))
        assertTrue(playedIntoNextChapter(from = 99.9, to = 100.1, chapters = chapters))
        assertFalse(playedIntoNextChapter(from = 99.0, to = 99.2, chapters = chapters))
        assertFalse(playedIntoNextChapter(from = 40.0, to = 100.0, chapters = chapters), "a jump")
        assertFalse(playedIntoNextChapter(from = 100.1, to = 99.9, chapters = chapters), "a step back")
        assertFalse(playedIntoNextChapter(from = 1.0, to = 1.2, chapters = emptyList()))
    }
}
