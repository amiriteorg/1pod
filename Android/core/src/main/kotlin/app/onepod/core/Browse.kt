package app.onepod.core

import java.text.Normalizer

// Ported from Native/OnePodCore/Sources/OnePodCore/Browse.swift.

private val combiningMarks = Regex("\\p{Mn}+")

/** Foundation's `folding(options: [.caseInsensitive, .diacriticInsensitive])`. */
internal fun folded(text: String): String =
    combiningMarks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()

/**
 * How a name sorts: without "The", "A" or "An" in front, ignoring case and accents. Numbers in
 * it sort by their value, so "Track 2" comes before "Track 10".
 */
fun sortName(name: String): String {
    var folded = folded(name.trim())
    for (article in listOf("the ", "a ", "an ")) {
        if (folded.startsWith(article) && folded.length > article.length) {
            folded = folded.substring(article.length)
            break
        }
    }
    // Every run of digits is padded to the same width, so plain comparison puts 2 before 10.
    val key = StringBuilder()
    val digits = StringBuilder()
    fun flush() {
        if (digits.isEmpty()) return
        repeat(maxOf(0, 12 - digits.length)) { key.append('0') }
        key.append(digits)
        digits.setLength(0)
    }
    for (character in folded) {
        if (character in '0'..'9') {
            digits.append(character)
            continue
        }
        flush()
        key.append(character)
    }
    flush()
    return key.toString()
}

/**
 * Items in A to Z order by a name. Items with the same name keep the order they came in. The keys
 * are made once, and compared plainly: a locale-aware comparison for every pair took seconds for
 * a library of thousands.
 */
internal fun <T> sortedByName(items: List<T>, name: (T) -> String): List<T> {
    val keys = items.map { sortName(name(it)) }
    // sortedBy is stable, so equal names keep their order.
    return items.indices.sortedBy { keys[it] }.map { items[it] }
}
