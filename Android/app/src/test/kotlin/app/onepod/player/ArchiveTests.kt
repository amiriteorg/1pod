package app.onepod.player

import app.onepod.core.ArchiveItem
import app.onepod.core.ArchiveShelf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** ArchiveLibrary against canned replies of the Internet Archive. */
class ArchiveTests {
    private val main = TestMain()
    private val tide = ArchiveItem(id = "tide_librivox", title = "The Tide", creator = "Ada Reef")

    @Before
    fun setUp() {
        TestWeb.install()
        TestWeb.reset()
        FakePicture.install()
        TestWeb.canned["archive.org"] = { sent ->
            when {
                sent.path == "/advancedsearch.php" && sent.url.contains("zzz") -> json("""{"response":{"docs":[]}}""")
                sent.path == "/advancedsearch.php" -> json("""{"response":{"docs":[{"identifier":"tide_librivox","title":"The Tide","creator":"Ada Reef"}]}}""")
                sent.path == "/metadata/tide_librivox" -> json(
                    """{"files":[{"name":"tide_01_64kb.mp3","format":"64Kbps MP3","title":"One","length":"60","size":"10"},{"name":"own.jpg","format":"Item Image","size":"5"}]}""",
                )
                sent.path == "/services/img/tide_librivox" -> TestWeb.Canned(200, FakePicture.bytes("small"), "image/jpeg")
                else -> TestWeb.Canned(404)
            }
        }
    }

    @After
    fun tearDown() {
        main.close()
        TestWeb.reset()
    }

    private fun json(body: String) = TestWeb.Canned(200, body.toByteArray(), "application/json")

    @Test
    fun aShelfAndABookOnItAreRead() {
        val archive = ArchiveLibrary(main.scope)
        main.run { archive.load(ArchiveShelf.books) }
        main.until(what = "the shelf") { archive.loading.isEmpty() }
        assertEquals(listOf(tide), archive.lists[ArchiveShelf.books])
        assertTrue(TestWeb.sent.single().url.contains("librivoxaudio"))
        main.run { archive.load(ArchiveShelf.books) }
        assertEquals("read once", 1, TestWeb.sent.size)

        main.run { archive.open(tide, ArchiveShelf.books) }
        main.until(what = "the book") { archive.loading.isEmpty() }
        val held = archive.contents[tide.id]!!
        assertEquals(listOf("One"), held.files.map { it.title })
        assertEquals("https://archive.org/download/tide_librivox/own.jpg", held.picture)
        assertTrue(TestWeb.sent.all { it.host == "archive.org" && it.header("User-Agent") == "1Pod" })

        // One that is not there says so, and can be tried again.
        val gone = ArchiveItem(id = "gone", title = "Gone", creator = "")
        main.run { archive.open(gone, ArchiveShelf.books) }
        main.until(what = "the failure") { archive.loading.isEmpty() }
        assertTrue("gone" in archive.failed)
        assertNull(archive.contents["gone"])
    }

    @Test
    fun theSmallCoverStandsInForOneThatIsNotThere() {
        val archive = ArchiveLibrary(main.scope)
        main.run { archive.open(tide, ArchiveShelf.books) }
        main.until(what = "the book") { archive.loading.isEmpty() }
        assertNull(main.run { archive.cover(tide.id) })
        main.until(what = "the cover") { archive.cover(tide.id) != null }
        TestWeb.sent.clear()
        // The book's own picture answers 404 here.
        assertNotNull(Lookup.picture(FakePicture.bytes("small")))
        main.run { archive.picture(tide) }
        assertEquals(listOf("/download/tide_librivox/own.jpg", "/services/img/tide_librivox"), TestWeb.sent.map { it.path })
    }

    @Test
    fun aSearchStartsAfreshOnTheOtherShelf() {
        val archive = ArchiveLibrary(main.scope)
        main.run { archive.query = "tide" }
        main.until(what = "the results") { !archive.searching }
        assertEquals(listOf(tide), archive.results)
        main.run { archive.shelf = ArchiveShelf.music }
        assertEquals("", archive.query)
        assertTrue(archive.results.isEmpty())
        main.run { archive.query = "zzz" }
        main.until(what = "nothing") { !archive.searching }
        assertEquals("Nothing found.", archive.searchNote)
        assertTrue(TestWeb.sent.last().url.contains("netlabels"))
        TestWeb.canned["archive.org"] = { TestWeb.Canned(503) }
        main.run { archive.query = "tide" }
        main.until(what = "the failure") { !archive.searching }
        assertEquals("Could not reach the Internet Archive.", archive.searchNote)
    }
}
