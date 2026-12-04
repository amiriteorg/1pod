package app.onepod.core

import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/MediaLibrary.swift. The iPhone reads its iTunes
// library; Android reads the phone's own music library, the media store. This file holds only the
// data shapes and the rules: which rows become tracks, their ids, names, formats and order. The
// app's PhoneLibrary.kt is the only place that asks the media store anything.
//
// Left out, as the media store has no counterpart: iCloud and Apple Music items, the opt-in that
// plays them through the system's player (`apple-` ids, `apple-music://` addresses), and the counts
// of what is in the cloud or not downloaded.

/**
 * One row of `MediaStore.Audio.Media`, column for column as the phone hands it over. Nothing is
 * cleaned yet; `mediaLibraryItem` does that.
 */
data class MediaStoreRow(
    /** `_ID`. */
    val id: Long,
    /** `TITLE`. The file's name without its extension where the file has no title. */
    val title: String? = null,
    /** `ARTIST`. `<unknown>` on older phones where there is none. */
    val artist: String? = null,
    /** `ALBUM`. */
    val album: String? = null,
    /** `ALBUM_ARTIST`. Read from API 30. */
    val albumArtist: String? = null,
    /** `ALBUM_ID`. */
    val albumID: Long = 0,
    /** `COMPILATION`, a number as text. Read from API 30. */
    val compilation: String? = null,
    /** `TRACK`: the disc times 1000 plus the number on it. */
    val track: Int = 0,
    /** `CD_TRACK_NUMBER`, as the tag has it: "3" or "3/12". Read from API 30. */
    val cdTrackNumber: String? = null,
    /** `DISC_NUMBER`, as the tag has it: "1" or "1/2". Read from API 30. */
    val discNumber: String? = null,
    /** `DURATION`, in milliseconds. */
    val durationMillis: Long = 0,
    /** `MIME_TYPE`. */
    val mimeType: String? = null,
    /** `DISPLAY_NAME`: the file's name. */
    val displayName: String? = null,
    /** `IS_MUSIC`. */
    val isMusic: Int = 0,
    /** `IS_AUDIOBOOK`. */
    val isAudiobook: Int = 0,
    /** `IS_DRM`. Read from API 30. */
    val isDrm: Int = 0,
    /** `DATE_ADDED`, in seconds. */
    val dateAddedSeconds: Long = 0,
    /** `GENRE` from API 30; on API 29 the app reads it from the genre tables. */
    val genre: String? = null,
)

/**
 * A snapshot of one entry from the phone's media store, with its numbers read. Swift's
 * `MediaLibraryItem`: the iPhone's `assetURL` becomes the file's name and MIME type, which give
 * its format, and `hasProtectedAsset` becomes `isProtected`.
 */
data class MediaLibraryItem(
    /** The media store's `_ID`. The iPhone's persistent ID. */
    val persistentID: Long,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val isCompilation: Boolean = false,
    val disc: Int = 1,
    val trackNumber: Int = 0,
    /** Seconds. */
    val duration: Double = 0.0,
    val mimeType: String? = null,
    val displayName: String? = null,
    /** Copy-protected (`IS_DRM`): 1Pod does not play it. */
    val isProtected: Boolean = false,
    val isMusic: Boolean = true,
    val isAudiobook: Boolean = false,
    val dateAddedMillis: Long = 0,
    val genre: String? = null,
    /** The media store's album, whose cover the album's songs share. 0 when it has none. */
    val albumID: Long = 0,
)

/** Identifies a playlist from the phone's own music library on the navigation stack. */
@Serializable
data class MediaLibraryPlaylistRef(val id: String, val title: String)

/** Raw playlist metadata and its members' ids, in play order, read from the media store. */
data class MediaLibraryPlaylistInput(
    val persistentID: Long,
    val name: String?,
    val itemPersistentIDs: List<Long>,
)

/** A playlist whose entries have been filtered to playable songs in the scan. */
data class MediaLibraryPlaylist(val ref: MediaLibraryPlaylistRef, val trackIDs: List<TrackID>)

/** Result of scanning the phone's own music library. */
data class MediaLibraryScan(
    val tracks: List<Track> = emptyList(),
    val audiobooks: List<Track> = emptyList(),
    /** `content://media/external/audio/media/<id>` addresses. */
    val urls: Map<TrackID, String> = emptyMap(),
    /** Seconds. */
    val durations: Map<TrackID, Double> = emptyMap(),
    val playlists: List<MediaLibraryPlaylist> = emptyList(),
    /** Copy-protected files, left out. */
    val skippedProtected: Int = 0,
    /** Files in a format 1Pod does not play, or with no usable id, left out. */
    val skippedUnavailable: Int = 0,
) {
    val skippedTotal: Int get() = skippedProtected + skippedUnavailable

    companion object {
        val empty = MediaLibraryScan()
    }
}

/** The media store's own text for a name it does not know. */
private const val unknownName = "<unknown>"

/**
 * A media store row as a library item: the disc and number read from where the tag put them,
 * the flags as booleans, and the times in the units the rest of 1Pod uses.
 */
fun mediaLibraryItem(row: MediaStoreRow): MediaLibraryItem {
    val (disc, number) = mediaStoreNumbers(row.track, row.cdTrackNumber, row.discNumber)
    return MediaLibraryItem(
        persistentID = row.id,
        title = row.title,
        artist = row.artist,
        album = row.album,
        albumArtist = row.albumArtist,
        isCompilation = mediaStoreFlag(row.compilation),
        disc = disc,
        trackNumber = number,
        duration = if (row.durationMillis > 0) row.durationMillis / 1000.0 else 0.0,
        mimeType = row.mimeType,
        displayName = row.displayName,
        isProtected = row.isDrm != 0,
        isMusic = row.isMusic != 0,
        isAudiobook = row.isAudiobook != 0,
        dateAddedMillis = row.dateAddedSeconds * 1000,
        genre = row.genre,
        albumID = row.albumID,
    )
}

/**
 * The disc and the number on it. The tag's own fields come first, where the phone has them
 * ("3/12" is 3). Otherwise `TRACK` holds both, as the disc times 1000 plus the number.
 */
fun mediaStoreNumbers(track: Int, cdTrackNumber: String?, discNumber: String?): Pair<Int, Int> {
    val combined = if (track > 0) track else 0
    val number = leadingNumber(cdTrackNumber) ?: (combined % 1000)
    val disc = leadingNumber(discNumber) ?: (combined / 1000)
    return Pair(maxOf(1, disc), maxOf(0, number))
}

/** A media store flag written as text: a number other than 0, or "true". */
fun mediaStoreFlag(raw: String?): Boolean {
    val text = raw?.let(::trimmingWhitespacesAndNewlines) ?: return false
    if (text.equals("true", ignoreCase = true)) return true
    return leadingNumber(text)?.let { it != 0 } ?: false
}

/** The whole number a field starts with: "3/12" is 3, " 07 " is 7. Null when it starts with none. */
private fun leadingNumber(raw: String?): Int? {
    val text = raw?.let(::trimmingWhitespacesAndNewlines) ?: return null
    val digits = text.takeWhile { it in '0'..'9' }
    if (digits.isEmpty()) return null
    return digits.trimStart('0').ifEmpty { "0" }.take(9).toInt()
}

/** Stable track id for an entry of the phone's music library: `phone-<id>` or `phone-book-<id>`. */
fun mediaLibraryTrackID(persistentID: Long, audiobook: Boolean = false): TrackID? {
    if (persistentID <= 0) return null
    return TrackID.of((if (audiobook) "phone-book-" else "phone-") + persistentID)
}

/** The media store id in a `phone-` or `phone-book-` track id. */
fun mediaLibraryPersistentID(id: TrackID): Long? {
    for (prefix in listOf("phone-book-", "phone-")) {
        if (id.rawValue.startsWith(prefix)) {
            val digits = id.rawValue.substring(prefix.length)
            if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return null
            return digits.toLongOrNull()?.takeIf { it > 0 }
        }
    }
    return null
}

/** Where an entry of the phone's music library plays from: the media store, on the phone. */
fun mediaLibraryURL(persistentID: Long): String = "content://media/external/audio/media/$persistentID"

/** Whether an address is one of the phone's music library, on the phone and never the network. */
fun mediaLibraryURLIsPlayable(url: String?): Boolean {
    url ?: return false
    if (!url.startsWith("content://", ignoreCase = true)) return false
    val authority = url.substring("content://".length).takeWhile { it != '/' && it != '?' && it != '#' }
    return authority == "media"
}

/**
 * The format of a file in the media store: from its name's extension first, as on the iPhone, then
 * from its MIME type. An MP4 file with no telling extension is an M4B when it is a book. Null for a
 * format 1Pod does not list, which is then left out of the library.
 */
fun mediaLibraryFormat(mimeType: String?, displayName: String?, audiobook: Boolean = false): AudioFormat? {
    val name = displayName.orEmpty()
    val dot = name.lastIndexOf('.')
    if (dot > 0 && dot < name.length - 1) {
        AudioFormat.fromExtension(name.substring(dot + 1))?.let { return it }
    }
    val mime = mimeType?.substringBefore(';')?.let(::trimmingWhitespacesAndNewlines)?.lowercase() ?: return null
    return when (mime) {
        "audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mpeg", "audio/x-mp3", "audio/mpa" -> AudioFormat.mp3
        "audio/flac", "audio/x-flac" -> AudioFormat.flac
        "audio/x-m4b", "audio/m4b" -> AudioFormat.m4b
        "audio/mp4", "audio/x-m4a", "audio/m4a", "audio/mp4a-latm" -> if (audiobook) AudioFormat.m4b else AudioFormat.m4a
        "audio/aac", "audio/x-aac", "audio/aacp", "audio/aac-adts" -> AudioFormat.aac
        "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> AudioFormat.wav
        "audio/aiff", "audio/x-aiff" -> AudioFormat.aiff
        "audio/ogg", "application/ogg", "audio/x-ogg", "audio/vorbis" -> AudioFormat.ogg
        "audio/opus" -> AudioFormat.opus
        else -> null
    }
}

/** Converts one media store entry into a 1Pod track. Null when it is left out. */
fun mediaLibraryTrack(item: MediaLibraryItem): Track? = mediaLibraryTrackAndURL(item)?.first

/**
 * Converts one media store entry into a 1Pod track and the address it plays from. Only music and
 * books are taken, and only files that are not copy-protected and are in a format 1Pod lists.
 */
fun mediaLibraryTrackAndURL(item: MediaLibraryItem): Pair<Track, String>? {
    if (!(item.isMusic || item.isAudiobook) || item.persistentID <= 0 || item.isProtected) return null
    val audiobook = item.isAudiobook && !item.isMusic
    val format = mediaLibraryFormat(item.mimeType, item.displayName, audiobook) ?: return null
    val id = mediaLibraryTrackID(item.persistentID, audiobook) ?: return null

    val title = trimmedText(item.title) ?: "Untitled"
    val rawArtist = trimmedText(item.artist)
    val rawAlbumArtist = trimmedText(item.albumArtist)
    val artist = rawArtist ?: rawAlbumArtist ?: "Unknown artist"
    val album = trimmedText(item.album) ?: (if (audiobook) title else "Untitled")
    val albumArtist = rawAlbumArtist ?: (if (item.isCompilation) "Various Artists" else "")
    val grouping = albumArtist.ifEmpty { artist }
    val rootFolder = if (audiobook) "Audiobooks" else "Phone"
    val displayFolder = if (audiobook) "Phone audiobooks" else "Phone music"
    val path = "$rootFolder/${safePathPart(grouping, "Unknown artist")}/${safePathPart(album, "Untitled")}/" +
        "${safePathPart(title, "Untitled")}.${format.rawValue}"

    val track = Track(
        id = id,
        collection = CollectionKind.owned,
        relativePath = path,
        byteLength = 0,
        modifiedAtMillis = item.dateAddedMillis,
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        disc = maxOf(1, item.disc),
        trackNumber = maxOf(0, item.trackNumber),
        format = format,
        folder = displayFolder,
        available = true,
        genre = item.genre?.let(::cleanGenre) ?: "",
        compilation = item.isCompilation,
    )
    return Pair(track, mediaLibraryURL(item.persistentID))
}

/**
 * Filters the phone's music library into songs, audiobooks, and playlists. Tracks are sorted
 * oldest-first by date added so smart playlists such as Recently Added list newest additions at
 * the top.
 */
fun buildMediaLibraryCatalog(
    items: List<MediaLibraryItem>,
    playlists: List<MediaLibraryPlaylistInput> = emptyList(),
): MediaLibraryScan {
    data class Entry(val item: MediaLibraryItem, val track: Track, val url: String)

    val acceptedMusic = mutableListOf<Entry>()
    val acceptedBooks = mutableListOf<Entry>()
    val musicByPID = HashMap<Long, TrackID>()
    val seenTracks = HashSet<TrackID>()
    var skippedProtected = 0
    var skippedUnavailable = 0

    for (item in items) {
        if (!(item.isMusic || item.isAudiobook)) continue
        val resolved = mediaLibraryTrackAndURL(item)
        if (resolved != null) {
            val (track, url) = resolved
            if (!seenTracks.add(track.id)) continue
            if (track.isAudiobook) {
                acceptedBooks += Entry(item, track, url)
            } else {
                acceptedMusic += Entry(item, track, url)
                musicByPID[item.persistentID] = track.id
            }
            continue
        }
        // Skipped item: record why.
        if (item.isProtected) skippedProtected += 1 else skippedUnavailable += 1
    }

    val order = Comparator<Entry> { lhs, rhs ->
        if (lhs.item.dateAddedMillis != rhs.item.dateAddedMillis) return@Comparator lhs.item.dateAddedMillis.compareTo(rhs.item.dateAddedMillis)
        val albumOrder = standardCompare(lhs.track.album, rhs.track.album)
        if (albumOrder != 0) return@Comparator albumOrder
        if (lhs.track.disc != rhs.track.disc) return@Comparator lhs.track.disc.compareTo(rhs.track.disc)
        if (lhs.track.trackNumber != rhs.track.trackNumber) return@Comparator lhs.track.trackNumber.compareTo(rhs.track.trackNumber)
        val titleOrder = standardCompare(lhs.track.title, rhs.track.title)
        if (titleOrder != 0) return@Comparator titleOrder
        lhs.item.persistentID.compareTo(rhs.item.persistentID)
    }
    acceptedMusic.sortWith(order)
    acceptedBooks.sortWith(order)

    val urls = LinkedHashMap<TrackID, String>()
    val durations = LinkedHashMap<TrackID, Double>()
    for (entry in acceptedMusic + acceptedBooks) {
        urls[entry.track.id] = entry.url
        if (entry.item.duration.isFinite() && entry.item.duration > 0) durations[entry.track.id] = entry.item.duration
    }

    val seenPlaylists = HashSet<String>()
    val resolvedPlaylists = mutableListOf<MediaLibraryPlaylist>()
    for (input in playlists) {
        val name = trimmedText(input.name)
        if (input.persistentID <= 0 || name == null) continue
        val playlistID = input.persistentID.toString()
        if (!seenPlaylists.add(playlistID)) continue
        val seenInPlaylist = HashSet<TrackID>()
        val trackIDs = input.itemPersistentIDs.mapNotNull { pid ->
            musicByPID[pid]?.takeIf { seenInPlaylist.add(it) }
        }
        if (trackIDs.isEmpty()) continue
        resolvedPlaylists += MediaLibraryPlaylist(MediaLibraryPlaylistRef(id = playlistID, title = name), trackIDs)
    }

    return MediaLibraryScan(
        tracks = acceptedMusic.map { it.track },
        audiobooks = acceptedBooks.map { it.track },
        urls = urls,
        durations = durations,
        playlists = resolvedPlaylists,
        skippedProtected = skippedProtected,
        skippedUnavailable = skippedUnavailable,
    )
}

/** Short status banner describing what a scan of the phone's music library found. */
fun mediaLibraryNotice(scan: MediaLibraryScan): String {
    val found = scan.tracks.size
    val books = scan.audiobooks.size
    if (found > 0 || books > 0) {
        val headParts = mutableListOf<String>()
        if (found > 0) headParts += "$found ${if (found == 1) "song" else "songs"}"
        if (books > 0) headParts += "$books ${if (books == 1) "audiobook" else "audiobooks"}"
        val head = headParts.joinToString(", ") + " from Phone music"
        val skipped = scan.skippedTotal
        if (skipped == 0) return head
        if (scan.skippedProtected > 0 && scan.skippedUnavailable == 0) return "$head · ${scan.skippedProtected} copy-protected skipped"
        if (scan.skippedUnavailable > 0 && scan.skippedProtected == 0) return "$head · ${scan.skippedUnavailable} unplayable skipped"
        return "$head · $skipped protected or unplayable skipped"
    }
    if (scan.skippedProtected > 0 && scan.skippedUnavailable == 0) return "Only copy-protected songs found on this phone."
    if (scan.skippedTotal > 0) return "No songs on this phone that 1Pod can play."
    return "No songs in this phone's music library."
}

/** Trimmed text, or null when it is empty or the media store's word for unknown. */
private fun trimmedText(text: String?): String? {
    text ?: return null
    val cleaned = trimmingWhitespacesAndNewlines(text)
    return if (cleaned.isEmpty() || cleaned == unknownName) null else cleaned
}

/** A name made safe as one part of a path: no separators, no dots or spaces at its ends, no control characters. */
private fun safePathPart(text: String, fallback: String): String {
    var name = text.replace("/", "-").replace("\\", "-").replace(":", "-")
    name = trimCodePoints(name) { it == '.'.code || isWhitespaceOrNewline(it) || isControl(it) }
    name = buildString { name.codePoints().forEach { if (!isControl(it)) appendCodePoint(it) } }
    return if (name.isEmpty()) fallback else SwiftText.characters(name).take(120).joinToString("")
}

/** Foundation's `.whitespacesAndNewlines`, as `trimmingWhitespacesAndNewlines` uses it. */
private fun isWhitespaceOrNewline(c: Int): Boolean =
    c in 0x09..0x0D || c == 0x20 || c == 0x85 || c == 0xA0 || c == 0x1680 || c in 0x2000..0x200B ||
        c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000

/** Foundation's `.controlCharacters`: the general categories Cc and Cf. */
private fun isControl(codePoint: Int): Boolean {
    val type = Character.getType(codePoint)
    return type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
}

private fun trimCodePoints(text: String, trimmed: (Int) -> Boolean): String {
    var start = 0
    var end = text.length
    while (start < end && trimmed(text.codePointAt(start))) start += Character.charCount(text.codePointAt(start))
    while (end > start && trimmed(text.codePointBefore(end))) end -= Character.charCount(text.codePointBefore(end))
    return text.substring(start, end)
}
