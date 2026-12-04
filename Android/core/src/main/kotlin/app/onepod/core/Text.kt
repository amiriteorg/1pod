package app.onepod.core

import java.text.Collator
import java.util.Locale

// Helpers for what Foundation's strings do and Kotlin's do not.

private val collator: Collator = Collator.getInstance(Locale.ROOT).apply { strength = Collator.SECONDARY }
private val caseCollator: Collator = Collator.getInstance(Locale.ROOT).apply { strength = Collator.TERTIARY }

/**
 * Foundation's `localizedStandardCompare`: the order Finder sorts names in. Case is ignored,
 * accents are not, and runs of digits compare as numbers, so "Track 2" comes before "Track 10".
 * Returns a negative number, zero or a positive number, as `compareTo` does.
 */
fun standardCompare(a: String, b: String): Int {
    val left = runs(a)
    val right = runs(b)
    var zeros = 0
    for (i in 0 until minOf(left.size, right.size)) {
        val x = left[i]
        val y = right[i]
        val bothNumbers = x[0].isDigit() && y[0].isDigit()
        val order = if (bothNumbers) {
            val p = x.trimStart('0')
            val q = y.trimStart('0')
            if (zeros == 0) zeros = x.length - y.length
            if (p.length != q.length) p.length - q.length else p.compareTo(q)
        } else {
            collator.compare(x, y)
        }
        if (order != 0) return order
    }
    if (left.size != right.size) return left.size - right.size
    // Equal but for leading zeros or case: the shorter number first, then lower case, as Foundation does.
    return if (zeros != 0) zeros else caseCollator.compare(a, b)
}

/** `standardCompare` as a comparator. */
val standardOrder: Comparator<String> = Comparator(::standardCompare)

private fun runs(text: String): List<String> {
    val out = mutableListOf<String>()
    var start = 0
    for (i in 1..text.length) {
        if (i == text.length || text[i].isDigit() != text[start].isDigit()) {
            out += text.substring(start, i)
            start = i
        }
    }
    return out
}

/**
 * Swift's `==` on two Strings, which compares them by canonical equivalence: "é" written as one
 * scalar and as "e" with a combining accent are the same name. Kotlin's compares UTF-16 units.
 */
internal fun sameText(lhs: String, rhs: String): Boolean = lhs == rhs || canonicalForm(lhs) == canonicalForm(rhs)

/** A name as a Swift Set or Dictionary of Strings tells names apart: by canonical form. */
fun nameKey(name: String): String = canonicalForm(name)

/** Swift's `max`: the second when it is not less than the first. A NaN second loses. */
internal fun swiftMax(x: Double, y: Double): Double = if (y >= x) y else x

/** Swift's `min`: the second when it is less than the first. A NaN second loses. */
internal fun swiftMin(x: Double, y: Double): Double = if (y < x) y else x
