package app.onepod.player

import app.onepod.core.AlbumKey
import app.onepod.core.AudioTags
import app.onepod.core.DownloadLine
import app.onepod.core.EmbeddedArtwork
import app.onepod.core.ImportFailureReason
import app.onepod.core.ImportItemResult
import app.onepod.core.ImportReport
import app.onepod.core.ImportSource
import app.onepod.core.Page
import app.onepod.core.TrackID
import app.onepod.core.audiobookKey
import app.onepod.core.newScratchFolder
import app.onepod.core.stagingFailure
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.isActive

// Ported from iOS/1Pod/Fetches.swift.

/**
 * Something being brought into the library from the internet: a LibriVox book, a concert, a book
 * from Audiobookshelf, or a file by its address. It is one row in the line of downloads.
 */
internal class Fetch(
    val title: String,
    val parts: List<Part>,
    /** Seconds a request waits with nothing arriving. */
    val timeout: Double,
    /** For the listener's own server: a redirect is followed only on that server. */
    val sameServer: Boolean = false,
    /** A picture for the files that have none. */
    val cover: suspend () -> EmbeddedArtwork? = { null },
    /** Told the library's id of each part when all are in, null for one that could not be kept. */
    val done: (List<TrackID?>) -> Unit = {},
) {
    /** One file of it, the names it goes under, and where the library keeps it. */
    class Part(
        val name: String,
        val path: String,
        val byteLength: Long,
        /** Null keeps the names the file has in it. */
        val tags: AudioTags?,
        /** Made as the file's turn comes, so the key in it has not run out by then. Null when it cannot be. */
        val request: suspend () -> Request?,
    )

    data class Request(val address: String, val headers: List<Pair<String, String>>)
}

/**
 * How far a download has got, 0 to 1. An address says how long its file is only once it answers, so
 * a file by itself goes by that, and one of several by what all of them come to.
 */
internal fun fetchShare(parts: Int, before: Long, bytes: Long, expected: Long, whole: Long): Double =
    if (parts == 1 && expected > 0) bytes.toDouble() / expected else (before + bytes).toDouble() / whole

/** Puts something in the line of downloads. One that is in it already is not added again. */
internal fun AppModel.fetch(key: String, job: Fetch) {
    if (!canAddToLibrary() || job.parts.isEmpty()) return
    val (line, joined) = fetchLine.add(key, job)
    fetchLine = line
    when (joined) {
        is DownloadLine.Joined.Started -> {
            notice = "Downloading ${job.title}"
            startFetch(joined.entry)
        }
        DownloadLine.Joined.Waiting -> notice = "${job.title} is in line to download."
        is DownloadLine.Joined.Already -> {}
    }
}

/**
 * What the Download row is while the download runs or waits: how far it has got, and a press stops
 * it. It is the same row, so the ones after it do not move.
 */
internal fun AppModel.fetchRow(key: String): PageRow? {
    val entry = fetchLine.running.firstOrNull { it.key == key }
    val row = if (entry != null) {
        val hint = if (entry.job.parts.size > 1) entry.count?.let { "${it.done} of ${it.total}" } ?: "…" else "${(fetchShare * 100).toInt()}%"
        LCDRow(title = "Stop Download", hint = hint, progress = fetchShare)
    } else if (fetchLine.isWaiting(key)) {
        LCDRow(title = "Stop Download", hint = "Waiting")
    } else {
        return null
    }
    return PageRow(row, press = { stopFetch(key) })
}

/** Stops a download. The parts that are in stay. */
internal fun AppModel.stopFetch(key: String) {
    val (line, left) = fetchLine.leave(key)
    fetchLine = line
    if (left.stopped != null) {
        fetchJob?.cancel()
        fetchJob = null
        fetchShare = 0.0
    }
    left.started.forEach { startFetch(it) }
}

private fun AppModel.startFetch(entry: DownloadLine.Entry<Fetch>) {
    val job = entry.job
    fetchShare = 0.0
    fetchJob = task {
        val scratch = newScratchFolder(within = importScratch)
        try {
            val ids = mutableListOf<TrackID?>()
            val results = mutableListOf<ImportItemResult>()
            var art: EmbeddedArtwork? = null
            var asked = false
            val whole = max(1L, job.parts.sumOf { max(0L, it.byteLength) })
            var got = 0L
            for ((index, part) in job.parts.withIndex()) {
                fetchLine = fetchLine.count(entry.ticket, done = index + 1, of = job.parts.size)
                val known = attempt { store.imported(part.path, part.byteLength, 0) }
                if (known != null) {
                    ids.add(known)
                    results.add(ImportItemResult.Duplicate(known))
                    got += part.byteLength
                    fetchShare = min(1.0, got.toDouble() / whole)
                    continue
                }
                val before = got
                val file = File(scratch, UUID.randomUUID().toString().uppercase() + "." + pathExtension(part.path))
                var shown = fetchShare
                val request = part.request()
                val status = if (request == null) null else tryOrNull {
                    Requests.download(request.address, file, request.headers, job.timeout, job.sameServer) { bytes, expected ->
                        val share = min(0.99, fetchShare(job.parts.size, before, bytes, expected, whole))
                        // Told on the main thread only when it has moved enough to show.
                        if (share - shown >= 0.01) {
                            shown = share
                            task { if (fetchLine.running.any { it.ticket == entry.ticket } && share > fetchShare) fetchShare = share }
                        }
                    }
                }
                got += part.byteLength
                if (status != 200) {
                    file.delete()
                    ids.add(null)
                    results.add(ImportItemResult.Failed(part.name, ImportFailureReason.unreadable))
                    continue
                }
                AppModel.offMain { AppModel.stage(file, scratch, take = true) }.fold(
                    onSuccess = { ready ->
                        var tags = part.tags?.let { it.copy(artwork = ready.tags.artwork, compilation = ready.tags.compilation, genre = it.genre ?: ready.tags.genre) } ?: ready.tags
                        if (tags.artwork == null) {
                            if (!asked) art = job.cover()
                            asked = true
                            tags = tags.copy(artwork = art)
                        }
                        val source = ImportSource(part.path, 0, ready.copy, staged = true, tags = tags)
                        val report = attempt { store.import(listOf(source)) } ?: ImportReport(listOf(ImportItemResult.Failed(part.name, ImportFailureReason.unreadable)))
                        ready.copy.delete()
                        ids.add(report.added.firstOrNull() ?: report.duplicates.firstOrNull())
                        results += report.results
                    },
                    onFailure = { error ->
                        file.delete()
                        ids.add(null)
                        results.add(stagingFailure(part.name, error))
                    },
                )
            }
            reloadOwned()
            if (!isActive) return@task
            fetchJob = null
            fetchShare = 0.0
            val failed = ids.count { it == null }
            job.done(ids)
            notice = when (failed) {
                0 -> "${job.title} is on this phone."
                ids.size -> "Could not download ${job.title}."
                else -> "${job.title}: $failed of ${ids.size} files could not be downloaded."
            }
            prefetchCovers()
            val (line, next) = fetchLine.finish(entry.ticket)
            fetchLine = line
            next.forEach { startFetch(it) }
        } finally {
            scratch.deleteRecursively()
            // Stopped part way: what was in by then stays.
            if (!isActive) reloadOwned()
        }
    }
}

/** How many files of something are on the phone, by the folder the library keeps them in. */
internal fun AppModel.countOnPhone(paths: List<String>): Int {
    val wanted = paths.toSet()
    return owned.count { it.relativePath in wanted }
}

/** Opens what was brought in: a book, or an album. */
internal fun AppModel.openKept(path: String) {
    val track = owned.firstOrNull { it.relativePath == path } ?: return
    if (track.isAudiobook) {
        loadChapters(track)
        open(Page.Audiobook(audiobookKey(track), index = 0))
    } else {
        showOwnedCollection()
        open(Page.Album(AlbumKey(artist = track.groupingArtist, title = track.album), index = 0))
    }
}
