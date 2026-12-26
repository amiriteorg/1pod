package app.onepod.core

import java.security.SecureRandom
import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Queue.swift. The shuffle is Swift's own,
// step for step, so the same generator gives the same order on both phones.

/**
 * A source of random numbers, as Swift's `RandomNumberGenerator`: each `next` gives 64 random
 * bits, read as unsigned. Swift's `>>` on them is `ushr`, and its wrapping `&+` and `&*` are
 * plain Long arithmetic.
 */
fun interface RandomNumberGenerator {
    fun next(): Long
}

/** Swift's `SystemRandomNumberGenerator`: numbers from the system's secure source. */
class SystemRandomNumberGenerator : RandomNumberGenerator {
    override fun next(): Long = source.nextLong()

    private companion object {
        val source = SecureRandom()
    }
}

/** The high 64 bits of the 128-bit product of two unsigned 64-bit numbers. */
private fun unsignedMultiplyHigh(a: Long, b: Long): Long =
    Math.multiplyHigh(a, b) + ((a shr 63) and b) + ((b shr 63) and a)

/**
 * Swift's `next(upperBound:)` for a 64-bit bound, read as unsigned: Lemire's nearly divisionless
 * method. One `next()`, multiplied full width by the bound; while the low half is below
 * `(0 &- bound) % bound`, another. The high half is the answer.
 */
internal fun RandomNumberGenerator.next(upperBound: Long): Long {
    require(upperBound != 0L) { "upperBound cannot be zero." }
    var random = next()
    var low = random * upperBound
    var high = unsignedMultiplyHigh(random, upperBound)
    if (java.lang.Long.compareUnsigned(low, upperBound) < 0) {
        val threshold = java.lang.Long.remainderUnsigned(-upperBound, upperBound)
        while (java.lang.Long.compareUnsigned(low, threshold) < 0) {
            random = next()
            low = random * upperBound
            high = unsignedMultiplyHigh(random, upperBound)
        }
    }
    return high
}

/**
 * Swift's `shuffle(using:)`: Fisher–Yates from the front. Each place, with `amount` counting down
 * from the count to 2, swaps with the one `Int.random(in: 0..<amount)` further on.
 */
internal fun <T> MutableList<T>.shuffle(using: RandomNumberGenerator) {
    if (size <= 1) return
    var amount = size
    var currentIndex = 0
    while (amount > 1) {
        val random = using.next(upperBound = amount.toLong()).toInt()
        amount -= 1
        java.util.Collections.swap(this, currentIndex, currentIndex + random)
        currentIndex += 1
    }
}

/** What `playOrder` answers: the list in the order it plays, and where the chosen song is in it. */
data class PlayOrder(val tracks: List<Track>, val index: Int)

/**
 * The order a list plays in, when a song of it is chosen, and where in that order the song is.
 *
 * With shuffle off it is the list as shown, so next and previous walk it as it reads. With songs
 * shuffled the chosen song comes first and the rest follow in any order. With albums shuffled the
 * chosen song's album comes first, from that song, and the other albums follow in any order, each
 * one's songs in order. The songs of the chosen album before the chosen one go last. Places in the
 * list are used, not ids, so a song listed twice is played twice.
 */
fun playOrder(list: List<Track>, from: Int, shuffle: ShuffleMode, using: RandomNumberGenerator): PlayOrder {
    if (from !in list.indices) return PlayOrder(list, maxOf(0, minOf(from, list.size - 1)))
    return when (shuffle) {
        ShuffleMode.off -> PlayOrder(list, from)
        ShuffleMode.songs -> {
            val rest = list.indices.filter { it != from }.toMutableList()
            rest.shuffle(using)
            PlayOrder(listOf(list[from]) + rest.map { list[it] }, 0)
        }
        ShuffleMode.albums -> {
            val groups = mutableListOf<MutableList<Int>>()
            val groupOf = HashMap<AlbumKey, Int>()
            for (position in list.indices) {
                val key = AlbumKey(artist = list[position].groupingArtist, title = list[position].album)
                val group = groupOf[key]
                if (group != null) {
                    groups[group] += position
                } else {
                    groupOf[key] = groups.size
                    groups += mutableListOf(position)
                }
            }
            val chosen = groupOf[AlbumKey(artist = list[from].groupingArtist, title = list[from].album)] ?: 0
            val own = groups[chosen]
            val split = own.indexOf(from).takeIf { it >= 0 } ?: 0
            val others = groups.indices.filter { it != chosen }.map { groups[it] }.toMutableList()
            others.shuffle(using)
            val order = own.subList(split, own.size) + others.flatten() + own.subList(0, split)
            PlayOrder(order.map { list[it] }, 0)
        }
    }
}

/** `playOrder` with numbers from the system's secure source. */
fun playOrder(list: List<Track>, from: Int, shuffle: ShuffleMode): PlayOrder =
    playOrder(list, from, shuffle, SystemRandomNumberGenerator())

/** What `SavedQueue.restored` answers: the list again, where in it the song is, and the list as it was shown. */
data class RestoredQueue(val tracks: List<Track>, val index: Int, val source: List<Track>?)

/**
 * The list being played, as it is kept for the next start. The phone closes apps that are not in
 * use, and without this the song came back alone: next went on through the whole library.
 */
@Serializable
data class SavedQueue(
    /** In the order they play. */
    val tracks: List<TrackID>,
    /** The same songs in the order they were shown, so switching Shuffle off still puts them back. */
    val source: List<TrackID>? = null,
    /** Where in the list it was. A song listed twice needs it. */
    val index: Int? = null,
) {
    /**
     * The list again, as far as its songs are still here. Nothing when the song that comes back is
     * not in it: then it is not the list that song was playing from.
     */
    fun restored(playing: TrackID, from: Map<TrackID, Track>): RestoredQueue? {
        val kept = tracks.indices.filter { tracks[it] in from }
        val place = kept.indexOfFirst { it == index && tracks[it] == playing }.takeIf { it >= 0 }
            ?: kept.indexOfFirst { tracks[it] == playing }.takeIf { it >= 0 }
            ?: return null
        return RestoredQueue(kept.mapNotNull { from[tracks[it]] }, place, source?.mapNotNull { from[it] })
    }
}
