package app.onepod.player

import app.onepod.core.ArchiveShelf
import app.onepod.core.ExtraApp
import app.onepod.core.Page
import app.onepod.core.RadioList
import app.onepod.core.ServerPlace
import app.onepod.core.ShelfPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which pages a fast wheel runs through, and which show the letter they are at. */
class PageTests {
    @Test
    fun aFastWheelRunsThroughListsAndNothingElse() {
        val lists = listOf(Page.Songs(0), Page.Home(0), Page.Settings(0), Page.Podcasts(0), Page.Server(ServerPlace.root, 0), Page.Cloud("", 0), Page.RadioList(RadioList.Popular, 0), Page.Archive(ArchiveShelf.books, 0), Page.BookServer(ShelfPlace.root, 0))
        for (page in lists) assertTrue(page.screen, page.isLongList)
        val others = listOf(
            Page.NowPlaying(seekMode = false), Page.Shelf(0), Page.Extra(ExtraApp.snake), Page.PodcastSearch(0), Page.ServerSearch(0), Page.Search(0),
            Page.RadioSearch(0), Page.ArchiveSearch(ArchiveShelf.music, 0), Page.ArtistInfo("a"), Page.About,
        )
        for (page in others) assertFalse(page.screen, page.isLongList)
    }

    @Test
    fun theLetterIsForPagesSortedByName() {
        val artists = ServerPlace(ServerPlace.Kind.artists, title = "Artists")
        val newest = ServerPlace(ServerPlace.Kind.albums, id = "newest", title = "Recently added")
        val sorted = listOf(Page.Songs(0), Page.Artists(0), Page.Albums(0), Page.Compilations(0), Page.Genres(0), Page.GenreSongs("Jazz", 0), Page.Folders(0), Page.Server(artists, 0))
        assertEquals(sorted, sorted.filter { it.isSortedByName })
        // An album's songs run by number, and a list of the newest by date.
        val others = listOf(Page.Folder("a", 0), Page.ArtistSongs("a", 0), Page.Server(newest, 0), Page.Podcasts(0), Page.Playlists(0), Page.Home(0))
        assertEquals(emptyList<Page>(), others.filter { it.isSortedByName })
    }
}
