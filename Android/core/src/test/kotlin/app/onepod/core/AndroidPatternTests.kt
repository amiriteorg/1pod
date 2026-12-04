package app.onepod.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Not a port of a Swift test. Smart.kt's patterns used Java's (?U) flag for ICU's Unicode `\s`.
 * Android's regular expressions refuse that flag, so the first rating or cover lookup crashed the
 * app there. The spaces are now written out; these check they still read as ICU reads them.
 */
class AndroidPatternTests {
    @Test
    fun noPatternUsesAFlagAndroidRefuses() {
        val source = java.io.File("src/main/kotlin/app/onepod/core").walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        // A pattern that starts with the flag, as a string does: "(?U)… or """(?U)…
        assertFalse(Regex("\"\\(\\?U\\)").containsMatchIn(source), "Android's regular expressions refuse (?U)")
        assertFalse(source.contains("UNICODE_CHARACTER_CLASS"), "Android's regular expressions refuse UNICODE_CHARACTER_CLASS")
    }

    @Test
    fun aYearInFrontIsTakenOffWhateverSpaceFollowsIt() {
        for (gap in listOf(" ", " ", "　", " ", "\t")) {
            assertEquals("Songs From The Big Chair", plainAlbumTitle("1985${gap}-${gap}Songs From The Big Chair"))
            assertEquals("Songs From The Big Chair", plainAlbumTitle("(1985)${gap}Songs From The Big Chair"))
        }
        // The zero width space is not one, for ICU either.
        assertEquals("1985​-​Album", plainAlbumTitle("1985​-​Album"))
    }
}
