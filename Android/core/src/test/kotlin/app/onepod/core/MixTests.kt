package app.onepod.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/MixTests.swift. Where Swift hands
// `&kept` in, these hand the kept mixes in and take the ones that come back.

class MixTests {
    /** Days since 1970 of a date on the calendar. */
    private fun dayNumber(year: Int, month: Int, day: Int): Long = LocalDate.of(year, month, day).toEpochDay()

    private fun instant(text: String): Long = Instant.parse(text).toEpochMilli()

    /** A library of songs by six artists, oldest first. */
    private fun library(count: Int, genres: List<String> = listOf("")): List<Track> = (0 until count).map { number ->
        sampleTrack(id = "song-$number", title = "Song $number", album = "Album ${number % 9}", artist = "Artist ${number % 6}")
            .copy(genre = genres[number % genres.size])
    }

    /** Holds the kept mixes between calls, as Swift's `inout` does. */
    private class Kept(var mixes: DailyMixes = DailyMixes()) {
        fun made(tracks: List<Track>, history: PlayHistory, day: Long, scope: String = ""): MadePlaylists {
            val (made, after) = madePlaylists(tracks, history, day, scope, mixes)
            mixes = after
            return made
        }
    }

    @Test fun testTheDayTurnsAtLocalMidnight() {
        val copenhagen = ZoneId.of("Europe/Copenhagen")
        val losAngeles = ZoneId.of("America/Los_Angeles")
        val utc = ZoneId.of("UTC")
        val december4 = dayNumber(2026, 12, 4)

        // An hour ahead of UTC: the new day begins at 23:00 UTC, while the UTC count still says the 4th.
        assertEquals(december4, localDay(instant("2026-12-04T22:59:59Z"), copenhagen))
        assertEquals(december4 + 1, localDay(instant("2026-12-04T23:00:00Z"), copenhagen))
        assertEquals(december4, instant("2026-12-04T23:00:00Z") / 86_400_000, "the old count was still on the 4th")
        // Eight hours behind: the 4th lasts until 08:00 UTC on the 5th.
        assertEquals(december4, localDay(instant("2026-12-05T07:59:59Z"), losAngeles))
        assertEquals(december4 + 1, localDay(instant("2026-12-05T08:00:00Z"), losAngeles))
        // Summer time begins on 29 March in Copenhagen. That day is 23 hours long, and the next
        // midnight is at 22:00 UTC.
        val march29 = dayNumber(2026, 3, 29)
        assertEquals(march29, localDay(instant("2026-03-28T23:00:00Z"), copenhagen))
        assertEquals(march29, localDay(instant("2026-03-29T21:59:59Z"), copenhagen))
        assertEquals(march29 + 1, localDay(instant("2026-03-29T22:00:00Z"), copenhagen))
        // And it ends on 25 October: a day of 25 hours.
        val october25 = dayNumber(2026, 10, 25)
        assertEquals(october25, localDay(instant("2026-10-24T22:00:00Z"), copenhagen))
        assertEquals(october25, localDay(instant("2026-10-25T22:59:59Z"), copenhagen))
        assertEquals(october25 + 1, localDay(instant("2026-10-25T23:00:00Z"), copenhagen))
        // In UTC it is the plain count, before 1970 as well.
        assertEquals(december4, localDay(instant("2026-12-04T23:59:59Z"), utc))
        assertEquals(-1L, localDay(-1_000, utc))
        assertEquals(0L, localDay(0, utc))
    }

    @Test fun testADailyMixIsTheSameAllDayWhateverIsPlayed() {
        var tracks = library(60)
        var history: PlayHistory = emptyMap()
        val day = dayNumber(2026, 12, 4)
        val kept = Kept()
        val morning = kept.made(tracks, history, day).tracks(SmartPlaylist.todaysMix)
        assertEquals(25, morning.size)

        // Every song of the mix is heard during the day, and some are given stars.
        val noon = day * 86_400_000 + 12 * 3_600_000
        for ((place, track) in morning.withIndex()) {
            history = recordPlay(history, track.id, noon + place * 1_000L)
            if (place % 3 == 0) history = setRating(history, track.id, stars = 5).first
        }
        assertNotEquals(
            morning.map { it.id }, smartPlaylist(SmartPlaylist.todaysMix, tracks, history, day).map { it.id },
            "drawn again, the plays would give another list",
        )
        val evening = kept.made(tracks, history, day).tracks(SmartPlaylist.todaysMix)
        assertEquals(morning.map { it.id }, evening.map { it.id }, "the mix holds all day")

        // A song taken off the phone leaves the mix; the others keep their places.
        val gone = morning[3].id
        tracks = tracks.filter { it.id != gone }
        val later = kept.made(tracks, history, day).tracks(SmartPlaylist.todaysMix)
        assertEquals(morning.map { it.id }.filter { it != gone }, later.map { it.id })

        // Asked through the cache, as the app asks, it is the same list.
        val cache = MadePlaylistsCache()
        assertEquals(later, cache.playlists(tracks, history, day, kept = kept.mixes).first.tracks(SmartPlaylist.todaysMix))
        history = recordPlay(history, later[0].id, noon + 3_600_000)
        assertEquals(later, cache.playlists(tracks, history, day, kept = kept.mixes).first.tracks(SmartPlaylist.todaysMix))
    }

    @Test fun testADailyMixIsDrawnAgainTheNextDay() {
        val tracks = library(60)
        var history: PlayHistory = emptyMap()
        val day = dayNumber(2026, 12, 4)
        val kept = Kept()
        val today = kept.made(tracks, history, day).tracks(SmartPlaylist.todaysMix)
        for (track in today) history = recordPlay(history, track.id, day * 86_400_000 + 3_600_000)

        val tomorrow = kept.made(tracks, history, day + 1).tracks(SmartPlaylist.todaysMix)
        assertEquals(day + 1, kept.mixes.day)
        assertNotEquals(today.map { it.id }, tomorrow.map { it.id })
        assertEquals(
            smartPlaylist(SmartPlaylist.todaysMix, tracks, history, day + 1).map { it.id }, tomorrow.map { it.id },
            "a fresh draw, from the history as it stands at the turn of the day",
        )
        assertTrue(tomorrow.map { it.id }.toSet().intersect(today.map { it.id }.toSet()).size < 10, "what was heard yesterday mostly waits")
        // Then it holds through that day.
        for (track in tomorrow) history = recordPlay(history, track.id, (day + 1) * 86_400_000 + 3_600_000)
        assertEquals(tomorrow, kept.made(tracks, history, day + 1).tracks(SmartPlaylist.todaysMix))
        // A clock put back draws for that day again rather than showing a list kept for another.
        val back = kept.made(tracks, history, day).tracks(SmartPlaylist.todaysMix)
        assertEquals(day, kept.mixes.day)
        assertEquals(25, back.size)
    }

    @Test fun testAMissingOrDamagedFileKeepsNothing() {
        val tracks = library(40)
        val day = dayNumber(2026, 12, 4)
        assertEquals(DailyMixes(), DailyMixes.read(null))
        for (damaged in listOf("", "not json", "{}", "[]", """{"day":"monday","lists":{}}""", """{"day":20426}""", """{"day":20426,"lists":{"todaysMix":[1,2]}}""", "\u0000\u0001")) {
            assertEquals(DailyMixes(), DailyMixes.read(damaged), damaged)
            assertEquals(25, Kept(DailyMixes.read(damaged)).made(tracks, emptyMap(), day).tracks(SmartPlaylist.todaysMix).size, damaged)
        }

        val kept = Kept()
        val drawn = kept.made(tracks, emptyMap(), day).tracks(SmartPlaylist.todaysMix)
        val saved = kept.mixes.encoded()
        val reopened = Kept(DailyMixes.read(saved))
        assertEquals(kept.mixes, reopened.mixes, "what is written is read back")
        assertEquals(drawn, reopened.made(tracks, mapOf("song-1" to PlayRecord(plays = 4, lastPlayedMillis = day * 86_400_000)), day).tracks(SmartPlaylist.todaysMix))

        // Songs the file names that are not in the library are passed over.
        val stray = Kept(DailyMixes(day, mapOf("todaysMix" to listOf("nowhere", drawn[0].id.rawValue, "song-999", drawn[1].id.rawValue))))
        assertEquals(listOf(drawn[0].id, drawn[1].id), stray.made(tracks, emptyMap(), day).tracks(SmartPlaylist.todaysMix).map { it.id })
        // When none of them is left, the mix is drawn again.
        val lost = Kept(DailyMixes(day, mapOf("todaysMix" to listOf("nowhere", "song-999"))))
        assertEquals(25, lost.made(tracks, emptyMap(), day).tracks(SmartPlaylist.todaysMix).size)
        assertEquals(25, lost.mixes.lists["todaysMix"]?.size)
        // A file from another day is not used.
        val old = Kept(DailyMixes(day - 1, mapOf("todaysMix" to listOf(drawn[0].id.rawValue))))
        assertEquals(25, old.made(tracks, emptyMap(), day).tracks(SmartPlaylist.todaysMix).size)
        assertEquals(day, old.mixes.day)
    }

    @Test fun testAnEmptyDrawIsNotKept() {
        val day = dayNumber(2026, 12, 4)
        val kept = Kept()
        assertTrue(kept.made(emptyList(), emptyMap(), day).tracks(SmartPlaylist.todaysMix).isEmpty())
        assertNull(kept.mixes.lists["todaysMix"])
        // The first songs come in later that day, and the mix is there at once.
        assertEquals(8, kept.made(library(8), emptyMap(), day).tracks(SmartPlaylist.todaysMix).size)
    }

    @Test fun testEachCollectionKeepsItsOwnMix() {
        val day = dayNumber(2026, 12, 4)
        val owned = library(30)
        val demo = (0 until 3).map { sampleTrack(id = "demo-$it", title = "Demo $it", artist = "Demo") }
        val kept = Kept()
        val mine = kept.made(owned, emptyMap(), day, scope = "owned").tracks(SmartPlaylist.todaysMix)
        assertEquals(3, kept.made(demo, emptyMap(), day, scope = "demo").tracks(SmartPlaylist.todaysMix).size)
        assertEquals(mine, kept.made(owned, emptyMap(), day, scope = "owned").tracks(SmartPlaylist.todaysMix))
        assertNotNull(kept.mixes.lists["owned/todaysMix"])
    }

    @Test fun testForgottenFavoritesAreLovedSongsNotHeardForSixtyDays() {
        val day = dayNumber(2026, 12, 4)
        val dayMillis = 86_400_000L
        val start = day * dayMillis
        val tracks = library(9).mapIndexed { index, track -> if (index == 8) track.copy(available = false) else track }
        val history: PlayHistory = mapOf(
            "song-0" to PlayRecord(plays = 5, lastPlayedMillis = start - 90 * dayMillis),
            "song-1" to PlayRecord(plays = 3, lastPlayedMillis = start - 61 * dayMillis),
            // Played often, but lately.
            "song-2" to PlayRecord(plays = 10, lastPlayedMillis = start - 10 * dayMillis),
            // Played twice, but given four stars.
            "song-3" to PlayRecord(plays = 2, lastPlayedMillis = start - 100 * dayMillis, rating = 4),
            // Neither played enough nor liked enough.
            "song-4" to PlayRecord(plays = 2, lastPlayedMillis = start - 200 * dayMillis, rating = 3),
            // Five stars and never counted as heard.
            "song-5" to PlayRecord(plays = 0, lastPlayedMillis = 0, rating = 5),
            // Exactly sixty days before today began is within the sixty days.
            "song-6" to PlayRecord(plays = 4, lastPlayedMillis = start - 60 * dayMillis),
            "song-7" to PlayRecord(plays = 4, lastPlayedMillis = start - 60 * dayMillis - 1),
            "song-8" to PlayRecord(plays = 9, lastPlayedMillis = 1),
        )
        fun ids(history: PlayHistory): List<String> =
            smartPlaylist(SmartPlaylist.forgottenFavorites, tracks, history, day).map { it.id.rawValue }
        assertEquals(listOf("song-0", "song-7", "song-1", "song-3", "song-5"), ids(history), "most played first; the missing song is left off")
        assertEquals("Forgotten Favorites", SmartPlaylist.forgottenFavorites.title)

        // Not a daily list: heard again today, a song leaves it at once.
        val heard = recordPlay(history, tracks[0].id, start + 3_600_000)
        assertEquals(listOf("song-7", "song-1", "song-3", "song-5"), ids(heard))
        val kept = Kept()
        assertEquals(ids(heard), kept.made(tracks, heard, day).tracks(SmartPlaylist.forgottenFavorites).map { it.id.rawValue })
        assertNull(kept.mixes.lists["forgottenFavorites"])

        // On a tie, more stars first, then the one heard longest ago.
        val ties: PlayHistory = mapOf(
            "song-0" to PlayRecord(plays = 3, lastPlayedMillis = start - 70 * dayMillis),
            "song-1" to PlayRecord(plays = 3, lastPlayedMillis = start - 80 * dayMillis),
            "song-2" to PlayRecord(plays = 3, lastPlayedMillis = start - 65 * dayMillis, rating = 4),
        )
        assertEquals(listOf("song-2", "song-1", "song-0"), ids(ties))

        // At most fifty.
        val many = library(80)
        val loved = many.associate { it.id.rawValue to PlayRecord(plays = 3, lastPlayedMillis = 1) }
        assertEquals(50, smartPlaylist(SmartPlaylist.forgottenFavorites, many, loved, day).size)
    }
}
