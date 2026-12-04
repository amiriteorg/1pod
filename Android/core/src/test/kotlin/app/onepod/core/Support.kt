package app.onepod.core

import java.io.File
import java.util.UUID

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/Support.swift.

object Fixture {
    /** The repository root, which Gradle passes in as `onepod.repo`. */
    val root: File get() = File(System.getProperty("onepod.repo") ?: error("Run the tests through Gradle"))

    val audio: File get() = File(root, "Assets/Audio")

    fun makeRoot(): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "1pod-${UUID.randomUUID()}")
        check(dir.mkdirs())
        return dir
    }
}

/** Ported from Support.swift: an engine the tests move by hand. */
class ManualEngine : PlaybackEngine {
    override var isPlaying = false
    override var position = 0.0
    override var duration = 30.0
    override var loadedURL: String? = null

    override fun load(url: String) {
        loadedURL = url
        position = 0.0
        isPlaying = false
    }

    override fun play() { isPlaying = true }
    override fun pause() { isPlaying = false }
    override fun seek(to: Double) { position = to }
}

fun id(raw: String): TrackID = TrackID.of(raw) ?: error("Not a track id: $raw")

fun sampleTrack(
    id: String,
    title: String = "Song",
    album: String = "Album",
    artist: String = "Artist",
    disc: Int = 1,
    number: Int = 1,
    folder: String = "Album",
): Track = Track(
    id = id(id),
    collection = CollectionKind.owned,
    relativePath = "$folder/$title.mp3",
    byteLength = 10,
    modifiedAtMillis = 1,
    title = title,
    artist = artist,
    album = album,
    albumArtist = artist,
    disc = disc,
    trackNumber = number,
    format = AudioFormat.mp3,
    folder = folder,
    available = true,
)
