package app.onepod.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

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

    // MARK: Genre and mood mixes

    /** Songs in the order they were added: so many of each genre, by six artists. */
    private fun songs(vararg counts: Pair<String, Int>): List<Track> {
        val tracks = mutableListOf<Track>()
        for ((genre, count) in counts) {
            repeat(count) {
                val number = tracks.size
                tracks += sampleTrack(id = "song-$number", title = "Song $number", album = "Album ${number % 9}", artist = "Artist ${number % 6}").copy(genre = genre)
            }
        }
        return tracks
    }

    @Test fun testMoodsComeFromWholeWordsOfTheGenreName() {
        val chill = Mood.chill
        val energy = Mood.energy
        val feelGood = Mood.feelGood
        val focus = Mood.focus
        val expected = listOf(
            "Ambient" to listOf(chill, focus), "Chill" to listOf(chill), "Lo-Fi" to listOf(chill, focus), "lofi" to listOf(chill, focus),
            "Downtempo" to listOf(chill), "Lo-Fi Hip Hop" to listOf(chill, focus), "Trip-Hop" to listOf(chill), "Deep House" to listOf(chill, energy),
            "Rock" to listOf(energy), "Classic Rock" to listOf(energy), "HEAVY METAL" to listOf(energy), "Punk" to listOf(energy), "EDM" to listOf(energy),
            "Dance" to listOf(energy), "Techno" to listOf(energy), "House" to listOf(energy), "Drum & Bass" to listOf(energy), "Drum and Bass" to listOf(energy),
            "Drum'n'Bass" to listOf(energy), "Hip-Hop" to listOf(energy), "Hip Hop/Rap" to listOf(energy), "Rap" to listOf(energy),
            "Pop" to listOf(feelGood), "K-Pop" to listOf(feelGood), "Disco" to listOf(feelGood), "Funk" to listOf(feelGood), "Soul" to listOf(feelGood),
            "R&B" to listOf(feelGood), "Reggae" to listOf(feelGood), "Latin" to listOf(feelGood), "Música Latina" to listOf(feelGood), "Dancehall" to listOf(feelGood),
            "Classical" to listOf(focus), "Neoclassical" to listOf(focus), "Instrumental" to listOf(focus), "Piano" to listOf(focus),
            "Soundtrack" to listOf(focus), "Original Score" to listOf(focus), "Post-Rock" to listOf(focus),
            "Dance Pop" to listOf(energy, feelGood), "Pop Punk" to listOf(energy, feelGood), "Soft Rock" to listOf(chill, feelGood),
            // Whole words only, and a genre the table does not name is in no mood.
            "Rockabilly" to emptyList(), "Popcorn" to emptyList(), "Housewife Blues" to emptyList(), "Electronic" to emptyList(), "Blues" to emptyList(), "" to emptyList(), "  &  " to emptyList(),
        )
        for ((genre, moods) in expected) assertEquals(moods, moodsOfGenre(genre), genre)
        assertEquals(listOf("Chill", "Energy", "Feel Good", "Focus"), Mood.entries.map { it.title })
    }

    @Test fun testGenreMixesAreTheBiggestGenresWithTenSongs() {
        var tracks = songs(
            "Rock" to 20, "rock" to 10, "Pop" to 20, "Reggae" to 16, "Techno" to 15, "Soul" to 14, "Funk" to 13,
            "Jazz" to 12, "Ambient" to 11, "Disco" to 10, "Folk" to 9, "Blues" to 10, "" to 30,
        )
        // One blues song is missing, which leaves nine that can play.
        val missing = tracks.indexOfFirst { it.genre == "Blues" }
        tracks = tracks.mapIndexed { index, track -> if (index == missing) track.copy(available = false) else track }
        val made = Kept().made(tracks, emptyMap(), dayNumber(2026, 12, 4))

        // Nine genres have ten songs that play. The eight with the most get a mix, listed A to Z,
        // spelled as the Genres page spells them.
        assertEquals(listOf("Ambient Mix", "Funk Mix", "Jazz Mix", "Pop Mix", "Reggae Mix", "Rock Mix", "Soul Mix", "Techno Mix"), made.genreMixes.map { it.mix.title })
        assertEquals(listOf(11, 13, 12, 20, 16, 25, 14, 15), made.genreMixes.map { it.tracks.size })
        assertTrue("Rock" in LibraryIndex.of(tracks).genres)
        for (list in made.genreMixes) {
            val name = (list.mix as? DailyMix.ByGenre)?.name ?: fail("${list.mix}")
            assertTrue(list.tracks.all { it.genre.lowercase() == name.lowercase() && it.available }, name)
            assertEquals(list.tracks.size, list.tracks.map { it.id }.toSet().size, "$name repeats a song")
            val artists = list.tracks.map { it.artist }
            assertFalse(artists.zipWithNext().any { (a, b) -> a == b }, "$name: one artist twice in a row: $artists")
            assertEquals(list.tracks, made.tracks(list.mix))
        }
        assertTrue(made.tracks(DailyMix.ByGenre("Disco")).isEmpty(), "the ninth genre has no mix")
        assertTrue(made.tracks(DailyMix.ByGenre("Blues")).isEmpty(), "nine songs that play are not enough")

        // Each mix has a draw of its own: a genre and a mood made of the same songs give two lists.
        val alone = songs("Rock" to 40)
        val both = Kept().made(alone, emptyMap(), dayNumber(2026, 12, 4))
        assertTrue(alone.map { it.id }.containsAll(both.tracks(DailyMix.ByGenre("Rock")).map { it.id }))
        assertNotEquals(both.tracks(DailyMix.ByMood(Mood.energy)).map { it.id }, both.tracks(DailyMix.ByGenre("Rock")).map { it.id })
    }

    @Test fun testMoodMixesNeedTenSongs() {
        var tracks = songs("Classical" to 5, "Piano" to 4, "Hip-Hop" to 6, "Punk" to 6, "Electronic" to 30, "Soundtrack" to 1)
        tracks = tracks.mapIndexed { index, track -> if (index == tracks.size - 1) track.copy(available = false) else track }
        val kept = Kept()
        val day = dayNumber(2026, 12, 4)
        var made = kept.made(tracks, emptyMap(), day)
        assertEquals(listOf<DailyMix>(DailyMix.ByMood(Mood.energy)), made.moodMixes.map { it.mix }, "Focus has nine songs that play")
        assertEquals("Energy Mix", made.moodMixes.firstOrNull()?.mix?.title)
        assertEquals(setOf("Hip-Hop", "Punk"), made.tracks(DailyMix.ByMood(Mood.energy)).map { it.genre }.toSet())
        assertEquals(listOf<DailyMix>(DailyMix.ByGenre("Electronic")), made.genreMixes.map { it.mix }, "only Electronic has ten songs of one genre")

        // A tenth focus song comes in, and the Focus Mix is there the same day.
        tracks = tracks.mapIndexed { index, track -> if (index == tracks.size - 1) track.copy(available = true) else track }
        made = kept.made(tracks, emptyMap(), day)
        assertEquals(listOf<DailyMix>(DailyMix.ByMood(Mood.energy), DailyMix.ByMood(Mood.focus)), made.moodMixes.map { it.mix })
        assertEquals(10, made.tracks(DailyMix.ByMood(Mood.focus)).size)
        assertEquals("Feel Good Mix", DailyMix.ByMood(Mood.feelGood).title)
        assertEquals("Hip-Hop Mix", DailyMix.ByGenre("Hip-Hop").title)
    }

    @Test fun testGenreAndMoodMixesHoldAllDayAndChangeTomorrow() {
        val tracks = songs("Rock" to 40, "Funk" to 15, "Disco" to 20, "Jazz" to 12)
        val day = dayNumber(2026, 12, 4)
        var history: PlayHistory = emptyMap()
        val kept = Kept()
        val morning = kept.made(tracks, history, day)
        assertEquals(listOf("Disco Mix", "Funk Mix", "Jazz Mix", "Rock Mix"), morning.genreMixes.map { it.mix.title })
        assertEquals(listOf("Chill Mix", "Energy Mix", "Feel Good Mix"), morning.moodMixes.map { it.mix.title })
        assertEquals(1 + 4 + 3, kept.mixes.lists.size, "Today's Mix, four genres and three moods are kept")

        // Everything in every mix is played at noon. The mixes hold.
        val noon = day * 86_400_000 + 12 * 3_600_000
        for (list in morning.genreMixes + morning.moodMixes) {
            for (track in list.tracks) history = recordPlay(history, track.id, noon)
        }
        val evening = kept.made(tracks, history, day)
        assertEquals(morning.genreMixes, evening.genreMixes)
        assertEquals(morning.moodMixes, evening.moodMixes)

        // The next day they are drawn again. Where a pool has more than 25 songs, the songs not
        // heard yesterday come first.
        val tomorrow = kept.made(tracks, history, day + 1)
        assertNotEquals(morning.tracks(DailyMix.ByGenre("Rock")).map { it.id }, tomorrow.tracks(DailyMix.ByGenre("Rock")).map { it.id })
        assertNotEquals(morning.tracks(DailyMix.ByMood(Mood.feelGood)).map { it.id }, tomorrow.tracks(DailyMix.ByMood(Mood.feelGood)).map { it.id })
        assertNotEquals(morning.tracks(DailyMix.ByMood(Mood.energy)).map { it.id }, tomorrow.tracks(DailyMix.ByMood(Mood.energy)).map { it.id })
        val unheard = tracks.filter { it.genre == "Rock" && history[it.id.rawValue] == null }.map { it.id }
        assertFalse(unheard.isEmpty())
        assertTrue(tomorrow.tracks(DailyMix.ByGenre("Rock")).map { it.id }.containsAll(unheard), "the rock songs no mix played yesterday are in")
    }

    @Test fun testThePlaylistsPageListsTheMixesInOrder() {
        val song = sampleTrack(id = "one")
        val all = SmartPlaylist.entries.associateWith { listOf(song) }
        var made = MadePlaylists(
            smart = all,
            genreMixes = listOf(MixList(DailyMix.ByGenre("Rock"), listOf(song))),
            moodMixes = listOf(MixList(DailyMix.ByMood(Mood.chill), listOf(song))),
        )
        assertEquals(
            listOf(
                PlaylistsRow.OnTheGo, PlaylistsRow.Own(0), PlaylistsRow.Own(1), PlaylistsRow.Smart(SmartPlaylist.todaysMix), PlaylistsRow.GenreMixes, PlaylistsRow.MoodMixes,
                PlaylistsRow.Smart(SmartPlaylist.recentlyAdded), PlaylistsRow.Smart(SmartPlaylist.mostPlayed), PlaylistsRow.Smart(SmartPlaylist.recentlyPlayed),
                PlaylistsRow.Smart(SmartPlaylist.unplayed), PlaylistsRow.Smart(SmartPlaylist.lossless), PlaylistsRow.Smart(SmartPlaylist.topRated),
                PlaylistsRow.Smart(SmartPlaylist.forgottenFavorites), PlaylistsRow.Media(0), PlaylistsRow.Media(1),
            ),
            playlistsRows(own = 2, made = made, media = 2),
        )
        // Lists with nothing in them are left off; On-The-Go and the listener's own playlists stay.
        made = made.copy(
            smart = all + mapOf(SmartPlaylist.todaysMix to emptyList(), SmartPlaylist.lossless to emptyList()) - SmartPlaylist.topRated,
            moodMixes = emptyList(),
        )
        assertEquals(
            listOf(
                PlaylistsRow.OnTheGo, PlaylistsRow.Own(0), PlaylistsRow.GenreMixes, PlaylistsRow.Smart(SmartPlaylist.recentlyAdded), PlaylistsRow.Smart(SmartPlaylist.mostPlayed),
                PlaylistsRow.Smart(SmartPlaylist.recentlyPlayed), PlaylistsRow.Smart(SmartPlaylist.unplayed), PlaylistsRow.Smart(SmartPlaylist.forgottenFavorites),
            ),
            playlistsRows(own = 1, made = made, media = 0),
        )
        assertEquals(listOf<PlaylistsRow>(PlaylistsRow.OnTheGo), playlistsRows(own = 0, made = MadePlaylists(), media = 0))
        assertEquals(listOf<PlaylistsRow>(PlaylistsRow.OnTheGo), playlistsRows(own = -3, made = MadePlaylists(), media = -1))

        // From a library: a mix row is there only when it has a mix behind it.
        val library = Kept().made(songs("Rock" to 12, "Jazz" to 3), emptyMap(), dayNumber(2026, 12, 4))
        assertEquals(
            listOf(PlaylistsRow.OnTheGo, PlaylistsRow.Smart(SmartPlaylist.todaysMix), PlaylistsRow.GenreMixes, PlaylistsRow.MoodMixes, PlaylistsRow.Smart(SmartPlaylist.recentlyAdded), PlaylistsRow.Smart(SmartPlaylist.unplayed)),
            playlistsRows(own = 0, made = library, media = 0),
        )
    }

    @Test fun testTheMixPagesAreTitledAndKeepTheirPlace() {
        val pages: List<Page> = listOf(
            Page.GenreMixes(index = 2), Page.MoodMixes(index = 1), Page.Mix(DailyMix.ByGenre("Hip-Hop"), index = 3),
            Page.Mix(DailyMix.ByMood(Mood.feelGood), index = 0), Page.Playlist(SmartPlaylist.forgottenFavorites, index = 4),
        )
        assertEquals(listOf("Genre Mixes", "Mood Mixes", "Hip-Hop Mix", "Feel Good Mix", "Forgotten Favorites"), pages.map { it.title })
        assertEquals(listOf(2, 1, 3, 0, 4), pages.map { it.index })
        assertEquals(
            listOf(Page.GenreMixes(7), Page.MoodMixes(7), Page.Mix(DailyMix.ByGenre("Hip-Hop"), 7), Page.Mix(DailyMix.ByMood(Mood.feelGood), 7), Page.Playlist(SmartPlaylist.forgottenFavorites, 7)),
            pages.map { it.replacingIndex(7) },
        )
        for (page in pages) {
            assertEquals(page, storedJson.decodeFromString(Page.serializer(), storedJson.encodeToString(Page.serializer(), page)))
            assertTrue(menuRows(page, library(30), CollectionKind.owned, PlayerSettings()).isEmpty(), "the app fills $page")
        }

        // MENU goes back to the row the page was opened from.
        val tracks = library(30)
        val state = NavigationState(
            surface = Surface.player, page = Page.Mix(DailyMix.ByGenre("Rock"), index = 5),
            backStack = listOf(Page.Home(1), Page.Music(1), Page.Playlists(3), Page.GenreMixes(2)), collection = CollectionKind.owned, selectedTrackID = null,
        )
        val back = reduce(state, NavCommand.Menu, tracks).state
        assertEquals(Page.GenreMixes(index = 2), back.page)
        assertEquals(Page.Playlists(index = 3), reduce(back, NavCommand.Menu, tracks).state.page)
    }

    @Test fun testPlaysAndStarsOnACopyCountForTheListedOne() {
        val flac = TrackID.of("flac")!!
        val mp3 = TrackID.of("mp3")!!
        val m4a = TrackID.of("m4a")!!
        val history: PlayHistory = mapOf(
            "mp3" to PlayRecord(plays = 3, lastPlayedMillis = 500, rating = 2),
            "m4a" to PlayRecord(plays = 1, lastPlayedMillis = 900, rating = 5),
            "flac" to PlayRecord(plays = 2, lastPlayedMillis = 700, rating = 3),
            "other" to PlayRecord(plays = 9, lastPlayedMillis = 1, rating = 1),
        )
        val counted = countingCopies(history, mapOf(mp3 to flac, m4a to flac))
        assertEquals(PlayRecord(plays = 6, lastPlayedMillis = 900, rating = 5), counted["flac"], "plays added, the latest play, the most stars")
        assertEquals(history["mp3"], counted["mp3"], "a copy keeps its own record")
        assertEquals(history["other"], counted["other"])
        // A listed song never played itself takes its copy's record.
        assertEquals(PlayRecord(plays = 1, lastPlayedMillis = 5), countingCopies(mapOf("mp3" to PlayRecord(plays = 1, lastPlayedMillis = 5)), mapOf(mp3 to flac))["flac"])
        // Nothing played on a copy: the history as it was.
        val untouched = mapOf("flac" to PlayRecord(plays = 1))
        assertTrue(countingCopies(untouched, mapOf(mp3 to flac)) === untouched)
        // Plays do not wrap round.
        assertEquals(
            Int.MAX_VALUE,
            countingCopies(mapOf("mp3" to PlayRecord(plays = Int.MAX_VALUE), "flac" to PlayRecord(plays = 5)), mapOf(mp3 to flac))["flac"]?.plays,
        )
    }

    @Test fun testTheListsAndMixesCountPlaysOnACopy() {
        // The menus list the FLAC. The MP3 copy, from before the FLAC was added, is the one played and rated.
        val day = dayNumber(2026, 12, 4)
        val mp3 = sampleTrack(id = "mp3", title = "Shout", album = "Big Chair", artist = "Tears for Fears").copy(format = AudioFormat.mp3)
        val flac = sampleTrack(id = "flac", title = "Shout", album = "Big Chair", artist = "Tears for Fears").copy(format = AudioFormat.flac)
        val all = listOf(mp3, flac) + library(30)
        val copies = SongCopies(all)
        val tracks = copies.listed
        assertFalse(mp3 in tracks)
        var history: PlayHistory = emptyMap()
        repeat(3) { history = recordPlay(history, mp3.id, (day - 70) * 86_400_000) }
        history = setRating(history, mp3.id, 5).first

        val cache = MadePlaylistsCache()
        var kept = DailyMixes()
        val (made, afterMade) = cache.playlists(tracks, history, day, "owned", kept, copies = copies.listedAs)
        kept = afterMade
        assertEquals(listOf(flac), made.tracks(SmartPlaylist.topRated))
        assertEquals(listOf(flac), made.tracks(SmartPlaylist.mostPlayed))
        assertEquals(listOf(flac), made.tracks(SmartPlaylist.forgottenFavorites))
        assertFalse(flac in made.tracks(SmartPlaylist.unplayed))

        // A play on the copy is counted at once: the lists are made again.
        history = recordPlay(history, mp3.id, day * 86_400_000 + 3_600_000)
        val after = cache.playlists(tracks, history, day, "owned", kept, copies = copies.listedAs).first
        assertEquals(flac, after.tracks(SmartPlaylist.recentlyPlayed).first())
        assertTrue(after.tracks(SmartPlaylist.forgottenFavorites).isEmpty(), "heard today, it is not forgotten")

        // Without the copies, the listed song looked unplayed and unrated.
        val plain = MadePlaylistsCache().playlists(tracks, history, day, "owned", DailyMixes()).first
        assertTrue(plain.tracks(SmartPlaylist.topRated).isEmpty())
        assertTrue(flac in plain.tracks(SmartPlaylist.unplayed))
    }

    @Test fun testMadePlaylistsForTenThousandSongsAreBuiltOnce() {
        val genres = listOf(
            "Rock", "Pop", "Hip-Hop", "Jazz", "Classical", "Ambient", "Techno", "Soul", "Folk", "Metal",
            "Reggae", "Latin", "Punk", "Disco", "Soundtrack", "Blues", "Country", "House", "Funk", "Lo-Fi",
        )
        val tracks = library(10_000, genres = genres + listOf("", "Electronic"))
        var history: PlayHistory = emptyMap()
        val day = dayNumber(2026, 12, 4)
        history = tracks.withIndex().filter { it.index % 3 == 0 }.associate { (place, track) ->
            track.id.rawValue to PlayRecord(plays = place % 7, lastPlayedMillis = (day - place % 120) * 86_400_000, rating = place % 6)
        }
        val cache = MadePlaylistsCache()
        var kept = DailyMixes()

        var started = System.nanoTime()
        val (first, afterFirst) = cache.playlists(tracks, history, day, "owned", kept)
        kept = afterFirst
        val build = (System.nanoTime() - started) / 1e6
        assertEquals(8, first.genreMixes.size)
        assertEquals(4, first.moodMixes.size)
        assertEquals(25, first.tracks(SmartPlaylist.todaysMix).size)

        // The page drawn again at each turn of the wheel: nothing is sorted or drawn again.
        started = System.nanoTime()
        repeat(200) { kept = cache.playlists(tracks, history, day, "owned", kept).second }
        val redraws = (System.nanoTime() - started) / 1e6
        assertTrue(redraws < 50, "200 redraws of the same library and history took $redraws ms")

        // A play changes the history: the smart lists are made again, the mixes come from the file.
        history = recordPlay(history, tracks[1].id, day * 86_400_000 + 3_600_000)
        started = System.nanoTime()
        val played = cache.playlists(tracks, history, day, "owned", kept).first
        val afterPlay = (System.nanoTime() - started) / 1e6
        assertEquals(first.genreMixes, played.genreMixes)
        assertEquals(first.tracks(SmartPlaylist.todaysMix), played.tracks(SmartPlaylist.todaysMix))

        println(String.format(java.util.Locale.ROOT, "Made playlists, 10,000 songs: first build %.1f ms, after a play %.1f ms, 200 redraws %.2f ms in all", build, afterPlay, redraws))
    }
}
