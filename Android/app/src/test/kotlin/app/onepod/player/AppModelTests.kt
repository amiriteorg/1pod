package app.onepod.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure parts of AppModel's Android glue: reading a picked folder, the brightness curve, rounding and progress. */
class AppModelTests {
    private fun node(path: String, size: Long = 1000, modified: Long = 0) = PickedDocuments.Node(path, "id:$path", size, modified)

    @Test
    fun aWalkedFolderKeepsAudioInPathOrderAndItsPicturesApart() {
        val (audio, pictures) = PickedDocuments.select(
            listOf(
                node("B Side/02 Two.flac"),
                node("A Side/10 Ten.mp3"),
                node("A Side/9 Nine.mp3"),
                node("A Side/cover.jpg"),
                node("A Side/notes.txt"),
                node("B Side/Scans/front.PNG"),
                node("Book.m4b"),
            ),
        )
        // By path, compared scalar by scalar, as the iPhone's folder walk sorts them: "10" before "9".
        assertEquals(listOf("A Side/10 Ten.mp3", "A Side/9 Nine.mp3", "B Side/02 Two.flac", "Book.m4b"), audio.map { it.path })
        assertEquals(listOf("A Side/cover.jpg", "B Side/Scans/front.PNG"), pictures.map { it.path })
    }

    @Test
    fun hiddenFilesAndFoldersArePassedOver() {
        val (audio, pictures) = PickedDocuments.select(
            listOf(node(".hidden.mp3"), node(".Trash/song.mp3"), node("Album/._song.mp3"), node("Album/song.mp3"), node(".covers/cover.jpg")),
        )
        assertEquals(listOf("Album/song.mp3"), audio.map { it.path })
        assertTrue(pictures.isEmpty())
    }

    @Test
    fun emptyOrHugePicturesAreNotCopied() {
        val (_, pictures) = PickedDocuments.select(listOf(node("cover.jpg", size = 0), node("folder.jpg", size = 30_000_000), node("front.jpg")))
        assertEquals(listOf("front.jpg"), pictures.map { it.path })
    }

    @Test
    fun scalarOrderPutsSupplementaryCharactersAfterTheBasicPlane() {
        // UTF-16 would put U+1F3B5 (a surrogate pair, D83C…) before U+FF21; scalars put it after.
        assertTrue(PickedDocuments.scalarCompare("🎵", "Ａ") > 0)
        assertTrue(PickedDocuments.scalarCompare("Album", "Album/1") < 0)
        assertEquals(0, PickedDocuments.scalarCompare("same", "same"))
    }

    @Test
    fun aTreeIsNamedByItsPathOnTheStorage() {
        val storage = "com.android.externalstorage.documents"
        assertEquals("Music/Albums", PickedDocuments.displayPath(storage, "primary:Music/Albums", "Albums"))
        assertEquals("Music", PickedDocuments.displayPath(storage, "primary:Music", "Music"))
        // The root of a storage has no path of its own; its name stands in.
        assertEquals("Internal storage", PickedDocuments.displayPath(storage, "primary:", "Internal storage"))
        // Another provider's id means nothing to the listener.
        assertEquals("Downloads", PickedDocuments.displayPath("com.android.providers.downloads.documents", "msf:12", "Downloads"))
        assertEquals("msf:12", PickedDocuments.displayPath(null, "msf:12", ""))
    }

    @Test
    fun brightnessIsReadOnTheSlidersScale() {
        assertEquals(0.0, sliderBrightness(0.0), 1e-9)
        assertEquals(1.0, sliderBrightness(1.0), 1e-6)
        // A twelfth of the light is half way along the slider.
        assertEquals(0.5, sliderBrightness(1.0 / 12), 1e-9)
        // Dim but not dark: a quarter of the light is past the 0.35 Night dim threshold.
        assertTrue(sliderBrightness(0.25) > 0.35)
        assertTrue(sliderBrightness(0.02) < 0.35)
        assertEquals(1.0, sliderBrightness(2.0), 1e-6)
    }

    @Test
    fun roundingIsSwiftsHalvesAwayFromZero() {
        assertEquals(3, swiftRound(2.5))
        assertEquals(2, swiftRound(2.49))
        assertEquals(-3, swiftRound(-2.5))
        assertEquals(1, swiftRound(0.5))
    }

    @Test
    fun importProgressCountsTheFileBeingCopiedAsNotYetDone() {
        assertEquals(0.0, ImportProgress(0, 4).fraction, 0.0)
        assertEquals(0.0, ImportProgress(1, 4).fraction, 0.0)
        assertEquals(0.75, ImportProgress(4, 4).fraction, 1e-12)
        assertEquals(0.0, ImportProgress(3, 0).fraction, 0.0)
    }

    @Test
    fun aFoldersPlaylistsAreFoundAndHiddenOnesPassedOver() {
        val lists = PickedDocuments.playlists(listOf(node("b/Mix.m3u8"), node("a.M3U"), node("song.mp3"), node(".old/x.m3u"), node("shows.opml")))
        assertEquals(listOf("a.M3U", "b/Mix.m3u8"), lists.map { it.path })
        assertTrue(PickedDocuments.isList("shows.OPML") && PickedDocuments.isList("shows.xml") && PickedDocuments.isList("mix.m3u"))
        assertFalse(PickedDocuments.isList("song.mp3") || PickedDocuments.isList("opml"))
    }

    @Test
    fun aSharedFileIsNamedByItsTypeAndIsNeverAPath() {
        val none = { _: String -> null }
        assertEquals("song.mp3", PickedDocuments.fileName("song.mp3", "audio/mpeg", none))
        assertEquals("1234.mp3", PickedDocuments.fileName("1234", "audio/mpeg", none))
        assertEquals("My shows.opml", PickedDocuments.fileName("My shows", "text/x-opml", none))
        assertEquals("Mix.m3u8", PickedDocuments.fileName("Mix", "audio/x-mpegurl", none))
        assertEquals("take.flac", PickedDocuments.fileName("take", "audio/flac") { if (it == "audio/flac") "flac" else null })
        assertEquals("passwd", PickedDocuments.fileName("../../etc/passwd", null, none))
        assertEquals("File", PickedDocuments.fileName("..", null, none))
    }

    @Test
    fun aDownloadByItselfGoesByWhatItsAddressSays() {
        // Its length was not known when it was asked for, so the whole is 1.
        assertEquals(0.5, fetchShare(parts = 1, before = 0, bytes = 50, expected = 100, whole = 1), 0.0)
        assertEquals(0.25, fetchShare(parts = 1, before = 0, bytes = 50, expected = -1, whole = 200), 0.0)
        // One of several goes by what they all come to.
        assertEquals(0.75, fetchShare(parts = 2, before = 100, bytes = 50, expected = 100, whole = 200), 0.0)
    }
}
