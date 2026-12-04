package app.onepod.core

import java.io.File

// Ported from Native/OnePodCore/Sources/OnePodCore/KeptCovers.swift.

/**
 * Covers fetched from a server, kept on the phone so they are not fetched again each time the app
 * opens. Each is kept under a name, such as the folder it was found for, with a mark that says
 * which picture on the server it came from: when the mark no longer matches, it is fetched again.
 */
data class KeptCovers(val directory: File) {
    /** The cover kept under a name, or null when there is none or it is not a picture. */
    fun picture(name: String): EmbeddedArtwork? {
        val bytes = try { file(name, "cover").readBytes() } catch (_: Exception) { return null }
        return EmbeddedArtwork.of("", bytes)
    }

    /** The mark the cover under a name was kept with. */
    fun mark(name: String): String? =
        try { String(file(name, "mark").readBytes(), Charsets.UTF_8) } catch (_: Exception) { null }

    /** Keeps a cover. The mark is written last, so a cover written halfway is never taken as current. */
    fun keep(art: EmbeddedArtwork, mark: String, name: String) {
        try { removeItem(file(name, "mark")) } catch (_: Exception) {}
        try { createDirectories(directory) } catch (_: Exception) {}
        try { writeAtomically(file(name, "cover"), art.bytes) } catch (_: Exception) { return }
        try { writeAtomically(file(name, "mark"), mark.toByteArray(Charsets.UTF_8)) } catch (_: Exception) {}
    }

    fun forget(name: String) {
        try { removeItem(file(name, "mark")) } catch (_: Exception) {}
        try { removeItem(file(name, "cover")) } catch (_: Exception) {}
    }

    /** Only hex from the name reaches the file system. */
    private fun file(name: String, kind: String): File = File(directory, stableName(name) + "." + kind)
}
