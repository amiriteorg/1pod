package app.onepod.core

// Ported from Native/OnePodCore/Sources/OnePodCore/Subsonic.swift.

/**
 * A name that depends only on what it is given, with nothing in it but hex. Used for ids and
 * for file names, so nothing the server sends becomes part of a path. FNV-1a over UTF-8.
 */
fun stableName(text: String): String {
    var hash = -0x340d631b7bdddcdbL // 0xCBF29CE484222325
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= 0x100000001B3L
    }
    return java.lang.Long.toUnsignedString(hash, 16)
}

/** Where the listener is on the server. It carries its own title, so a page can name itself. */
@kotlinx.serialization.Serializable
data class ServerPlace(
    val kind: Kind,
    /** The artist, album or playlist, or for `albums` which list: newest, recent, frequent, random. */
    val id: String = "",
    val title: String,
) {
    @kotlinx.serialization.Serializable
    enum class Kind { root, artists, artist, albums, album, playlists, playlist, radio }

    /** Names the listing this place shows. */
    val key: String get() = kind.name + "/" + id

    companion object {
        val root = ServerPlace(Kind.root, title = "Music server")
    }
}
