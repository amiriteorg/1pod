package app.onepod.core

import java.io.File
import java.io.FileInputStream
import java.util.UUID

// Ported from Native/OnePodCore/Sources/OnePodCore/LibraryStore.swift.

/** A non-empty id with no slash for a folder the listener linked. */
class FolderLinkID private constructor(val rawValue: String) {
    companion object {
        /** Null when the text is empty, longer than 200 characters, or holds a slash. */
        fun of(rawValue: String): FolderLinkID? {
            val trimmed = trimmingWhitespacesAndNewlines(rawValue)
            if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length) > 200 || trimmed.contains('/')) return null
            return FolderLinkID(trimmed)
        }
    }

    override fun equals(other: Any?): Boolean = other is FolderLinkID && other.rawValue == rawValue
    override fun hashCode(): Int = rawValue.hashCode()
    override fun toString(): String = rawValue
}

enum class FolderLinkStatus {
    connected,
    needsReconnect;

    val rawValue: String get() = name
}

/**
 * A folder the listener linked. `bookmark` is what the phone needs to reach it again: a
 * security-scoped bookmark on the iPhone, the persisted document address on Android.
 */
data class LinkedFolder(
    val id: FolderLinkID,
    val displayPath: String,
    val bookmark: ByteArray,
    val status: FolderLinkStatus,
) {
    override fun equals(other: Any?): Boolean = other is LinkedFolder && other.id == id &&
        other.displayPath == displayPath && other.bookmark.contentEquals(bookmark) && other.status == status

    override fun hashCode(): Int = ((id.hashCode() * 31 + displayPath.hashCode()) * 31 + bookmark.contentHashCode()) * 31 + status.hashCode()
}

data class LinkProbe(val readable: Boolean, val stale: Boolean)

data class LinkAssessment(val folder: LinkedFolder, val refreshBookmark: Boolean)

sealed class LinkError(message: String) : Exception(message) {
    object Empty : LinkError("Nothing to link.") { private fun readResolve(): Any = Empty }
    object Missing : LinkError("The linked folder is not known.") { private fun readResolve(): Any = Missing }
}

data class ArtworkBudget(val totalBytes: Long, val maxImageBytes: Int = EmbeddedArtwork.maxBytes) {
    companion object {
        /**
         * Covers are kept small, about fifty kilobytes each, so this is room for several thousand.
         * It was eight megabytes of full-size pictures, and a library of any size lost most of its covers.
         */
        val standard = ArtworkBudget(totalBytes = 512L * 1024 * 1024)
    }
}

/** A track and where its file is. */
data class TrackFile(val id: TrackID, val file: File)

/**
 * The owned library: the files in `owned/`, their rows in `index.sqlite`, and a cover for each in
 * `art/`. Used from one thread.
 */
class LibraryStore internal constructor(
    val root: File,
    private val files: FileStaging,
    private val mintID: () -> TrackID,
    private val artworkBudget: ArtworkBudget = ArtworkBudget.standard,
    memory: Boolean = false,
) {
    private val sql: SQL
    private var artworkClock = 0L

    constructor(root: File) : this(prepared(root), POSIXFileStaging(root), ::defaultMint)

    init {
        if (memory) {
            sql = SQL.inMemory()
            try {
                migrate()
            } catch (_: Exception) {
                // An index that cannot even be made in memory answers every question with an error.
            }
        } else {
            createDirectories(root)
            createDirectories(File(root, "art"))
            sql = SQL(File(root, "index.sqlite").path)
            try {
                migrate()
                recover()
            } catch (error: Exception) {
                sql.close()
                throw error
            }
        }
    }

    fun close() = sql.close()

    fun import(sources: List<ImportSource>): ImportReport = importSources(sources, crashAt = null)

    internal fun importSources(sources: List<ImportSource>, crashAt: CrashPoint?): ImportReport {
        val results = mutableListOf<ImportItemResult>()
        for (source in sources) {
            val filename = NSPath.lastPathComponent(source.relativePath)
            try {
                val item = importOne(source, crashAt)
                results += item
                if (crashAt != null) throw LibraryError.Interrupted
            } catch (error: LibraryError.Interrupted) {
                throw error
            } catch (error: ImportFailure) {
                results += ImportItemResult.Failed(filename, error.reason)
            } catch (error: Exception) {
                val reason = if (isNoSpace(error)) ImportFailureReason.noSpace else ImportFailureReason.unreadable
                results += ImportItemResult.Failed(filename, reason)
            }
        }
        if (results.any { it is ImportItemResult.Added }) saveCollection(CollectionKind.owned)
        return ImportReport(results)
    }

    fun ownedTracks(): List<Track> {
        val rows = sql.query(
            """
            SELECT id, relative_path, byte_length, modified_millis, title, artist, album, album_artist,
                   disc, track_number, format, stored_name, pending_partial, genre, compilation
            FROM tracks
            ORDER BY added_at, relative_path
            """.trimIndent(),
        )
        return rows.mapNotNull { row ->
            if (row.size != 15) throw LibraryError.CorruptIndex
            val id = TrackID.of(row[0].string) ?: throw LibraryError.CorruptIndex
            val format = AudioFormat.entries.firstOrNull { it.rawValue == row[10].string } ?: throw LibraryError.CorruptIndex
            if (row[12].optionalString != null) return@mapNotNull null
            val stored = row[11].string
            val available = files.exists(stored)
            val described = describeTrack(
                row[1].string,
                AudioTags(
                    title = row[4].string,
                    artist = row[5].string,
                    album = row[6].string,
                    albumArtist = row[7].string,
                    disc = row[8].int.toInt(),
                    trackNumber = row[9].int.toInt(),
                ),
            )
            Track(
                id = id,
                collection = CollectionKind.owned,
                relativePath = row[1].string,
                byteLength = row[2].int,
                modifiedAtMillis = row[3].int,
                title = row[4].string,
                artist = row[5].string,
                album = row[6].string,
                albumArtist = row[7].string,
                disc = row[8].int.toInt(),
                trackNumber = row[9].int.toInt(),
                format = format,
                folder = described.folder,
                available = available,
                genre = row[13].optionalString ?: "",
                compilation = row[14].optionalInt?.let { it != 0L } ?: false,
            )
        }
    }

    /**
     * Takes songs off the phone: their file, their row, and their cover. The row goes first, so a
     * stop halfway leaves at most a file nothing refers to, which `recover` clears. Returns the
     * ids that were in the library.
     */
    fun delete(ids: List<TrackID>): List<TrackID> {
        val gone = mutableListOf<TrackID>()
        for (id in ids) {
            val rows = sql.query("SELECT stored_name FROM tracks WHERE id = ? AND pending_partial IS NULL", listOf(Bind.Text(id.rawValue)))
            val stored = rows.firstOrNull()?.get(0)?.string ?: continue
            sql.run("DELETE FROM tracks WHERE id = ?", listOf(Bind.Text(id.rawValue)))
            deleteArtwork(id.rawValue)
            try { files.remove(stored) } catch (_: Exception) {}
            gone += id
        }
        return gone
    }

    /**
     * Records the genre and compilation mark a reading of the file found, for a track that never
     * had them read. Nothing else about the track, its cover included, is touched. True when
     * either says something.
     */
    fun settleDetails(tags: AudioTags, id: TrackID): Boolean {
        val pending = sql.query("SELECT id FROM tracks WHERE id = ? AND genre IS NULL AND pending_partial IS NULL", listOf(Bind.Text(id.rawValue)))
        if (pending.isEmpty()) return false
        val genre = tags.genre?.let(::cleanGenre) ?: ""
        sql.run(
            "UPDATE tracks SET genre = ?, compilation = ? WHERE id = ?",
            listOf(Bind.Text(genre), Bind.Integer(if (tags.compilation == true) 1 else 0), Bind.Text(id.rawValue)),
        )
        return genre.isNotEmpty() || tags.compilation == true
    }

    /**
     * Tracks whose genre and compilation mark have not been read from their file yet: those
     * added before the library kept them. The app reads these once, in the background.
     */
    fun detailsBacklog(): List<TrackFile> {
        val rows = sql.query("SELECT id, stored_name FROM tracks WHERE pending_partial IS NULL AND genre IS NULL ORDER BY added_at DESC")
        return rows.mapNotNull { row ->
            val id = TrackID.of(row[0].string) ?: return@mapNotNull null
            if (!files.exists(row[1].string)) return@mapNotNull null
            TrackFile(id, File(root, row[1].string))
        }
    }

    fun fileURL(id: TrackID): File {
        val rows = sql.query("SELECT stored_name, pending_partial FROM tracks WHERE id = ?", listOf(Bind.Text(id.rawValue)))
        val row = rows.firstOrNull()
        if (row == null || row[1].optionalString != null) throw LibraryError.MissingFile(id)
        val relative = row[0].string
        if (!files.exists(relative)) throw LibraryError.MissingFile(id)
        return File(root, relative)
    }

    fun saveCheckpoint(checkpoint: PlaybackCheckpoint?) {
        if (checkpoint != null) {
            sql.run(
                "INSERT INTO meta(key, value) VALUES('checkpoint', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                listOf(Bind.Text(storedJson.encodeToString(PlaybackCheckpoint.serializer(), checkpoint))),
            )
        } else {
            sql.run("DELETE FROM meta WHERE key = 'checkpoint'")
        }
    }

    fun loadCheckpoint(): PlaybackCheckpoint? {
        val rows = sql.query("SELECT value FROM meta WHERE key = 'checkpoint'")
        val text = rows.firstOrNull()?.firstOrNull()?.string ?: return null
        return try { storedJson.decodeFromString(PlaybackCheckpoint.serializer(), text) } catch (_: Exception) { null }
    }

    fun saveSettings(settings: PlayerSettings) {
        sql.run(
            "INSERT INTO meta(key, value) VALUES('settings', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            listOf(Bind.Text(storedJson.encodeToString(PlayerSettings.serializer(), settings))),
        )
    }

    fun loadSettings(): PlayerSettings {
        val rows = sql.query("SELECT value FROM meta WHERE key = 'settings'")
        val text = rows.firstOrNull()?.firstOrNull()?.string ?: return PlayerSettings()
        return try { storedJson.decodeFromString(PlayerSettings.serializer(), text) } catch (_: Exception) { PlayerSettings() }
    }

    fun saveCollection(collection: CollectionKind) {
        sql.run(
            "INSERT INTO meta(key, value) VALUES('collection', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            listOf(Bind.Text(collection.name)),
        )
    }

    fun loadCollection(): CollectionKind? {
        val rows = sql.query("SELECT value FROM meta WHERE key = 'collection'")
        val text = rows.firstOrNull()?.firstOrNull()?.string ?: return null
        return CollectionKind.entries.firstOrNull { it.name == text }
    }

    fun storeArtwork(artwork: EmbeddedArtwork, id: TrackID, addedAtMillis: Long): Boolean {
        if (addedAtMillis > artworkClock) artworkClock = addedAtMillis
        val size = artwork.bytes.size.toLong()
        if (size <= 0 || size > artworkBudget.totalBytes || artwork.bytes.size >= artworkBudget.maxImageBytes) return false
        var used = artworkBytes(excluding = id.rawValue)
        while (used + size > artworkBudget.totalBytes) {
            val oldest = oldestArtwork(excluding = id.rawValue) ?: return false
            letGoOfArtwork(oldest.id)
            used -= oldest.bytes
        }
        writeArtFile(artwork.bytes, id.rawValue)
        sql.run(
            """
            INSERT INTO artwork(track_id, byte_length, mime, added_at) VALUES(?, ?, ?, ?)
            ON CONFLICT(track_id) DO UPDATE SET
              byte_length = excluded.byte_length,
              mime = excluded.mime,
              added_at = excluded.added_at
            """.trimIndent(),
            listOf(Bind.Text(id.rawValue), Bind.Integer(size), Bind.Text(artwork.mime), Bind.Integer(addedAtMillis)),
        )
        return true
    }

    fun linkFolder(displayPath: String, bookmark: ByteArray): LinkedFolder {
        val path = trimmingWhitespacesAndNewlines(displayPath)
        if (path.isEmpty() || bookmark.isEmpty()) throw LinkError.Empty
        val existing = sql.query("SELECT id FROM links WHERE display_path = ?", listOf(Bind.Text(path)))
        val id = existing.firstOrNull()?.let { FolderLinkID.of(it[0].string) }
            ?: FolderLinkID.of(UUID.randomUUID().toString().lowercase())
            ?: throw LibraryError.CorruptIndex
        sql.run(
            """
            INSERT INTO links(id, display_path, bookmark, status) VALUES(?, ?, ?, 'connected')
            ON CONFLICT(display_path) DO UPDATE SET bookmark = excluded.bookmark, status = 'connected'
            """.trimIndent(),
            listOf(Bind.Text(id.rawValue), Bind.Text(path), Bind.Blob(bookmark)),
        )
        return LinkedFolder(id, path, bookmark, FolderLinkStatus.connected)
    }

    fun linkedFolders(): List<LinkedFolder> {
        val rows = sql.query("SELECT id, display_path, bookmark, status FROM links ORDER BY display_path")
        return rows.map { row ->
            val id = FolderLinkID.of(row[0].string) ?: throw LibraryError.CorruptIndex
            LinkedFolder(
                id = id,
                displayPath = row[1].string,
                bookmark = row[2].blob,
                status = FolderLinkStatus.entries.firstOrNull { it.rawValue == row[3].string } ?: FolderLinkStatus.needsReconnect,
            )
        }
    }

    fun applyProbe(id: FolderLinkID, probe: LinkProbe?): LinkAssessment {
        val rows = sql.query("SELECT display_path, bookmark FROM links WHERE id = ?", listOf(Bind.Text(id.rawValue)))
        val row = rows.firstOrNull() ?: throw LinkError.Missing
        val readable = probe?.readable == true
        val status = if (readable) FolderLinkStatus.connected else FolderLinkStatus.needsReconnect
        sql.run("UPDATE links SET status = ? WHERE id = ?", listOf(Bind.Text(status.rawValue), Bind.Text(id.rawValue)))
        return LinkAssessment(
            folder = LinkedFolder(id, row[0].string, row[1].blob, status),
            refreshBookmark = probe != null && probe.readable && probe.stale,
        )
    }

    fun markNeedsReconnect(displayPath: String): LinkedFolder? {
        val rows = sql.query("SELECT id FROM links WHERE display_path = ?", listOf(Bind.Text(displayPath)))
        val id = rows.firstOrNull()?.let { FolderLinkID.of(it[0].string) } ?: return null
        return applyProbe(id, null).folder
    }

    fun reconnectNotice(): String? {
        val names = linkedFolders()
            .filter { it.status == FolderLinkStatus.needsReconnect }
            .map { NSPath.lastPathComponent(it.displayPath) }
        if (names.isEmpty()) return null
        return "Reconnect " + names.joinToString(", ")
    }

    /**
     * The track this file became, if it was imported before. Asked before a file is copied,
     * so picking a folder a second time does not copy what is already here.
     */
    fun imported(relativePath: String, byteLength: Long, modifiedAtMillis: Long): TrackID? {
        val rows = sql.query(
            """
            SELECT id, stored_name FROM tracks
            WHERE relative_path = ? AND byte_length = ? AND modified_millis = ? AND pending_partial IS NULL
            """.trimIndent(),
            listOf(Bind.Text(relativePath), Bind.Integer(byteLength), Bind.Integer(modifiedAtMillis)),
        )
        // One whose own file is gone is copied again.
        return rows.firstOrNull()?.let { if (files.exists(it[1].string)) TrackID.of(it[0].string) else null }
    }

    /**
     * Tracks nothing is known about yet: no cover kept and none ruled out. Newest first.
     * Reading a cover out of a file is slow, so it is not done while the library opens. The
     * app reads these in the background and reports each with `settleArtwork`.
     */
    fun artworkBacklog(): List<TrackFile> {
        val rows = sql.query(
            """
            SELECT t.id, t.stored_name FROM tracks t
            LEFT JOIN artwork a ON a.track_id = t.id
            WHERE t.pending_partial IS NULL AND a.track_id IS NULL
            ORDER BY t.added_at DESC, t.relative_path
            """.trimIndent(),
        )
        return rows.mapNotNull { row ->
            val id = TrackID.of(row[0].string) ?: return@mapNotNull null
            if (!files.exists(row[1].string)) return@mapNotNull null
            TrackFile(id, File(root, row[1].string))
        }
    }

    /** Records what was found for a track: its cover, or that it has none. */
    fun settleArtwork(artwork: EmbeddedArtwork?, id: TrackID) {
        val known = sql.query("SELECT id FROM tracks WHERE id = ? AND pending_partial IS NULL", listOf(Bind.Text(id.rawValue)))
        if (known.isEmpty()) return
        rememberArtwork(artwork, id)
    }

    /**
     * Records what a second reading of a track's file found: its cover, and its names where the
     * track has been going by its file name. A name the tags gave before is never changed.
     * Returns true when a name changed.
     */
    fun settle(tags: AudioTags, id: TrackID): Boolean {
        val rows = sql.query(
            """
            SELECT relative_path, title, artist, album, album_artist, disc, track_number
            FROM tracks WHERE id = ? AND pending_partial IS NULL
            """.trimIndent(),
            listOf(Bind.Text(id.rawValue)),
        )
        val row = rows.firstOrNull() ?: return false
        rememberArtwork(tags.artwork, id)
        // Genre and the compilation mark are only ever filled in where they were never read.
        val detailed = settleDetails(tags, id)
        val path = row[0].string
        val unnamed = describeTrack(path, AudioTags())
        val named = describeTrack(path, tags)
        val title = if (row[1].string == unnamed.title) named.title else row[1].string
        val artist = if (row[2].string == unnamed.artist) named.artist else row[2].string
        val album = if (row[3].string == unnamed.album) named.album else row[3].string
        val albumArtist = if (row[4].string.isEmpty()) named.albumArtist else row[4].string
        val disc = if (row[5].int == unnamed.disc.toLong()) named.disc.toLong() else row[5].int
        val number = if (row[6].int == unnamed.trackNumber.toLong()) named.trackNumber.toLong() else row[6].int
        if (title == row[1].string && artist == row[2].string && album == row[3].string &&
            albumArtist == row[4].string && disc == row[5].int && number == row[6].int
        ) return detailed
        sql.run(
            "UPDATE tracks SET title = ?, artist = ?, album = ?, album_artist = ?, disc = ?, track_number = ? WHERE id = ?",
            listOf(
                Bind.Text(title), Bind.Text(artist), Bind.Text(album), Bind.Text(albumArtist),
                Bind.Integer(disc), Bind.Integer(number), Bind.Text(id.rawValue),
            ),
        )
        return true
    }

    /** The tracks a cover is kept for. */
    fun tracksWithArtwork(): Set<TrackID> =
        sql.query("SELECT track_id FROM artwork WHERE byte_length > 0").mapNotNull { TrackID.of(it[0].string) }.toSet()

    /** Whether a cover is kept for a track. Null when its file has not been read for one yet. */
    fun hasArtwork(id: TrackID): Boolean? {
        val rows = sql.query("SELECT byte_length FROM artwork WHERE track_id = ?", listOf(Bind.Text(id.rawValue)))
        return rows.firstOrNull()?.let { it[0].int > 0 }
    }

    fun artwork(id: TrackID): EmbeddedArtwork? {
        val rows = sql.query("SELECT mime, byte_length FROM artwork WHERE track_id = ?", listOf(Bind.Text(id.rawValue)))
        val row = rows.firstOrNull() ?: return null
        if (row[0].string == "none" || row[1].int <= 0) return null
        val data = try { artURL(id.rawValue).readBytes() } catch (_: Exception) { return null }
        if (data.size.toLong() != row[1].int) return null
        return EmbeddedArtwork.of(row[0].string, data)
    }

    internal fun recover() {
        val pending = sql.query("SELECT id, stored_name, pending_partial FROM tracks WHERE pending_partial IS NOT NULL")
        val referenced = mutableSetOf<String>()
        for (row in pending) {
            val id = row[0].string
            val finalName = row[1].string
            val partial = row[2].string
            referenced += partial
            if (files.exists(partial) && !files.exists(finalName)) {
                files.promotePartial(partial, finalName)
                sql.run("UPDATE tracks SET pending_partial = NULL WHERE id = ?", listOf(Bind.Text(id)))
            } else if (files.exists(finalName)) {
                files.remove(partial)
                sql.run("UPDATE tracks SET pending_partial = NULL WHERE id = ?", listOf(Bind.Text(id)))
            } else {
                sql.run("DELETE FROM tracks WHERE id = ?", listOf(Bind.Text(id)))
            }
        }
        if (files.exists("incoming")) {
            val names = File(root, "incoming").list()?.toList() ?: emptyList()
            for (name in names) {
                if ("incoming/$name" !in referenced) files.remove("incoming/$name")
            }
        }
        removeUnreferencedFiles()
        reconcileArtworkFiles()
        trimArtwork()
    }

    /**
     * A song's file that no row refers to is left from a delete that stopped halfway. It is not
     * part of the library any more, so it is removed. Only the library's own folder is looked at.
     */
    private fun removeUnreferencedFiles() {
        val names = File(root, "owned").list()
        if (names == null || names.isEmpty()) return
        val referenced = sql.query("SELECT stored_name FROM tracks").map { it[0].string }.toSet()
        for (name in names) {
            if (!name.startsWith(".") && "owned/$name" !in referenced) files.remove("owned/$name")
        }
    }

    private fun migrate() {
        sql.execute(
            """
            CREATE TABLE IF NOT EXISTS tracks (
              id TEXT PRIMARY KEY NOT NULL,
              relative_path TEXT NOT NULL,
              byte_length INTEGER NOT NULL,
              modified_millis INTEGER NOT NULL,
              title TEXT NOT NULL,
              artist TEXT NOT NULL,
              album TEXT NOT NULL,
              album_artist TEXT NOT NULL,
              disc INTEGER NOT NULL,
              track_number INTEGER NOT NULL,
              format TEXT NOT NULL,
              stored_name TEXT NOT NULL,
              pending_partial TEXT,
              added_at INTEGER NOT NULL
            );
            """.trimIndent(),
        )
        sql.execute(
            """
            CREATE UNIQUE INDEX IF NOT EXISTS tracks_fingerprint
            ON tracks(relative_path, byte_length, modified_millis);
            """.trimIndent(),
        )
        // Finds a file the library has under another path. Without it every import read every row.
        sql.execute("CREATE INDEX IF NOT EXISTS tracks_size ON tracks(byte_length);")
        sql.execute(
            """
            CREATE TABLE IF NOT EXISTS artwork (
              track_id TEXT PRIMARY KEY NOT NULL,
              byte_length INTEGER NOT NULL,
              mime TEXT NOT NULL,
              added_at INTEGER NOT NULL
            );
            """.trimIndent(),
        )
        sql.execute(
            """
            CREATE TABLE IF NOT EXISTS links (
              id TEXT PRIMARY KEY NOT NULL,
              display_path TEXT NOT NULL UNIQUE,
              bookmark BLOB NOT NULL,
              status TEXT NOT NULL
            );
            """.trimIndent(),
        )
        sql.execute(
            """
            CREATE TABLE IF NOT EXISTS meta (
              key TEXT PRIMARY KEY NOT NULL,
              value TEXT NOT NULL
            );
            """.trimIndent(),
        )
        // Added after the first release: NULL until the file has been read for them.
        val columns = sql.query("PRAGMA table_info(tracks)").map { it[1].string }.toSet()
        if ("genre" !in columns) sql.execute("ALTER TABLE tracks ADD COLUMN genre TEXT")
        if ("compilation" !in columns) sql.execute("ALTER TABLE tracks ADD COLUMN compilation INTEGER")
        val rows = sql.query("SELECT value FROM meta WHERE key = 'schema'")
        if (rows.isEmpty()) {
            sql.run("INSERT INTO meta(key, value) VALUES('schema', '1')")
        } else if (rows[0][0].string != "1") {
            throw LibraryError.CorruptIndex
        }
        // Each time the reader learns to read more, the files it found no cover in are looked at
        // once more. 2: large covers and misnamed types. 3: M4A, WAV, AIFF, Ogg, and MP3 tags of
        // every kind, names included.
        val reader = sql.query("SELECT value FROM meta WHERE key = 'art_reader'")
        if (reader.firstOrNull()?.firstOrNull()?.string != "3") {
            sql.run("DELETE FROM artwork WHERE mime = 'none'")
            sql.run("INSERT INTO meta(key, value) VALUES('art_reader', '3') ON CONFLICT(key) DO UPDATE SET value = excluded.value")
        }
    }

    private fun importOne(source: ImportSource, crashAt: CrashPoint?): ImportItemResult {
        val filename = NSPath.lastPathComponent(source.relativePath)
        if (!source.file.canRead()) throw ImportFailure(ImportFailureReason.unreadable)
        val header = readHeader(source.file)
        val format = sniffFormat(header, filename) ?: throw ImportFailure(ImportFailureReason.unsupportedType)
        val counted = fileByteCount(source.file)
        // An empty file with an audio name is not audio. Left in, it would be a track that can never play.
        if (counted <= 0) throw ImportFailure(ImportFailureReason.unreadable)
        val existing = sql.query(
            "SELECT id, pending_partial, stored_name FROM tracks WHERE relative_path = ? AND byte_length = ? AND modified_millis = ?",
            listOf(Bind.Text(source.relativePath), Bind.Integer(counted), Bind.Integer(source.modifiedAtMillis)),
        )
        val row = existing.firstOrNull()
        if (row != null) {
            val id = TrackID.of(row[0].string) ?: throw LibraryError.CorruptIndex
            if (row[1].optionalString != null) recover()
            val settled = sql.query("SELECT id, pending_partial FROM tracks WHERE id = ?", listOf(Bind.Text(id.rawValue)))
            val settledRow = settled.firstOrNull()
            if (settledRow != null && settledRow[1].optionalString == null) {
                val stored = row[2].string
                if (files.exists(stored)) return ImportItemResult.Duplicate(id)
                // Its file is gone. The new one takes its place, so playlists still find the song.
                val partialName = "incoming/${id.rawValue}.partial"
                if (takeFile(source, partialName) != counted) {
                    try { files.remove(partialName) } catch (_: Exception) {}
                    throw ImportFailure(ImportFailureReason.unreadable)
                }
                files.promotePartial(partialName, stored)
                return ImportItemResult.Added(id)
            }
        }
        // Read before the file moves: a staged copy is gone from where it was once it is taken.
        val tags = source.tags ?: readTags(file = source.file)
        val described = describeTrack(source.relativePath, tags)
        // The same file under another path: a folder added again from the folder above it, or a
        // song that came in another way before. A cover it brings goes to a track that has none.
        sameFile(counted, described)?.let { id ->
            if (tags.artwork != null && hasArtwork(id) != true) rememberArtwork(tags.artwork, id)
            return ImportItemResult.Duplicate(id)
        }
        val id = mintID()
        val partialName = "incoming/${id.rawValue}.partial"
        val finalName = "owned/${id.rawValue}.${format.rawValue}"
        val byteLength = takeFile(source, partialName)
        if (byteLength != counted) {
            try { files.remove(partialName) } catch (_: Exception) {}
            throw ImportFailure(ImportFailureReason.unreadable)
        }
        if (crashAt == CrashPoint.afterPartial) throw LibraryError.Interrupted
        val addedAt = System.currentTimeMillis()
        sql.run(
            """
            INSERT INTO tracks(
              id, relative_path, byte_length, modified_millis, title, artist, album, album_artist,
              disc, track_number, format, stored_name, pending_partial, added_at, genre, compilation
            ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            listOf(
                Bind.Text(id.rawValue), Bind.Text(source.relativePath), Bind.Integer(byteLength), Bind.Integer(source.modifiedAtMillis),
                Bind.Text(described.title), Bind.Text(described.artist), Bind.Text(described.album), Bind.Text(described.albumArtist),
                Bind.Integer(described.disc.toLong()), Bind.Integer(described.trackNumber.toLong()), Bind.Text(format.rawValue),
                Bind.Text(finalName), Bind.Text(partialName), Bind.Integer(addedAt),
                Bind.Text(described.genre), Bind.Integer(if (described.compilation) 1 else 0),
            ),
        )
        if (crashAt == CrashPoint.afterInsert) throw LibraryError.Interrupted
        files.promotePartial(partialName, finalName)
        if (crashAt == CrashPoint.afterPromote) throw LibraryError.Interrupted
        sql.run("UPDATE tracks SET pending_partial = NULL WHERE id = ?", listOf(Bind.Text(id.rawValue)))
        rememberArtwork(tags.artwork, id)
        return ImportItemResult.Added(id)
    }

    private fun takeFile(source: ImportSource, partialName: String): Long =
        if (source.staged) files.adoptPartial(source.file, partialName) else files.writePartial(source.file, partialName)

    /**
     * The track the library already holds for a file at another path: one of the same size, with
     * the same title, artist, album, disc and number as the file's tags describe. A track whose
     * own file is gone does not count, so the new file can take its place.
     */
    private fun sameFile(byteLength: Long, described: DescribedTrack): TrackID? {
        val rows = sql.query(
            """
            SELECT id, stored_name FROM tracks
            WHERE byte_length = ? AND title = ? AND artist = ? AND album = ? AND disc = ? AND track_number = ?
              AND pending_partial IS NULL
            ORDER BY added_at
            """.trimIndent(),
            listOf(
                Bind.Integer(byteLength), Bind.Text(described.title), Bind.Text(described.artist), Bind.Text(described.album),
                Bind.Integer(described.disc.toLong()), Bind.Integer(described.trackNumber.toLong()),
            ),
        )
        for (row in rows) {
            if (!files.exists(row[1].string)) continue
            TrackID.of(row[0].string)?.let { return it }
        }
        return null
    }

    private fun rememberArtwork(found: EmbeddedArtwork?, id: TrackID) {
        if (found == null) {
            try { markNoArtwork(id) } catch (_: Exception) {}
            return
        }
        // Kept at the size the screen shows it. The file still holds the original.
        val artwork = shrunkCover(found)
        try {
            if (!storeArtwork(artwork, id, nextArtworkTime())) markNoArtwork(id)
        } catch (_: Exception) {
            return
        }
    }

    private fun nextArtworkTime(): Long {
        val now = System.currentTimeMillis()
        artworkClock = maxOf(artworkClock + 1, now)
        return artworkClock
    }

    private data class ArtRow(val id: String, val bytes: Long)

    private fun artworkBytes(excluding: String): Long {
        val rows = sql.query(
            "SELECT COALESCE(SUM(byte_length), 0) FROM artwork WHERE track_id != ?",
            listOf(Bind.Text(excluding)),
        )
        return rows.firstOrNull()?.firstOrNull()?.int ?: 0
    }

    private fun oldestArtwork(excluding: String): ArtRow? {
        val rows = sql.query(
            """
            SELECT track_id, byte_length FROM artwork
            WHERE track_id != ? AND byte_length > 0
            ORDER BY added_at, track_id LIMIT 1
            """.trimIndent(),
            listOf(Bind.Text(excluding)),
        )
        return rows.firstOrNull()?.let { ArtRow(it[0].string, it[1].int) }
    }

    private fun markNoArtwork(id: TrackID) {
        val existing = sql.query("SELECT track_id FROM artwork WHERE track_id = ?", listOf(Bind.Text(id.rawValue)))
        if (existing.isNotEmpty()) return
        sql.run(
            "INSERT INTO artwork(track_id, byte_length, mime, added_at) VALUES(?, 0, 'none', ?)",
            listOf(Bind.Text(id.rawValue), Bind.Integer(nextArtworkTime())),
        )
    }

    private fun writeArtFile(data: ByteArray, id: String) {
        val directory = File(root, "art")
        createDirectories(directory)
        val partial = File(directory, "$id.partial")
        writeAtomically(partial, data)
        val destination = artURL(id)
        if (destination.exists()) removeItem(destination)
        moveItem(partial, destination)
    }

    private fun artURL(rowID: String): File = File(File(root, "art"), rowID)

    private fun deleteArtwork(id: String) {
        sql.run("DELETE FROM artwork WHERE track_id = ?", listOf(Bind.Text(id)))
        val file = artURL(id)
        if (file.exists()) removeItem(file)
    }

    /**
     * Makes room by dropping a cover. That it was let go is remembered: a track nothing is known
     * about is read again at the next launch, and past the budget that would push out another
     * cover, at every launch, without end.
     */
    private fun letGoOfArtwork(id: String) {
        deleteArtwork(id)
        sql.run("INSERT INTO artwork(track_id, byte_length, mime, added_at) VALUES(?, 0, 'let go', 0)", listOf(Bind.Text(id)))
    }

    private fun reconcileArtworkFiles() {
        val directory = File(root, "art")
        val names = directory.list()?.toList() ?: emptyList()
        val liveRows = sql.query("SELECT id FROM tracks WHERE pending_partial IS NULL")
        val live = liveRows.map { it[0].string }.toSet()
        for (name in names) {
            if (name.endsWith(".partial")) try { removeItem(File(directory, name)) } catch (_: Exception) {}
        }
        for (name in names) {
            if (!name.endsWith(".partial") && name !in live) deleteArtwork(name)
        }
        val artRows = sql.query("SELECT track_id, byte_length FROM artwork")
        for (row in artRows) {
            val id = row[0].string
            if (id !in live) {
                deleteArtwork(id)
                continue
            }
            if (row[1].int > 0 && !artURL(id).exists()) {
                sql.run("DELETE FROM artwork WHERE track_id = ?", listOf(Bind.Text(id)))
            }
        }
    }

    private fun trimArtwork() {
        var used = artworkBytes(excluding = "")
        while (used > artworkBudget.totalBytes) {
            val oldest = oldestArtwork(excluding = "") ?: break
            letGoOfArtwork(oldest.id)
            used -= oldest.bytes
        }
    }

    /** The file's first 16 bytes, or all of a shorter one. `InputStream.readNBytes` came with Android 13. */
    private fun readHeader(file: File): ByteArray = FileInputStream(file).use { input ->
        val header = ByteArray(16)
        var count = 0
        while (count < header.size) {
            val read = input.read(header, count, header.size - count)
            if (read < 0) break
            count += read
        }
        header.copyOf(count)
    }

    private fun fileByteCount(file: File): Long =
        fileSize(file) ?: throw ImportFailure(ImportFailureReason.unreadable)

    companion object {
        /**
         * An empty library held in memory, for when the one on disk cannot be opened. The app can
         * start with it, but nothing added to it would be kept, so nothing should be added. Making
         * it touches no disk, so it cannot fail as the library on disk did.
         */
        fun inMemory(): LibraryStore {
            val root = File(System.getProperty("java.io.tmpdir") ?: "/tmp", "1Pod-unopened")
            return LibraryStore(root, POSIXFileStaging(root), ::defaultMint, memory = true)
        }

        private fun defaultMint(): TrackID = TrackID.of(UUID.randomUUID().toString().lowercase())!!

        /** Makes the library's folders before the store opens, as the Swift convenience init does. */
        private fun prepared(root: File): File {
            createDirectories(root)
            createDirectories(File(root, "incoming"))
            createDirectories(File(root, "owned"))
            createDirectories(File(root, "art"))
            return root
        }
    }
}
