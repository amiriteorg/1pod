package app.onepod.player

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import app.onepod.core.MediaLibraryItem
import app.onepod.core.MediaLibraryPlaylist
import app.onepod.core.MediaLibraryPlaylistInput
import app.onepod.core.MediaLibraryScan
import app.onepod.core.MediaStoreRow
import app.onepod.core.Track
import app.onepod.core.TrackID
import app.onepod.core.buildMediaLibraryCatalog
import app.onepod.core.mediaLibraryItem
import app.onepod.core.mediaLibraryPersistentID
import app.onepod.core.mediaLibraryTrackAndURL
import app.onepod.core.mediaLibraryTrackID
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Ported from iOS/1Pod/AppleLibrary.swift, as PhoneLibrary. The iPhone reads its iTunes library
// through MPMediaLibrary; Android reads the phone's own music library, the media store
// (`MediaStore.Audio`). The rules for which rows become tracks are core's MediaLibrary.kt.
//
// Left out, as the media store has none of them: iCloud and Apple Music items and the opt-in that
// plays them (`includeCloud`, `allowCloud`, `cloudIncluded`, `undownloadedCount`, `skippedCloud`),
// `mediaItem(forPersistentID:)`, which handed MPMediaItems to the system's player, and the
// `restricted` authorization, which Android has no counterpart for.

/** Whether 1Pod may read the phone's music library. MPMediaLibraryAuthorizationStatus on the iPhone. */
enum class PhoneLibraryAuthorization { notDetermined, denied, authorized }

/**
 * Reads songs, audiobooks, and playlists from this phone's own music library, and plays them where
 * they lie, with no network. Lives on the main thread; scans and covers are read off it.
 */
class PhoneLibrary(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var authorization by mutableStateOf(readAuthorization(PhoneLibraryAuthorization.notDetermined))
        private set
    var tracks by mutableStateOf(emptyList<Track>())
        private set
    var audiobooks by mutableStateOf(emptyList<Track>())
        private set
    var playlists by mutableStateOf(emptyList<MediaLibraryPlaylist>())
        private set
    var skippedProtected by mutableIntStateOf(0)
        private set
    var skippedUnavailable by mutableIntStateOf(0)
        private set
    var loading by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    /** Goes up when a cover has been decoded, so whatever asked for it draws again. */
    var coverArrivals by mutableIntStateOf(0)
        private set

    /** Called after a scan finishes. `userRequested` is true when triggered by Connect or Refresh. */
    var onChange: ((MediaLibraryScan, Boolean) -> Unit)? = null
    /** Called when a cover has been decoded, for whoever shows covers outside the views. */
    var onArrival: (() -> Unit)? = null

    /**
     * Set by the Activity: shows the system's request for [permission] and answers whether it was
     * granted. It is asked only from `requestAccess`, when the listener connects the library, as
     * the iPhone asks for library access. With none set, access is not asked for.
     */
    var requestPermission: (suspend () -> Boolean)? = null

    private var urls: Map<TrackID, String> = emptyMap()
    private var durations: Map<TrackID, Double> = emptyMap()
    private var tracksByID: Map<TrackID, Track> = emptyMap()
    private var albumKeys: Map<TrackID, String> = emptyMap()
    /** Decoded covers, by album, kept within 48 MB as the iPhone's cache is. */
    private val covers = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private var bareCovers: MutableSet<String> = HashSet()
    private var decodingCovers: MutableSet<String> = HashSet()
    /** Goes up when the covers are let go, so a decode that finishes after does not put its picture back. */
    private var coverGeneration = 0
    private var scanJob: Job? = null
    private var changeDebounce: Job? = null
    private var observing = false
    private val changeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = libraryChanged()
    }

    private class RawScan(val scan: MediaLibraryScan, val albumKeys: Map<TrackID, String>)

    val isAuthorized: Boolean get() = authorization == PhoneLibraryAuthorization.authorized

    val skippedTotal: Int get() = skippedProtected + skippedUnavailable

    val currentScan: MediaLibraryScan
        get() = MediaLibraryScan(
            tracks = tracks,
            audiobooks = audiobooks,
            urls = urls,
            durations = durations,
            playlists = playlists,
            skippedProtected = skippedProtected,
            skippedUnavailable = skippedUnavailable,
        )

    fun refreshAuthorization() {
        val current = readAuthorization(authorization)
        if (current != authorization) authorization = current
    }

    /** Asks Android for permission to read this phone's music library. */
    suspend fun requestAccess(): Boolean {
        val current = readAuthorization(authorization)
        if (current != PhoneLibraryAuthorization.notDetermined) {
            authorization = current
            return current == PhoneLibraryAuthorization.authorized
        }
        val ask = requestPermission ?: return false
        val granted = ask() && readAuthorization(authorization) == PhoneLibraryAuthorization.authorized
        authorization = if (granted) PhoneLibraryAuthorization.authorized else PhoneLibraryAuthorization.denied
        return granted
    }

    /** Loads one song or audiobook by its id for fast cold-launch checkpoint restoration. */
    fun loadSingle(trackID: TrackID): Track? {
        refreshAuthorization()
        val pid = mediaLibraryPersistentID(trackID)
        if (!isAuthorized || pid == null) return null
        val row = try {
            // On Android 10 the genre would mean reading every genre table here; the scan fills it in.
            queryRows("${MediaStore.Audio.Media._ID} = ?", arrayOf(pid.toString()), withOldGenres = false).firstOrNull()
        } catch (e: RuntimeException) {
            null
        } ?: return null
        val entry = mediaLibraryItem(row)
        val (track, url) = mediaLibraryTrackAndURL(entry) ?: return null
        if (track.id != trackID) return null
        urls = urls + (track.id to url)
        if (entry.duration.isFinite() && entry.duration > 0) durations = durations + (track.id to entry.duration)
        tracksByID = tracksByID + (track.id to track)
        albumKeys = albumKeys + (track.id to artworkKey(entry))
        if (track.isAudiobook) {
            if (audiobooks.none { it.id == track.id }) audiobooks = listOf(track)
        } else {
            if (tracks.none { it.id == track.id }) tracks = listOf(track)
        }
        return track
    }

    /** Starts observing library changes and runs an initial background scan. */
    fun start(userRequested: Boolean = false) {
        refreshAuthorization()
        if (!isAuthorized) return
        startObserving()
        refresh(userRequested)
    }

    /**
     * Scans the phone's music library off the main thread and publishes the result once any LCD
     * page transition has settled.
     */
    fun refresh(userRequested: Boolean = false) {
        refreshAuthorization()
        if (!isAuthorized) return
        scanJob?.cancel()
        loading = true
        scanJob = scope.launch {
            val result = withContext(Dispatchers.IO) { performScan() }
            PageClock.settled()
            ensureActive()
            apply(result, userRequested)
        }
    }

    /** Stops using the phone's music library and releases cached references. */
    fun disconnect() {
        scanJob?.cancel()
        scanJob = null
        changeDebounce?.cancel()
        changeDebounce = null
        stopObserving()
        loading = false
        loaded = false
        tracks = emptyList()
        audiobooks = emptyList()
        playlists = emptyList()
        skippedProtected = 0
        skippedUnavailable = 0
        urls = emptyMap()
        durations = emptyMap()
        tracksByID = emptyMap()
        albumKeys = emptyMap()
        dropCovers()
    }

    fun track(id: TrackID): Track? = tracksByID[id]

    fun track(forPersistentID: Long): Track? {
        for (candidate in listOf(mediaLibraryTrackID(forPersistentID), mediaLibraryTrackID(forPersistentID, audiobook = true))) {
            val found = candidate?.let { tracksByID[it] }
            if (found != null) return found
        }
        return null
    }

    fun url(id: TrackID): String? = urls[id]

    /** Seconds, or 0 when the library does not know. */
    fun duration(id: TrackID): Double = durations[id] ?: 0.0

    fun playlistTracks(id: String): List<Track> {
        val playlist = playlists.firstOrNull { it.ref.id == id } ?: return emptyList()
        return playlist.trackIDs.mapNotNull { tracksByID[it] }
    }

    /**
     * Whether the song may have a picture of its own. The media store does not say until the
     * picture is read, so this is true until a read has found none.
     */
    fun hasArtwork(id: TrackID): Boolean {
        if (!tracksByID.containsKey(id)) return false
        return (albumKeys[id] ?: id.rawValue) !in bareCovers
    }

    /**
     * A song's cover, kept once per album. The media store's thumbnail is the picture inside the
     * file, or the album art lying beside it in its folder. It is decoded off the main thread, so
     * the wheel never waits on it.
     */
    fun cover(id: TrackID): CoverState {
        @Suppress("UNUSED_VARIABLE") val observed = coverArrivals
        if (!tracksByID.containsKey(id)) return CoverState.None
        val address = urls[id] ?: return CoverState.None
        val key = albumKeys[id] ?: id.rawValue
        covers.get(key)?.let { return CoverState.Ready(it) }
        if (key in bareCovers) return CoverState.None
        if (!decodingCovers.add(key)) return CoverState.Pending
        val generation = coverGeneration
        scope.launch {
            val image = withContext(Dispatchers.IO) { thumbnail(address, 600)?.let(::small)?.asImageBitmap() }
            if (generation != coverGeneration) return@launch
            decodingCovers.remove(key)
            if (image != null) covers.put(key, image) else bareCovers.add(key)
            coverArrivals += 1
            if (image != null) onArrival?.invoke()
        }
        return CoverState.Pending
    }

    /**
     * Full-resolution artwork for the lock screen and the notification, read off the main thread:
     * the picture inside the file, or failing that the media store's largest thumbnail.
     */
    suspend fun fullCover(id: TrackID): ImageBitmap? {
        val address = urls[id] ?: return null
        return withContext(Dispatchers.IO) {
            val embedded = try {
                MediaMetadataRetriever().run {
                    try {
                        setDataSource(app, Uri.parse(address))
                        embeddedPicture
                    } finally {
                        release()
                    }
                }
            } catch (e: RuntimeException) {
                null
            }
            val picture = embedded?.let { bytes ->
                try {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                        val longer = max(info.size.width, info.size.height)
                        if (longer > 1400) {
                            val ratio = 1400.0 / longer
                            decoder.setTargetSize(max(1, (info.size.width * ratio).roundToInt()), max(1, (info.size.height * ratio).roundToInt()))
                        }
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                } catch (e: Exception) {
                    null
                }
            }
            (picture ?: thumbnail(address, 1400))?.asImageBitmap()
        }
    }

    private fun apply(result: RawScan, userRequested: Boolean) {
        val scan = result.scan
        urls = scan.urls
        durations = scan.durations
        tracksByID = (scan.tracks + scan.audiobooks).associateBy { it.id }
        albumKeys = result.albumKeys
        dropCovers()
        tracks = scan.tracks
        audiobooks = scan.audiobooks
        playlists = scan.playlists
        skippedProtected = scan.skippedProtected
        skippedUnavailable = scan.skippedUnavailable
        loading = false
        loaded = true
        onChange?.invoke(scan, userRequested)
    }

    private fun dropCovers() {
        coverGeneration += 1
        covers.evictAll()
        bareCovers = HashSet()
        decodingCovers = HashSet()
    }

    private fun startObserving() {
        if (observing) return
        observing = true
        val resolver = app.contentResolver
        resolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, changeObserver)
        @Suppress("DEPRECATION")
        resolver.registerContentObserver(MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI, true, changeObserver)
    }

    private fun stopObserving() {
        if (!observing) return
        observing = false
        app.contentResolver.unregisterContentObserver(changeObserver)
    }

    private fun libraryChanged() {
        changeDebounce?.cancel()
        changeDebounce = scope.launch {
            delay(400)
            refresh(userRequested = false)
        }
    }

    private fun readAuthorization(previous: PhoneLibraryAuthorization): PhoneLibraryAuthorization {
        if (ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED) return PhoneLibraryAuthorization.authorized
        // Taken back in Settings, or refused when asked.
        return if (previous == PhoneLibraryAuthorization.notDetermined) PhoneLibraryAuthorization.notDetermined else PhoneLibraryAuthorization.denied
    }

    private fun performScan(): RawScan {
        val rows = queryRows("${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.IS_AUDIOBOOK} != 0", null)
        val items = rows.map(::mediaLibraryItem)
        val scan = buildMediaLibraryCatalog(items, readPlaylists())
        val byPID = HashMap<Long, MediaLibraryItem>(items.size)
        for (item in items) if (item.persistentID > 0) byPID.putIfAbsent(item.persistentID, item)
        val keys = HashMap<TrackID, String>()
        for (track in scan.tracks + scan.audiobooks) {
            val item = mediaLibraryPersistentID(track.id)?.let { byPID[it] } ?: continue
            keys[track.id] = artworkKey(item)
        }
        return RawScan(scan, keys)
    }

    /**
     * Rows of `MediaStore.Audio.Media`, with the columns this phone has. On Android 10 the genres
     * come from the genre tables, read when `withOldGenres` is true.
     */
    private fun queryRows(selection: String, args: Array<String>?, withOldGenres: Boolean = true): List<MediaStoreRow> {
        val columns = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_AUDIOBOOK,
            MediaStore.Audio.Media.DATE_ADDED,
        )
        val newer = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        if (newer) {
            columns += listOf(
                MediaStore.Audio.Media.ALBUM_ARTIST,
                MediaStore.Audio.Media.COMPILATION,
                MediaStore.Audio.Media.CD_TRACK_NUMBER,
                MediaStore.Audio.Media.DISC_NUMBER,
                MediaStore.Audio.Media.IS_DRM,
                MediaStore.Audio.Media.GENRE,
            )
        }
        val genres = if (newer || !withOldGenres) emptyMap() else readGenres()
        val rows = mutableListOf<MediaStoreRow>()
        app.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns.toTypedArray(), selection, args, null)?.use { c ->
            fun text(column: String): String? = c.getColumnIndex(column).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getString)
            fun long(column: String): Long = c.getColumnIndex(column).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong) ?: 0
            while (c.moveToNext()) {
                val id = long(MediaStore.Audio.Media._ID)
                rows += MediaStoreRow(
                    id = id,
                    title = text(MediaStore.Audio.Media.TITLE),
                    artist = text(MediaStore.Audio.Media.ARTIST),
                    album = text(MediaStore.Audio.Media.ALBUM),
                    albumArtist = if (newer) text(MediaStore.Audio.Media.ALBUM_ARTIST) else null,
                    albumID = long(MediaStore.Audio.Media.ALBUM_ID),
                    compilation = if (newer) text(MediaStore.Audio.Media.COMPILATION) else null,
                    track = long(MediaStore.Audio.Media.TRACK).toInt(),
                    cdTrackNumber = if (newer) text(MediaStore.Audio.Media.CD_TRACK_NUMBER) else null,
                    discNumber = if (newer) text(MediaStore.Audio.Media.DISC_NUMBER) else null,
                    durationMillis = long(MediaStore.Audio.Media.DURATION),
                    mimeType = text(MediaStore.Audio.Media.MIME_TYPE),
                    displayName = text(MediaStore.Audio.Media.DISPLAY_NAME),
                    isMusic = long(MediaStore.Audio.Media.IS_MUSIC).toInt(),
                    isAudiobook = long(MediaStore.Audio.Media.IS_AUDIOBOOK).toInt(),
                    isDrm = if (newer) long(MediaStore.Audio.Media.IS_DRM).toInt() else 0,
                    dateAddedSeconds = long(MediaStore.Audio.Media.DATE_ADDED),
                    genre = if (newer) text(MediaStore.Audio.Media.GENRE) else genres[id],
                )
            }
        }
        return rows
    }

    /** On Android 10 a song's genre is only in the genre tables. The first genre that lists it wins. */
    @Suppress("DEPRECATION")
    private fun readGenres(): Map<Long, String> = try {
        val genres = HashMap<Long, String>()
        val resolver = app.contentResolver
        resolver.query(MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val genreID = c.getLong(0)
                val name = c.getString(1) ?: continue
                val members = MediaStore.Audio.Genres.Members.getContentUri(MediaStore.VOLUME_EXTERNAL, genreID)
                resolver.query(members, arrayOf(MediaStore.Audio.Genres.Members.AUDIO_ID), null, null, null)?.use { m ->
                    while (m.moveToNext()) genres.putIfAbsent(m.getLong(0), name)
                }
            }
        }
        genres
    } catch (e: RuntimeException) {
        emptyMap()
    }

    /** The phone's playlists, where it still keeps them, with their songs in play order. */
    @Suppress("DEPRECATION")
    private fun readPlaylists(): List<MediaLibraryPlaylistInput> = try {
        val lists = mutableListOf<MediaLibraryPlaylistInput>()
        val resolver = app.contentResolver
        resolver.query(MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Playlists._ID, MediaStore.Audio.Playlists.NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val playlistID = c.getLong(0)
                val name = if (c.isNull(1)) null else c.getString(1)
                val members = MediaStore.Audio.Playlists.Members.getContentUri(MediaStore.VOLUME_EXTERNAL, playlistID)
                val ids = mutableListOf<Long>()
                resolver.query(members, arrayOf(MediaStore.Audio.Playlists.Members.AUDIO_ID), null, null, MediaStore.Audio.Playlists.Members.PLAY_ORDER)?.use { m ->
                    while (m.moveToNext()) ids += m.getLong(0)
                }
                lists += MediaLibraryPlaylistInput(playlistID, name, ids)
            }
        }
        lists
    } catch (e: RuntimeException) {
        emptyList()
    }

    /** The media store's thumbnail for a song, or null when it has no picture. */
    private fun thumbnail(address: String, side: Int): Bitmap? = try {
        app.contentResolver.loadThumbnail(Uri.parse(address), Size(side, side), null)
    } catch (e: Exception) {
        null
    }

    companion object {
        /** The permission the Activity asks for: READ_MEDIA_AUDIO, or READ_EXTERNAL_STORAGE before Android 13. */
        val permission: String
            get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

        /** The media store can hand back a picture larger than asked. It is kept at the size the screen shows. */
        private fun small(image: Bitmap): Bitmap {
            val longer = max(image.width, image.height)
            if (longer <= 700) return image
            val ratio = 600.0 / longer
            return Bitmap.createScaledBitmap(image, max(1, (image.width * ratio).roundToInt()), max(1, (image.height * ratio).roundToInt()), true)
        }

        private fun artworkKey(item: MediaLibraryItem): String =
            if (item.albumID != 0L) "album-${item.albumID}" else "track-${item.persistentID}"
    }
}

// Copies of two small types other ports own, so this file builds on its own: CoverState from
// Library.swift (the covers port, Library.kt) and PageClock from LCDScreens.swift (the LCD port).
// Each is ported whole and as those ports name them. When their files are merged, delete these.

/**
 * Where a cover stands for the screen: decoded and ready, being decoded off the main thread, or
 * not there. While one is being decoded nothing else is looked for.
 */
sealed interface CoverState {
    val image: ImageBitmap? get() = null

    data class Ready(override val image: ImageBitmap) : CoverState
    data object Pending : CoverState
    data object None : CoverState
}

/**
 * When the page that is sliding in will have arrived. What is still loading waits for that, so
 * nothing on a page changes while it moves.
 */
object PageClock {
    const val slide = 0.3
    private var arrives = 0L

    fun pageChanged() {
        arrives = SystemClock.uptimeMillis() + ((slide + 0.04) * 1000).toLong()
    }

    suspend fun settled() {
        while (arrives > SystemClock.uptimeMillis()) delay(max(5L, arrives - SystemClock.uptimeMillis()))
    }
}
