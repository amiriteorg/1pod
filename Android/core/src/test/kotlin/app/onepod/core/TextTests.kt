package app.onepod.core

import kotlin.test.Test
import kotlin.test.assertEquals

// New on Android: the helpers that stand in for Foundation, checked against what Swift answers
// (worked out with `swift` on macOS 27, Swift 6.4.2).
class TextTests {
    @Test fun testStableNameMatchesTheSwiftHash() {
        assertEquals("e71fa2190541574b", stableName("abc"))
        assertEquals("93283dd5b939421b", stableName("Ünïcode/ä"))
        assertEquals("cbf29ce484222325", stableName(""))
    }

    @Test fun testStandardCompareSortsAsFoundationDoes() {
        val swift = listOf(
            Triple("Track 2", "Track 10", -1),
            Triple("apple", "Banana", -1),
            Triple("éclair", "eclair", 1),
            Triple("a", "A", -1),
            Triple("x10y", "x9z", 1),
            Triple("The B", "the a", 1),
            Triple("01", "1", 1),
        )
        for ((a, b, sign) in swift) {
            assertEquals(sign, Integer.signum(standardCompare(a, b)), "$a vs $b")
            assertEquals(-sign, Integer.signum(standardCompare(b, a)), "$b vs $a")
        }
        assertEquals(0, standardCompare("Same", "Same"))
    }

    @Test fun testStandardCompareFollowsThePhonesLanguage() {
        // localizedStandardCompare orders by the current locale: Swedish puts "Ö" after "Z".
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals(-1, Integer.signum(standardCompare("\u00D6l", "Zebra")))
            java.util.Locale.setDefault(java.util.Locale("sv", "SE"))
            assertEquals(1, Integer.signum(standardCompare("\u00D6l", "Zebra")))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }
}
