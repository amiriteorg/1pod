package app.onepod.core

import java.io.File

// Ported from Native/OnePodCore/Sources/OnePodCore/DemoCatalog.swift. On Android the demo files
// are copied out of the app's assets, and `audioDirectory` is where they were copied to.

object DemoCatalog {
    data class Record(
        val id: String,
        val title: String,
        val artist: String,
        val album: String,
        val file: String,
        val format: AudioFormat,
        val duration: Double,
    )

    val records: List<Record> = listOf(
        Record("orbit", "Low Orbit", "Phase Index", "Soft Relay", "orbit.flac", AudioFormat.flac, 20.43),
        Record("glass", "Glass Hours", "Sora Vale", "Crosslight", "glass.mp3", AudioFormat.mp3, 17.30),
        Record("drift", "Cold Inlet", "North Array", "Tidal Forms", "drift.m4a", AudioFormat.m4a, 22.59),
    )

    fun tracks(audioDirectory: File): List<Track> = records.mapNotNull { record ->
        val id = TrackID.of(record.id) ?: return@mapNotNull null
        val url = File(audioDirectory, record.file)
        Track(
            id = id,
            collection = CollectionKind.demo,
            relativePath = "Audio/${record.file}",
            byteLength = fileSize(url) ?: 0,
            modifiedAtMillis = 0,
            title = record.title,
            artist = record.artist,
            album = record.album,
            albumArtist = record.artist,
            disc = 1,
            trackNumber = 0,
            format = record.format,
            folder = record.album,
            available = url.exists(),
        )
    }

    fun fileURL(id: TrackID, audioDirectory: File): File? {
        val record = records.firstOrNull { it.id == id.rawValue } ?: return null
        val url = File(audioDirectory, record.file)
        return if (url.exists()) url else null
    }
}
