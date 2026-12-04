package app.onepod.core

// Web addresses are Strings in the Kotlin core. These helpers do what Foundation's
// URLComponents does with query items, so the addresses come out byte for byte the same.

private const val queryAllowed = "-._~!$'()*+,;:@/?"

/**
 * A query item's name or value, encoded as `URLComponents.queryItems` encodes it: letters,
 * digits and `-._~!$'()*+,;:@/?` stay as they are (a "+" too), everything else is UTF-8
 * percent-encoded with upper-case hex.
 */
fun encodeQueryPart(text: String): String {
    val out = StringBuilder()
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        val b = byte.toInt() and 0xFF
        val c = b.toChar()
        if (b < 0x80 && (c.isLetterOrDigit() || c in queryAllowed)) out.append(c)
        else out.append('%').append("0123456789ABCDEF"[b shr 4]).append("0123456789ABCDEF"[b and 0xF])
    }
    return out.toString()
}

/** `name=value&name=value`, each part encoded by `encodeQueryPart`. */
fun queryString(items: List<Pair<String, String>>): String =
    items.joinToString("&") { (name, value) -> encodeQueryPart(name) + "=" + encodeQueryPart(value) }
