package app.onepod.core

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Storage.swift.
//
// Settings › Storage: what takes up the phone, the largest first, and what could go.

@Serializable
enum class StoragePart(val title: String) { music("Music"), books("Audiobooks"), podcasts("Podcasts") }

/** Something that can be taken off the phone in one go: an album, a book or a show's episodes. */
data class StorageShare(val title: String, val tracks: List<Track>) {
    val bytes: Long = storedBytes(tracks)
}

fun storedBytes(tracks: List<Track>): Long = tracks.fold(0L) { sum, track ->
    val next = sum + maxOf(0, track.byteLength)
    if (next < sum) Long.MAX_VALUE else next
}

/**
 * The app's own files of one part, grouped as they are listed, the largest first. Songs of the
 * phone's own library are not the app's to remove. `show` is the show an episode is from.
 */
fun storageShares(part: StoragePart, tracks: List<Track>, show: (Track) -> PodcastRef?): List<StorageShare> {
    val own = tracks.filter { it.collection == CollectionKind.owned && !it.id.isFromPhoneLibrary }
    val shares = when (part) {
        StoragePart.music -> groupAlbums(own.filter { !it.isAudiobook && show(it) == null }).map { StorageShare(it.title, it.tracks) }
        StoragePart.books -> groupAudiobooks(own.filter { it.isAudiobook && show(it) == null }).map { StorageShare(it.title, it.tracks) }
        StoragePart.podcasts -> {
            // By its feed: two shows can have one name.
            val byShow = LinkedHashMap<String, Pair<String, MutableList<Track>>>()
            for (track in own) show(track)?.let { byShow.getOrPut(it.feed) { it.title to mutableListOf() }.second += track }
            byShow.values.map { (name, episodes) -> StorageShare(name, episodes) }
        }
    }
    // A stable sort: those of one size stay in the order they are listed.
    return shares.sortedByDescending { it.bytes }
}

/**
 * The spare copies of songs held more than once. The one the menus list is kept. Two recordings can
 * share their names, so a spare is one of the same size, or one that plays as long: the same song in
 * another format. Without an artist the names say too little for that. `seconds` is how long a song
 * plays, 0 when it is not known.
 */
fun spareCopies(tracks: List<Track>, seconds: (Track) -> Double): List<Track> {
    val own = tracks.filter { it.collection == CollectionKind.owned && !it.id.isFromPhoneLibrary && it.available && !it.isAudiobook }
    val copies = SongCopies(own)
    return own.filter { track ->
        val listed = if (track.id in copies.listedAs) copies.copies(track).first() else return@filter false
        if (listed.byteLength == track.byteLength) return@filter true
        if (track.groupingArtist == "Unknown artist") return@filter false
        val length = seconds(track)
        val other = seconds(listed)
        length > 0 && other > 0 && abs(length - other) <= 2
    }
}

/** "1.2 GB", "340 MB", "12 KB": short, for the end of a row. */
fun sizeText(bytes: Long): String {
    val units = listOf("KB", "MB", "GB", "TB")
    var value = maxOf(0, bytes).toDouble() / 1000
    var unit = 0
    while (value >= 999.5 && unit < units.size - 1) {
        value /= 1000
        unit += 1
    }
    // Half to even on the number as it is written, as Foundation's "%.1f" with a locale is. Java's rounds half up.
    val shown = if (unit >= 2 && value < 99.95) BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_EVEN).toPlainString() else value.roundToLong().toString()
    return "${if (bytes > 0 && shown == "0") "1" else shown} ${units[unit]}"
}
