package app.onepod.core

import kotlin.math.ln

// Ported from Native/OnePodCore/Sources/OnePodCore/Similar.swift.

/**
 * Songs that go with one song, the song itself first: a mix made on the spot from what the
 * library knows by itself. Nothing is sent anywhere.
 *
 * Songs of the same genre go best, then those that share its mood, then the artist's own; stars
 * and plays count a little. Songs heard lately are held back, no artist takes over, and one
 * artist does not play twice in a row where that can be avoided. `turn` gives another mix each time.
 * Empty when too few songs go with it to make one.
 */
fun similarSongs(to: Track, tracks: List<Track>, history: PlayHistory, day: Long, turn: Int = 0, limit: Int = 25): List<Track> {
    fun by(track: Track): String = canonicalForm(swiftLowercased(track.groupingArtist))
    val words = genreWords(to.genre).toSet()
    val mood = moodsOfGenre(to.genre).toSet()
    val artist = by(to)
    val artistGenres = tracks.filter { by(it) == artist }.map { genreWords(it.genre) }.filter { it.isNotEmpty() }.toSet()
    val scored = mutableListOf<Pair<Double, Track>>()
    for (track in tracks) {
        if (!track.available || track.id == to.id || track.isAudiobook) continue
        val its = genreWords(track.genre)
        var score = when {
            words.isNotEmpty() && its.toSet() == words -> 6.0
            words.isNotEmpty() && its.any { it in words } -> 4.0
            words.isEmpty() && its.isNotEmpty() && its in artistGenres -> 4.0
            mood.isNotEmpty() && moodsOfGenre(track.genre).any { it in mood } -> 2.0
            else -> 0.0
        }
        if (by(track) == artist) score = maxOf(score, 3.0) + 1
        if (score <= 0) continue
        val record = history[track.id.rawValue] ?: PlayRecord()
        score += record.rating * 0.4 + minOf(2.0, log2(1 + maxOf(0, record.plays).toDouble()) * 0.4)
        // One or two stars were given to be heard less.
        if (record.rating == 1 || record.rating == 2) score *= 0.4
        scored += Pair(score, track)
    }
    if (scored.size < 4) return emptyList()
    // The best three for each one wanted, then a draw among them, so the mix is not always the same.
    val pool = scored.sortedByDescending { it.first }.take(maxOf(0, limit) * 3).map { it.second }
    val salt = mixSalt(to.id.rawValue) + turn.toLong() * 0x9E37_79B9L
    val each = hashMapOf(artist to 1)
    val drawn = mutableListOf<Track>()
    val spare = mutableListOf<Track>()
    for (track in weightedDraw(pool, history, day, salt, limit = pool.size)) {
        val count = each[by(track)] ?: 0
        if (count < 4) {
            each[by(track)] = count + 1
            drawn += track
        } else {
            spare += track
        }
    }
    // A library of few artists still fills the mix.
    val left = (drawn + spare).take(maxOf(0, limit - 1)).toMutableList()
    val mix = mutableListOf(to)
    while (left.isNotEmpty()) {
        val last = by(mix.last())
        mix += left.removeAt(left.indexOfFirst { by(it) != last }.let { if (it < 0) 0 else it })
    }
    return mix
}

/** C's `log2`, exact at the powers of two. Kotlin's is a quotient, and is not. */
private fun log2(value: Double): Double {
    val power = Math.getExponent(value)
    return power + ln(Math.scalb(value, -power)) / ln(2.0)
}
