package app.onepod.core

import java.text.Collator
import java.util.Locale

// Helpers for what Foundation's strings do and Kotlin's do not.

/** The phone's language's collation, without and with case. Made again when the language changes. */
private class Collators(val locale: Locale) {
    val accents: Collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    val cases: Collator = Collator.getInstance(locale).apply { strength = Collator.TERTIARY }
}

@Volatile private var collators = Collators(Locale.getDefault())

private fun collators(): Collators {
    val now = Locale.getDefault()
    return collators.takeIf { it.locale == now } ?: Collators(now).also { collators = it }
}

/**
 * Foundation's `localizedStandardCompare`: the order Finder sorts names in, in the phone's
 * language, as the iPhone's current locale. Case is ignored, accents are not, and runs of digits
 * compare as numbers, so "Track 2" comes before "Track 10". Returns a negative number, zero or a
 * positive number, as `compareTo` does. On Android the collation is ICU's, as Foundation's is; the
 * JVM's own, which the tests run on, places some scripts and symbols differently.
 */
fun standardCompare(a: String, b: String): Int {
    val (collator, caseCollator) = collators().let { it.accents to it.cases }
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
 * Swift's `<` on two Strings in one normal form: by Unicode scalar. Kotlin's compares UTF-16 units,
 * which puts a character past U+FFFF, such as an emoji, before U+E000 to U+FFFF.
 */
internal fun scalarCompare(lhs: String, rhs: String): Int {
    for (index in 0 until minOf(lhs.length, rhs.length)) {
        val a = lhs[index]
        val b = rhs[index]
        if (a == b) continue
        // Where only one is half of a pair, that one stands for a scalar past U+FFFF, the larger.
        return if (a.isSurrogate() == b.isSurrogate()) a.compareTo(b) else if (a.isSurrogate()) 1 else -1
    }
    return lhs.length.compareTo(rhs.length)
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
