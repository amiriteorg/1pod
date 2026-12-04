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
