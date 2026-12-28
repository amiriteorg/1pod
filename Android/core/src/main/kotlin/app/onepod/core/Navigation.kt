package app.onepod.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Navigation.swift. A Swift enum with associated
// values is a sealed interface here, its cases named in upper case as in Model.kt. Page is saved
// with the Swift case names as its serial names. The iPhone's iTunes library is the phone's own
// music library on Android: its page and its Import row are called "Phone music".

@Serializable
enum class Surface { library, player }

/** Small programs under Extras. Each one takes over the LCD and reads the wheel itself. */
@Serializable
enum class ExtraApp(val title: String) {
    camera("Camera"),
    photos("Photos"),
    clock("Clock"),
    snake("Snake"),
    brick("Brick"),
    quiz("Music Quiz"),
}

/** The parts of Settings that have a page of their own, so the first page stays short. */
@Serializable
enum class SettingsGroup(val title: String) { sound("Sound"), look("Look"), spoken("Podcasts & Books") }

@Serializable
sealed interface Page {
    /** The highlighted row. A page with no rows of its own answers 0. */
    val index: Int

    @Serializable @SerialName("home")
    data class Home(override val index: Int) : Page

    /** Music browsing hub: Album Shelf, Playlists, Artists, Songs, Folders, Search. */
    @Serializable @SerialName("music")
    data class Music(override val index: Int) : Page

    @Serializable @SerialName("shelf")
    data class Shelf(override val index: Int) : Page

    @Serializable @SerialName("album")
    data class Album(val key: AlbumKey, override val index: Int) : Page

    @Serializable @SerialName("songs")
    data class Songs(override val index: Int) : Page

    @Serializable @SerialName("artists")
    data class Artists(override val index: Int) : Page

    @Serializable @SerialName("artist")
    data class Artist(val name: String, override val index: Int) : Page

    @Serializable @SerialName("artistSongs")
    data class ArtistSongs(val name: String, override val index: Int) : Page

    @Serializable @SerialName("folders")
    data class Folders(override val index: Int) : Page

    @Serializable @SerialName("folder")
    data class Folder(val name: String, override val index: Int) : Page

    /** Every album, A to Z, and the albums marked as compilations. */
    @Serializable @SerialName("albums")
    data class Albums(override val index: Int) : Page

    @Serializable @SerialName("compilations")
    data class Compilations(override val index: Int) : Page

    /** Every genre, A to Z; a genre's albums; and all its songs. */
    @Serializable @SerialName("genres")
    data class Genres(override val index: Int) : Page

    @Serializable @SerialName("genre")
    data class Genre(val name: String, override val index: Int) : Page

    @Serializable @SerialName("genreSongs")
    data class GenreSongs(val name: String, override val index: Int) : Page

    /** Audiobooks hub and individual book screen (chapters / parts / resume). The app supplies the rows. */
    @Serializable @SerialName("audiobooks")
    data class Audiobooks(override val index: Int) : Page

    @Serializable @SerialName("audiobook")
    data class Audiobook(val key: BookKey, override val index: Int) : Page

    @Serializable @SerialName("settings")
    data class Settings(override val index: Int) : Page

    @Serializable @SerialName("importMusic")
    data class ImportMusic(override val index: Int) : Page

    @Serializable @SerialName("extras")
    data class Extras(override val index: Int) : Page

    @Serializable @SerialName("extra")
    data class Extra(val app: ExtraApp) : Page {
        override val index: Int get() = 0
    }

    /** Podcast pages. Their rows come from the app's podcast store, not from the track list. */
    @Serializable @SerialName("podcasts")
    data class Podcasts(override val index: Int) : Page

    @Serializable @SerialName("podcastSearch")
    data class PodcastSearch(override val index: Int) : Page

    @Serializable @SerialName("podcastShow")
    data class PodcastShow(val show: PodcastRef, override val index: Int) : Page

    /**
     * The newest episodes of every show in one list. What can be done with a show, and with an
     * episode that is not on the phone: held center on it.
     */
    @Serializable @SerialName("latestEpisodes")
    data class LatestEpisodes(override val index: Int) : Page

    @Serializable @SerialName("podcastMenu")
    data class PodcastMenu(val show: PodcastRef, override val index: Int) : Page

    @Serializable @SerialName("episodeMenu")
    data class EpisodeMenu(val show: PodcastRef, val episode: String, override val index: Int) : Page

    /** Library pages filled by the app: a search over the song index, and the smart playlists. */
    @Serializable @SerialName("search")
    data class Search(override val index: Int) : Page

    @Serializable @SerialName("playlists")
    data class Playlists(override val index: Int) : Page

    @Serializable @SerialName("playlist")
    data class Playlist(val kind: SmartPlaylist, override val index: Int) : Page

    /**
     * Genre Mixes and Mood Mixes, which list the mixes 1Pod draws each day, and one mix's songs.
     * The app supplies the rows.
     */
    @Serializable @SerialName("genreMixes")
    data class GenreMixes(override val index: Int) : Page

    @Serializable @SerialName("moodMixes")
    data class MoodMixes(override val index: Int) : Page

    @Serializable @SerialName("mix")
    data class Mix(val mix: DailyMix, override val index: Int) : Page

    @Serializable @SerialName("artistInfo")
    data class ArtistInfo(val name: String) : Page {
        override val index: Int get() = 0
    }

    @Serializable @SerialName("about")
    data object About : Page {
        override val index: Int get() = 0
    }

    /** The app icons to choose from. The app supplies the rows. */
    @Serializable @SerialName("icons")
    data class Icons(override val index: Int) : Page

    /** Settings › Sound, Look, and Podcasts & Books. */
    @Serializable @SerialName("settingsGroup")
    data class SettingsGroup(val group: app.onepod.core.SettingsGroup, override val index: Int) : Page

    /** Settings › Sound › EQ: the sound settings to choose from. */
    @Serializable @SerialName("equalizer")
    data class Equalizer(override val index: Int) : Page

    /** Settings › Accounts: every place the listener can sign in to. The app supplies the rows. */
    @Serializable @SerialName("accounts")
    data class Accounts(override val index: Int) : Page

    /** Settings › Storage: what takes up the phone, and one part of it. The app supplies the rows. */
    @Serializable @SerialName("storage")
    data class Storage(override val index: Int) : Page

    @Serializable @SerialName("storagePart")
    data class StoragePart(val part: app.onepod.core.StoragePart, override val index: Int) : Page

    /** Settings › Advanced: what few listeners need, each off until turned on. The app supplies the rows. */
    @Serializable @SerialName("advanced")
    data class Advanced(override val index: Int) : Page

    /** Settings › Advanced › Apple Watch: what is on the watch, each to take off. The app supplies the rows. */
    @Serializable @SerialName("watch")
    data class Watch(override val index: Int) : Page

    /** Internet radio: the stations kept, a list of them, the genres, and a search. The app supplies the rows. */
    @Serializable @SerialName("radio")
    data class Radio(override val index: Int) : Page

    @Serializable @SerialName("radioGenres")
    data class RadioGenres(override val index: Int) : Page

    @Serializable @SerialName("radioList")
    data class RadioList(val list: app.onepod.core.RadioList, override val index: Int) : Page

    @Serializable @SerialName("radioSearch")
    data class RadioSearch(override val index: Int) : Page

    /**
     * LibriVox and the Internet Archive's free music: a shelf, a search of it, and one book or
     * recording on it. The app supplies the rows.
     */
    @Serializable @SerialName("archive")
    data class Archive(val shelf: ArchiveShelf, override val index: Int) : Page

    @Serializable @SerialName("archiveSearch")
    data class ArchiveSearch(val shelf: ArchiveShelf, override val index: Int) : Page

    @Serializable @SerialName("archiveItem")
    data class ArchiveItem(val shelf: ArchiveShelf, val item: app.onepod.core.ArchiveItem, override val index: Int) : Page

    /** A place on the listener's own Audiobookshelf. The app supplies the rows. */
    @Serializable @SerialName("bookServer")
    data class BookServer(val place: ShelfPlace, override val index: Int) : Page

    /** A folder on the listener's Nextcloud. The empty path is the top of their files. */
    @Serializable @SerialName("cloud")
    data class Cloud(val path: String, override val index: Int) : Page

    /** A place on the listener's own music server. The app supplies the rows. */
    @Serializable @SerialName("server")
    data class Server(val place: ServerPlace, override val index: Int) : Page

    @Serializable @SerialName("serverSearch")
    data class ServerSearch(override val index: Int) : Page

    /**
     * The phone's own music library (Android's media store), played where it lies. On the iPhone
     * this is the iTunes library. The app supplies the rows: connect, refresh, its songs, books and
     * playlists.
     */
    @Serializable @SerialName("mediaLibrary")
    data class MediaLibrary(override val index: Int) : Page

    /** A playlist in the phone's own music library. The app supplies the rows. */
    @Serializable @SerialName("mediaPlaylist")
    data class MediaPlaylist(val ref: MediaLibraryPlaylistRef, override val index: Int) : Page

    @Serializable @SerialName("nowPlaying")
    data class NowPlaying(val seekMode: Boolean) : Page {
        override val index: Int get() = 0
    }

    /** What can be done with a song or an album: held center on it. The app supplies the rows. */
    @Serializable @SerialName("songMenu")
    data class SongMenu(val id: TrackID, override val index: Int) : Page

    @Serializable @SerialName("albumMenu")
    data class AlbumMenu(val key: AlbumKey, override val index: Int) : Page

    /**
     * On-The-Go, a playlist the listener made, the list of playlists to add songs to, and the
     * question before songs are taken off the phone. The app supplies the rows.
     */
    @Serializable @SerialName("onTheGo")
    data class OnTheGo(override val index: Int) : Page

    @Serializable @SerialName("userPlaylist")
    data class UserPlaylist(val id: String, override val index: Int) : Page

    @Serializable @SerialName("addToPlaylist")
    data class AddToPlaylist(override val index: Int) : Page

    @Serializable @SerialName("confirmDelete")
    data class ConfirmDelete(override val index: Int) : Page

    fun replacingIndex(index: Int): Page = when (this) {
        is Home -> Home(index)
        is Music -> Music(index)
        is Shelf -> Shelf(index)
        is Album -> Album(key, index)
        is Songs -> Songs(index)
        is Artists -> Artists(index)
        is Artist -> Artist(name, index)
        is ArtistSongs -> ArtistSongs(name, index)
        is Folders -> Folders(index)
        is Folder -> Folder(name, index)
        is Albums -> Albums(index)
        is Compilations -> Compilations(index)
        is Genres -> Genres(index)
        is Genre -> Genre(name, index)
        is GenreSongs -> GenreSongs(name, index)
        is Audiobooks -> Audiobooks(index)
        is Audiobook -> Audiobook(key, index)
        is Settings -> Settings(index)
        is ImportMusic -> ImportMusic(index)
        is Extras -> Extras(index)
        is Extra -> Extra(app)
        is Podcasts -> Podcasts(index)
        is PodcastSearch -> PodcastSearch(index)
        is ServerSearch -> ServerSearch(index)
        is PodcastShow -> PodcastShow(show, index)
        is Search -> Search(index)
        is Playlists -> Playlists(index)
        is Playlist -> Playlist(kind, index)
        is GenreMixes -> GenreMixes(index)
        is MoodMixes -> MoodMixes(index)
        is Mix -> Mix(mix, index)
        is ArtistInfo -> ArtistInfo(name)
        About -> About
        is Icons -> Icons(index)
        is Equalizer -> Equalizer(index)
        is SettingsGroup -> SettingsGroup(group, index)
        is Accounts -> Accounts(index)
        is Storage -> Storage(index)
        is StoragePart -> StoragePart(part, index)
        is Advanced -> Advanced(index)
        is Watch -> Watch(index)
        is LatestEpisodes -> LatestEpisodes(index)
        is PodcastMenu -> PodcastMenu(show, index)
        is EpisodeMenu -> EpisodeMenu(show, episode, index)
        is Radio -> Radio(index)
        is RadioGenres -> RadioGenres(index)
        is RadioList -> RadioList(list, index)
        is RadioSearch -> RadioSearch(index)
        is Archive -> Archive(shelf, index)
        is ArchiveSearch -> ArchiveSearch(shelf, index)
        is ArchiveItem -> ArchiveItem(shelf, item, index)
        is BookServer -> BookServer(place, index)
        is Cloud -> Cloud(path, index)
        is Server -> Server(place, index)
        is MediaLibrary -> MediaLibrary(index)
        is MediaPlaylist -> MediaPlaylist(ref, index)
        is NowPlaying -> NowPlaying(seekMode)
        is SongMenu -> SongMenu(id, index)
        is AlbumMenu -> AlbumMenu(key, index)
        is OnTheGo -> OnTheGo(index)
        is UserPlaylist -> UserPlaylist(id, index)
        is AddToPlaylist -> AddToPlaylist(index)
        is ConfirmDelete -> ConfirmDelete(index)
    }

    val title: String
        get() = when (this) {
            is Home -> "1Pod"
            is Music -> "Music"
            is Shelf -> "Album Shelf"
            is Album -> key.title
            is Songs -> "Songs"
            is Artists -> "Artists"
            is Artist -> name
            is ArtistSongs -> name
            is Folders -> "Folders"
            is Folder -> name
            is Albums -> "Albums"
            is Compilations -> "Compilations"
            is Genres -> "Genres"
            is Genre -> name
            is GenreSongs -> name
            is Audiobooks -> "Audiobooks"
            is Audiobook -> key.title
            is Settings -> "Settings"
            is ImportMusic -> "Import"
            is Extras -> "Extras"
            is Extra -> app.title
            is Podcasts -> "Podcasts"
            is PodcastSearch, is ServerSearch, is RadioSearch, is ArchiveSearch -> "Search"
            is LatestEpisodes -> "Latest Episodes"
            is PodcastMenu -> show.title
            is EpisodeMenu -> "Episode"
            is Radio -> "Radio"
            is RadioGenres -> "Genres"
            is RadioList -> list.title
            is Archive -> shelf.title
            is ArchiveItem -> item.title
            is BookServer -> place.title
            is PodcastShow -> show.title
            is Search -> "Search"
            is Playlists -> "Playlists"
            is Playlist -> kind.title
            is GenreMixes -> "Genre Mixes"
            is MoodMixes -> "Mood Mixes"
            is Mix -> mix.title
            is ArtistInfo -> name
            About -> "About"
            is Icons -> "App icon"
            is Equalizer -> "EQ"
            is SettingsGroup -> group.title
            is Accounts -> "Accounts"
            is Storage -> "Storage"
            is StoragePart -> part.title
            is Advanced -> "Advanced"
            is Watch -> "Apple Watch"
            is Cloud -> if (path.isEmpty()) "Nextcloud" else lastPathComponent(path)
            is Server -> place.title
            is MediaLibrary -> "Phone music"
            is MediaPlaylist -> ref.title
            is NowPlaying -> if (seekMode) "Seek" else "Now Playing"
            is SongMenu -> "Song"
            is AlbumMenu -> key.title
            is OnTheGo -> "On-The-Go"
            is UserPlaylist -> "Playlist"
            is AddToPlaylist -> "Add to Playlist"
            is ConfirmDelete -> "Delete"
        }
}

/**
 * Foundation's `NSString.lastPathComponent`: the part after the last slash, trailing slashes
 * ignored. A path of slashes only is "/".
 */
private fun lastPathComponent(path: String): String {
    if (path.isEmpty()) return ""
    val trimmed = path.trimEnd('/')
    if (trimmed.isEmpty()) return "/"
    return trimmed.substringAfterLast('/')
}

data class NavigationState(
    val surface: Surface,
    val page: Page,
    val backStack: List<Page> = emptyList(),
    val collection: CollectionKind,
    val selectedTrackID: TrackID?,
    val settings: PlayerSettings = PlayerSettings(),
) {
    companion object {
        /**
         * Where the app starts: what was playing, or else the first song. An episode or a part of a
         * book is no song, and is shown only when it is what was playing.
         */
        fun launch(
            demo: List<Track>,
            owned: List<Track>,
            savedCollection: CollectionKind?,
            checkpoint: PlaybackCheckpoint?,
            settings: PlayerSettings,
            isEpisode: (Track) -> Boolean = { false },
        ): NavigationState {
            val collection = savedCollection ?: (if (owned.isEmpty()) CollectionKind.demo else CollectionKind.owned)
            val tracks = if (collection == CollectionKind.owned) owned else demo
            val selected = checkpoint?.let { saved ->
                if (collection == saved.collection) tracks.firstOrNull { it.id == saved.trackID }?.id else null
            } ?: tracks.firstOrNull { !it.isAudiobook && !isEpisode(it) }?.id
            val page: Page = if (selected == null) Page.Home(index = 0) else Page.NowPlaying(seekMode = false)
            return NavigationState(
                surface = Surface.player,
                page = page,
                collection = collection,
                selectedTrackID = selected,
                settings = settings,
            )
        }
    }
}

enum class HapticCue { selection, centerPress }

data class FeedbackEvent(val haptic: HapticCue?, val click: Boolean) {
    companion object {
        val silent = FeedbackEvent(haptic = null, click = false)
    }
}

sealed interface TransportRequest {
    data object Toggle : TransportRequest
    data class Play(val id: TrackID) : TransportRequest
    data class Skip(val delta: Int) : TransportRequest
    /** Seconds, forward or back. */
    data class Seek(val by: Double) : TransportRequest
    /** Every song of the collection, in any order. */
    data object ShuffleAll : TransportRequest
}

/** What Import puts up. `link` is the sheet for typing a web address. */
enum class ImportPresentation { files, folder, link }

data class NavEffect(
    val feedback: FeedbackEvent,
    val transport: TransportRequest?,
    val present: ImportPresentation?,
) {
    companion object {
        val none = NavEffect(feedback = FeedbackEvent.silent, transport = null, present = null)
    }
}

sealed interface NavCommand {
    data object ShowLibrary : NavCommand
    data object ShowPlayer : NavCommand
    data object Menu : NavCommand
    data object Select : NavCommand
    data class Wheel(val steps: Int) : NavCommand
    data object PlayPause : NavCommand
    data object Previous : NavCommand
    data object Next : NavCommand
    data object OpenImport : NavCommand
    data object OpenMediaLibrary : NavCommand
    data object OpenSettings : NavCommand
    data class OpenAlbum(val key: AlbumKey) : NavCommand
    data class Play(val id: TrackID) : NavCommand
    /**
     * An import added `added` songs. `loaded` is the track the player has loaded, playing or
     * paused, if any: Now Playing stays on it.
     */
    data class ImportFinished(val added: Int, val loaded: TrackID?) : NavCommand
    data object ToggleCollection : NavCommand
    /** The center held down: what can be done with the song or album under the highlight. */
    data object Hold : NavCommand
}

sealed interface MenuAction {
    data object OpenNowPlaying : MenuAction
    data object OpenMusic : MenuAction
    data object OpenAudiobooks : MenuAction
    data object OpenShelf : MenuAction
    data object OpenArtists : MenuAction
    data class OpenArtistSongs(val name: String) : MenuAction
    data object OpenSongs : MenuAction
    data object OpenFolders : MenuAction
    data object OpenAlbums : MenuAction
    data object OpenCompilations : MenuAction
    data object OpenGenres : MenuAction
    data class OpenGenre(val name: String) : MenuAction
    data class OpenGenreSongs(val name: String) : MenuAction
    data object OpenImport : MenuAction
    data object OpenPodcasts : MenuAction
    data object OpenSearch : MenuAction
    data object OpenPlaylists : MenuAction
    data class OpenArtistInfo(val name: String) : MenuAction
    data object CycleMaterial : MenuAction
    data object CycleDim : MenuAction
    data object TogglePosition : MenuAction
    data object OpenAbout : MenuAction
    data object OpenServer : MenuAction
    data object OpenMediaLibrary : MenuAction
    data object OpenIcons : MenuAction
    data object OpenEqualizer : MenuAction
    data class SetEqualizer(val preset: EqualizerPreset) : MenuAction
    data object ToggleSoundCheck : MenuAction
    data class OpenSettingsGroup(val group: SettingsGroup) : MenuAction
    data object OpenAccounts : MenuAction
    data object OpenStorage : MenuAction
    data object OpenAdvanced : MenuAction
    data object OpenRadio : MenuAction
    data class OpenArchive(val shelf: ArchiveShelf) : MenuAction
    data object AddLink : MenuAction
    data object CyclePodcastSpeed : MenuAction
    data object CycleAudiobookSpeed : MenuAction
    data object CycleAutoDownload : MenuAction
    data object ToggleRemoveHeard : MenuAction
    data object ToggleSmartRewind : MenuAction
    data object CycleHapticStrength : MenuAction
    data object OpenExtras : MenuAction
    data class OpenExtra(val app: ExtraApp) : MenuAction
    data object OpenSettings : MenuAction
    data class Play(val id: TrackID) : MenuAction
    data class OpenAlbum(val key: AlbumKey) : MenuAction
    data class OpenArtist(val name: String) : MenuAction
    data class OpenFolder(val name: String) : MenuAction
    data object AddFiles : MenuAction
    data object AddFolder : MenuAction
    data object ToggleCollection : MenuAction
    data object CycleShell : MenuAction
    data object CycleWheel : MenuAction
    data object CycleLCD : MenuAction
    data object ToggleHaptics : MenuAction
    data object ToggleClicks : MenuAction
    data object CycleShuffle : MenuAction
    data object CycleRepeat : MenuAction
    data object ShuffleSongs : MenuAction
}

data class MenuRow(val title: String, val hint: String, val action: MenuAction)

data class NavStep(val state: NavigationState, val effect: NavEffect)

fun menuRows(page: Page, tracks: List<Track>, collection: CollectionKind, settings: PlayerSettings): List<MenuRow> =
    when (page) {
        is Page.Home -> listOf(
            MenuRow("Now Playing", "›", MenuAction.OpenNowPlaying),
            MenuRow("Music", "›", MenuAction.OpenMusic),
            MenuRow("Audiobooks", "›", MenuAction.OpenAudiobooks),
            MenuRow("Podcasts", "›", MenuAction.OpenPodcasts),
            MenuRow("Radio", "›", MenuAction.OpenRadio),
        ) + (if (settings.server) listOf(MenuRow("Music server", "›", MenuAction.OpenServer)) else emptyList()) + listOf(
            MenuRow("Import", "›", MenuAction.OpenImport),
            MenuRow("Extras", "›", MenuAction.OpenExtras),
            MenuRow("Settings", "›", MenuAction.OpenSettings),
        )
        is Page.Music -> {
            val browse = LibraryIndex.of(tracks)
            listOf(
                MenuRow("Album Shelf", "›", MenuAction.OpenShelf),
                MenuRow("Playlists", "›", MenuAction.OpenPlaylists),
                MenuRow("Artists", "›", MenuAction.OpenArtists),
                MenuRow("Albums", "›", MenuAction.OpenAlbums),
            ) + (if (browse.compilations.isEmpty()) emptyList() else listOf(MenuRow("Compilations", "›", MenuAction.OpenCompilations))) + listOf(
                MenuRow("Songs", "›", MenuAction.OpenSongs),
            ) + (if (browse.genres.isEmpty()) emptyList() else listOf(MenuRow("Genres", "›", MenuAction.OpenGenres))) + listOf(
                MenuRow("Folders", "›", MenuAction.OpenFolders),
                MenuRow("Search", "›", MenuAction.OpenSearch),
                MenuRow("Shuffle Songs", "", MenuAction.ShuffleSongs),
            )
        }
        is Page.Songs ->
            LibraryIndex.of(tracks).songs.map { MenuRow(it.title, it.format.label, MenuAction.Play(it.id)) }
        is Page.Albums ->
            LibraryIndex.of(tracks).albums.map { MenuRow(it.title, it.artist, MenuAction.OpenAlbum(it.key)) }
        is Page.Compilations ->
            LibraryIndex.of(tracks).compilations.map { MenuRow(it.title, "›", MenuAction.OpenAlbum(it.key)) }
        is Page.Genres ->
            LibraryIndex.of(tracks).genres.map { MenuRow(it, "›", MenuAction.OpenGenre(it)) }
        is Page.Genre -> {
            val index = LibraryIndex.of(tracks)
            val albums = index.albumsInGenre(page.name)
            listOf(MenuRow("All songs", "${index.songsInGenre(page.name).size}", MenuAction.OpenGenreSongs(page.name))) +
                albums.map { MenuRow(it.title, it.artist, MenuAction.OpenAlbum(it.key)) }
        }
        is Page.GenreSongs ->
            LibraryIndex.of(tracks).songsInGenre(page.name).map { MenuRow(it.title, it.format.label, MenuAction.Play(it.id)) }
        is Page.Album -> {
            val songs = groupAlbums(tracks).firstOrNull { it.key == page.key }?.tracks ?: emptyList()
            songs.map { MenuRow(it.title, it.format.label, MenuAction.Play(it.id)) }
        }
        is Page.Artists ->
            LibraryIndex.of(tracks).artists.map { MenuRow(it, "›", MenuAction.OpenArtist(it)) }
        is Page.Artist -> {
            val name = page.name
            val songs = tracks.filter { sameText(it.artist, name) }
            val albums = groupAlbums(songs)
            if (albums.size > 1) {
                albums.map { MenuRow(it.title, "›", MenuAction.OpenAlbum(it.key)) } + listOf(
                    MenuRow("All songs", "${songs.size}", MenuAction.OpenArtistSongs(name)),
                    MenuRow("About this artist", "›", MenuAction.OpenArtistInfo(name)),
                )
            } else {
                songs.map { MenuRow(it.title, it.format.label, MenuAction.Play(it.id)) } +
                    listOf(MenuRow("About this artist", "›", MenuAction.OpenArtistInfo(name)))
            }
        }
        is Page.ArtistSongs ->
            tracks.filter { sameText(it.artist, page.name) }.map { MenuRow(it.title, it.format.label, MenuAction.Play(it.id)) }
        is Page.Folders ->
            LibraryIndex.of(tracks).folders.map { MenuRow(it, "›", MenuAction.OpenFolder(it)) }
        is Page.Folder ->
            LibraryIndex.of(tracks).songsInFolder(page.name).map { MenuRow(it.title, it.format.label, MenuAction.Play(it.id)) }
        is Page.Settings -> listOf(
            MenuRow("Shuffle", settings.shuffle.title, MenuAction.CycleShuffle),
            MenuRow("Repeat", settings.repeatMode.title, MenuAction.CycleRepeat),
            MenuRow("Sound", "›", MenuAction.OpenSettingsGroup(SettingsGroup.sound)),
            MenuRow("Look", "›", MenuAction.OpenSettingsGroup(SettingsGroup.look)),
            MenuRow("Podcasts & Books", "›", MenuAction.OpenSettingsGroup(SettingsGroup.spoken)),
            MenuRow("Accounts", "›", MenuAction.OpenAccounts),
            MenuRow("Storage", "›", MenuAction.OpenStorage),
            MenuRow("Advanced", "›", MenuAction.OpenAdvanced),
            MenuRow("About", "›", MenuAction.OpenAbout),
        )
        is Page.SettingsGroup -> when (page.group) {
            SettingsGroup.sound -> listOf(
                MenuRow("EQ", settings.equalizer.title, MenuAction.OpenEqualizer),
                MenuRow("Sound Check", if (settings.soundCheck) "On" else "Off", MenuAction.ToggleSoundCheck),
                MenuRow("Click sound", if (settings.clicks) "On" else "Off", MenuAction.ToggleClicks),
                MenuRow("Haptics", if (settings.haptics) "On" else "Off", MenuAction.ToggleHaptics),
                MenuRow("Haptic strength", settings.hapticStrength.title, MenuAction.CycleHapticStrength),
            )
            SettingsGroup.look -> listOf(
                MenuRow("Shell", settings.shell.title(settings.material), MenuAction.CycleShell),
                MenuRow("Shell material", settings.material.title, MenuAction.CycleMaterial),
                MenuRow("LCD accent", settings.lcd.title, MenuAction.CycleLCD),
                MenuRow("Wheel tint", settings.wheel.title, MenuAction.CycleWheel),
                MenuRow("Night dim", settings.dim.title, MenuAction.CycleDim),
                MenuRow("Position", if (settings.lowered) "Lower" else "Centered", MenuAction.TogglePosition),
                MenuRow("App icon", "›", MenuAction.OpenIcons),
            )
            SettingsGroup.spoken -> listOf(
                MenuRow("Podcast speed", settings.podcastSpeed.title, MenuAction.CyclePodcastSpeed),
                MenuRow("Audiobook speed", settings.audiobookSpeed.title, MenuAction.CycleAudiobookSpeed),
                MenuRow("Smart rewind", if (settings.smartRewind) "On" else "Off", MenuAction.ToggleSmartRewind),
                MenuRow("Auto-download", settings.autoDownload.title, MenuAction.CycleAutoDownload),
                MenuRow("Remove when heard", if (settings.removeHeard) "On" else "Off", MenuAction.ToggleRemoveHeard),
            )
        }
        is Page.Equalizer -> EqualizerPreset.entries.map { MenuRow(it.title, if (it == settings.equalizer) "✓" else "", MenuAction.SetEqualizer(it)) }
        is Page.ImportMusic -> {
            val toggle = if (collection == CollectionKind.owned) "Open demo collection" else "Open my collection"
            // The iPhone says "Cloud" here when Apple Music is let in. Android has no such opt-in.
            val mediaHint = if (settings.mediaLibrary) "On" else "›"
            listOf(
                MenuRow("Add audio files", "›", MenuAction.AddFiles),
                MenuRow("Add folder", "›", MenuAction.AddFolder),
                MenuRow("Add from a link", "›", MenuAction.AddLink),
                MenuRow("Free audiobooks", "›", MenuAction.OpenArchive(ArchiveShelf.books)),
                MenuRow("Live & free music", "›", MenuAction.OpenArchive(ArchiveShelf.music)),
                MenuRow("Phone music", mediaHint, MenuAction.OpenMediaLibrary),
                MenuRow("Accounts", "›", MenuAction.OpenAccounts),
                MenuRow(toggle, "›", MenuAction.ToggleCollection),
            )
        }
        is Page.Extras ->
            ExtraApp.entries.map { MenuRow(it.title, "›", MenuAction.OpenExtra(it)) }
        is Page.SongMenu, is Page.AlbumMenu, is Page.OnTheGo, is Page.UserPlaylist, is Page.AddToPlaylist, is Page.ConfirmDelete ->
            emptyList()
        is Page.Shelf, is Page.NowPlaying, is Page.Extra, is Page.Audiobooks, is Page.Audiobook, is Page.Podcasts,
        is Page.PodcastSearch, is Page.PodcastShow, is Page.Search, is Page.Playlists, is Page.Playlist, is Page.ArtistInfo,
        Page.About, is Page.Cloud, is Page.Server, is Page.ServerSearch, is Page.Icons, is Page.Advanced, is Page.Watch, is Page.MediaLibrary, is Page.MediaPlaylist ->
            emptyList()
        is Page.GenreMixes, is Page.MoodMixes, is Page.Mix, is Page.LatestEpisodes, is Page.PodcastMenu, is Page.EpisodeMenu ->
            emptyList()
        is Page.Accounts, is Page.Storage, is Page.StoragePart, is Page.Radio, is Page.RadioGenres, is Page.RadioList,
        is Page.RadioSearch, is Page.Archive, is Page.ArchiveSearch, is Page.ArchiveItem, is Page.BookServer ->
            emptyList()
    }

fun reduce(state: NavigationState, command: NavCommand, tracks: List<Track>): NavStep {
    var state = state
    return when (command) {
        NavCommand.ShowLibrary -> {
            state = state.copy(surface = Surface.library)
            NavStep(state, NavEffect.none)
        }
        NavCommand.ShowPlayer -> {
            state = state.copy(surface = Surface.player)
            NavStep(state, NavEffect.none)
        }
        NavCommand.Menu -> menuBack(state, tracks)
        NavCommand.Select -> select(state, tracks)
        is NavCommand.Wheel -> wheel(state, command.steps, tracks)
        NavCommand.PlayPause ->
            NavStep(state, NavEffect(cue(HapticCue.selection, state.settings), TransportRequest.Toggle, null))
        NavCommand.Previous -> side(state, -1, tracks)
        NavCommand.Next -> side(state, 1, tracks)
        NavCommand.OpenImport -> {
            state = push(state, Page.ImportMusic(index = 0))
            state = state.copy(surface = Surface.player)
            NavStep(state, NavEffect.none)
        }
        NavCommand.OpenMediaLibrary -> {
            state = push(state, Page.MediaLibrary(index = 0))
            state = state.copy(surface = Surface.player)
            NavStep(state, NavEffect.none)
        }
        NavCommand.OpenSettings -> {
            state = state.copy(surface = Surface.player)
            if (state.page is Page.Settings) {
                NavStep(state, NavEffect.none)
            } else {
                state = push(state, Page.Settings(index = 0))
                NavStep(state, NavEffect.none)
            }
        }
        is NavCommand.OpenAlbum -> {
            state = push(state, Page.Album(command.key, index = 0))
            state = state.copy(surface = Surface.player)
            NavStep(state, NavEffect.none)
        }
        is NavCommand.Play -> {
            val id = command.id
            // A track that is not in the list cannot be played. Selecting it would leave
            // Now Playing pointing at nothing.
            if (tracks.none { it.id == id }) {
                NavStep(state, NavEffect.none)
            } else {
                state = state.copy(selectedTrackID = id, surface = Surface.player)
                if (state.page is Page.NowPlaying) {
                    NavStep(state, NavEffect(cue(HapticCue.centerPress, state.settings), TransportRequest.Play(id), null))
                } else {
                    perform(state, MenuAction.Play(id), tracks, cue(HapticCue.centerPress, state.settings))
                }
            }
        }
        NavCommand.Hold -> hold(state, tracks)
        NavCommand.ToggleCollection -> {
            state = state.copy(
                collection = if (state.collection == CollectionKind.owned) CollectionKind.demo else CollectionKind.owned,
                selectedTrackID = null,
            )
            if (state.surface == Surface.player) {
                state = state.copy(page = Page.Home(index = 0), backStack = emptyList())
            }
            NavStep(state, NavEffect(cue(HapticCue.centerPress, state.settings), null, null))
        }
        is NavCommand.ImportFinished -> {
            if (command.added > 0) {
                state = state.copy(collection = CollectionKind.owned)
                val music = menuRows(Page.Music(index = 0), tracks, CollectionKind.owned, state.settings)
                val songsRow = music.indexOfFirst { it.action == MenuAction.OpenSongs }.takeIf { it >= 0 } ?: 0
                state = state.copy(
                    backStack = listOf(Page.Home(index = 1), Page.Music(index = songsRow)),
                    page = Page.Songs(index = 0),
                    surface = Surface.player,
                    // What is loaded stays on Now Playing, so Play goes on with it. With nothing
                    // loaded, the first song is the one Play starts.
                    selectedTrackID = command.loaded ?: tracks.firstOrNull()?.id,
                )
            }
            NavStep(state, NavEffect.none)
        }
    }
}

/**
 * The center held on a song, an album, or Now Playing opens what can be done with it. Held
 * anywhere else it does nothing.
 */
private fun hold(state: NavigationState, tracks: List<Track>): NavStep {
    val feedback = cue(HapticCue.centerPress, state.settings)
    val page = state.page
    val opened: Page? = when (page) {
        is Page.NowPlaying -> state.selectedTrackID?.let { Page.SongMenu(it, index = 0) }
        is Page.Shelf -> {
            val albums = groupAlbums(tracks)
            if (page.index in albums.indices) Page.AlbumMenu(albums[page.index].key, index = 0) else null
        }
        else -> {
            val rows = menuRows(page, tracks, state.collection, state.settings)
            if (page.index !in rows.indices) {
                null
            } else {
                when (val action = rows[page.index].action) {
                    is MenuAction.Play -> Page.SongMenu(action.id, index = 0)
                    is MenuAction.OpenAlbum -> Page.AlbumMenu(action.key, index = 0)
                    else -> null
                }
            }
        }
    }
    if (opened == null || state.collection != CollectionKind.owned) return NavStep(state, NavEffect.none)
    return NavStep(push(state, opened), NavEffect(feedback, null, null))
}

private fun cue(kind: HapticCue, settings: PlayerSettings): FeedbackEvent =
    FeedbackEvent(haptic = if (settings.haptics) kind else null, click = settings.clicks)

/** Whether two pages are the same screen, whatever row is highlighted on each. */
private fun sameScreen(a: Page, b: Page): Boolean {
    if (a is Page.NowPlaying && b is Page.NowPlaying) return true
    return a.replacingIndex(0) == b.replacingIndex(0)
}

/**
 * Goes to a page, remembering the way back. A screen is only ever in the trail once: opening the
 * one that is already up changes nothing, and opening one further back returns to it. Otherwise
 * shortcuts that jump straight to a page could stack the same screens on each other without end,
 * and MENU would have to be pressed through all of them. Returns the new state.
 */
private fun push(state: NavigationState, page: Page): NavigationState {
    if (sameScreen(state.page, page)) {
        return if (page is Page.NowPlaying) state.copy(page = page) else state
    }
    val earlier = state.backStack.indexOfFirst { sameScreen(it, page) }
    if (earlier >= 0) {
        return state.copy(backStack = state.backStack.subList(0, earlier).toList(), page = page)
    }
    return state.copy(backStack = state.backStack + state.page, page = page)
}

private fun menuBack(state: NavigationState, @Suppress("UNUSED_PARAMETER") tracks: List<Track>): NavStep {
    val feedback = cue(HapticCue.selection, state.settings)
    if (state.backStack.isNotEmpty()) {
        val previous = state.backStack.last()
        return NavStep(
            state.copy(backStack = state.backStack.dropLast(1), page = previous),
            NavEffect(feedback, null, null),
        )
    }
    if (state.page is Page.Home && state.selectedTrackID != null) {
        return NavStep(state.copy(page = Page.NowPlaying(seekMode = false)), NavEffect(feedback, null, null))
    }
    return NavStep(state.copy(page = Page.Home(index = 0)), NavEffect(feedback, null, null))
}

/** Whether a page has nothing to show when there are no songs. */
private fun saysEmpty(state: NavigationState): Boolean = when (val page = state.page) {
    is Page.Songs, is Page.Artists, is Page.Albums, is Page.Folders, is Page.Genres -> true
    is Page.NowPlaying -> state.selectedTrackID == null
    is Page.Music ->
        menuRows(page, emptyList(), state.collection, state.settings).getOrNull(page.index)?.action == MenuAction.ShuffleSongs
    else -> false
}

private fun select(state: NavigationState, tracks: List<Track>): NavStep {
    val feedback = cue(HapticCue.centerPress, state.settings)
    // A page that says the collection is empty leads on to filling it.
    if (tracks.isEmpty() && saysEmpty(state)) {
        return NavStep(push(state, Page.ImportMusic(index = 0)), NavEffect(feedback, null, null))
    }
    return when (val page = state.page) {
        is Page.NowPlaying ->
            NavStep(state.copy(page = Page.NowPlaying(seekMode = !page.seekMode)), NavEffect(feedback, null, null))
        is Page.Shelf -> {
            val albums = groupAlbums(tracks)
            if (page.index !in albums.indices) {
                NavStep(push(state, Page.ImportMusic(index = 0)), NavEffect(feedback, null, null))
            } else {
                NavStep(push(state, Page.Album(albums[page.index].key, index = 0)), NavEffect(feedback, null, null))
            }
        }
        else -> {
            val rows = menuRows(page, tracks, state.collection, state.settings)
            if (page.index !in rows.indices) {
                NavStep(state, NavEffect(feedback, null, null))
            } else {
                perform(state, rows[page.index].action, tracks, feedback)
            }
        }
    }
}

/** The entry after `current` in `all`, going round. */
private fun <T> cycled(all: List<T>, current: T): T {
    val index = all.indexOf(current).takeIf { it >= 0 } ?: 0
    return all[(index + 1) % all.size]
}

private fun perform(state: NavigationState, action: MenuAction, tracks: List<Track>, feedback: FeedbackEvent): NavStep {
    var state = state
    val plain = NavEffect(feedback, null, null)
    return when (action) {
        MenuAction.OpenNowPlaying -> NavStep(push(state, Page.NowPlaying(seekMode = false)), plain)
        MenuAction.OpenMusic -> NavStep(push(state, Page.Music(index = 0)), plain)
        MenuAction.OpenAudiobooks -> NavStep(push(state, Page.Audiobooks(index = 0)), plain)
        MenuAction.OpenShelf -> NavStep(push(state, Page.Shelf(index = 0)), plain)
        MenuAction.OpenArtists -> NavStep(push(state, Page.Artists(index = 0)), plain)
        is MenuAction.OpenArtistSongs -> NavStep(push(state, Page.ArtistSongs(action.name, index = 0)), plain)
        MenuAction.OpenSongs -> NavStep(push(state, Page.Songs(index = 0)), plain)
        MenuAction.OpenFolders -> NavStep(push(state, Page.Folders(index = 0)), plain)
        MenuAction.OpenAlbums -> NavStep(push(state, Page.Albums(index = 0)), plain)
        MenuAction.OpenCompilations -> NavStep(push(state, Page.Compilations(index = 0)), plain)
        MenuAction.OpenGenres -> NavStep(push(state, Page.Genres(index = 0)), plain)
        is MenuAction.OpenGenre -> NavStep(push(state, Page.Genre(action.name, index = 0)), plain)
        is MenuAction.OpenGenreSongs -> NavStep(push(state, Page.GenreSongs(action.name, index = 0)), plain)
        MenuAction.OpenImport -> NavStep(push(state, Page.ImportMusic(index = 0)), plain)
        MenuAction.OpenSettings -> NavStep(push(state, Page.Settings(index = 0)), plain)
        MenuAction.OpenPodcasts -> NavStep(push(state, Page.Podcasts(index = 0)), plain)
        MenuAction.OpenSearch -> NavStep(push(state, Page.Search(index = 0)), plain)
        MenuAction.OpenPlaylists -> NavStep(push(state, Page.Playlists(index = 0)), plain)
        is MenuAction.OpenArtistInfo -> NavStep(push(state, Page.ArtistInfo(action.name)), plain)
        MenuAction.CycleMaterial -> {
            state = state.copy(settings = state.settings.copy(material = cycled(ShellMaterial.entries, state.settings.material)))
            NavStep(state, plain)
        }
        MenuAction.CycleDim -> {
            state = state.copy(settings = state.settings.copy(dim = cycled(DimMode.entries, state.settings.dim)))
            NavStep(state, plain)
        }
        MenuAction.TogglePosition -> {
            state = state.copy(settings = state.settings.copy(lowered = !state.settings.lowered))
            NavStep(state, plain)
        }
        MenuAction.OpenAbout -> NavStep(push(state, Page.About), plain)
        MenuAction.OpenServer -> NavStep(push(state, Page.Server(ServerPlace.root, index = 0)), plain)
        MenuAction.OpenMediaLibrary -> NavStep(push(state, Page.MediaLibrary(index = 0)), plain)
        MenuAction.OpenIcons -> NavStep(push(state, Page.Icons(index = 0)), plain)
        MenuAction.OpenEqualizer -> NavStep(push(state, Page.Equalizer(index = state.settings.equalizer.ordinal)), plain)
        is MenuAction.SetEqualizer -> {
            state = state.copy(settings = state.settings.copy(equalizer = action.preset))
            NavStep(state, plain)
        }
        MenuAction.ToggleSoundCheck -> {
            state = state.copy(settings = state.settings.copy(soundCheck = !state.settings.soundCheck))
            NavStep(state, plain)
        }
        is MenuAction.OpenSettingsGroup -> NavStep(push(state, Page.SettingsGroup(action.group, index = 0)), plain)
        MenuAction.OpenAccounts -> NavStep(push(state, Page.Accounts(index = 0)), plain)
        MenuAction.OpenStorage -> NavStep(push(state, Page.Storage(index = 0)), plain)
        MenuAction.OpenAdvanced -> NavStep(push(state, Page.Advanced(index = 0)), plain)
        MenuAction.OpenRadio -> NavStep(push(state, Page.Radio(index = 0)), plain)
        is MenuAction.OpenArchive -> NavStep(push(state, Page.Archive(action.shelf, index = 0)), plain)
        MenuAction.CyclePodcastSpeed -> {
            state = state.copy(settings = state.settings.copy(podcastSpeed = state.settings.podcastSpeed.next))
            NavStep(state, plain)
        }
        MenuAction.CycleAudiobookSpeed -> {
            state = state.copy(settings = state.settings.copy(audiobookSpeed = state.settings.audiobookSpeed.next))
            NavStep(state, plain)
        }
        MenuAction.CycleAutoDownload -> {
            state = state.copy(settings = state.settings.copy(autoDownload = cycled(AutoDownload.entries, state.settings.autoDownload)))
            NavStep(state, plain)
        }
        MenuAction.ToggleRemoveHeard -> {
            state = state.copy(settings = state.settings.copy(removeHeard = !state.settings.removeHeard))
            NavStep(state, plain)
        }
        MenuAction.ToggleSmartRewind -> {
            state = state.copy(settings = state.settings.copy(smartRewind = !state.settings.smartRewind))
            NavStep(state, plain)
        }
        MenuAction.CycleHapticStrength -> {
            state = state.copy(
                settings = state.settings.copy(hapticStrength = cycled(HapticStrength.entries, state.settings.hapticStrength)),
            )
            // The press that changes it is felt at the new strength, even with haptics switched off, so the choice can be judged.
            NavStep(state, NavEffect(FeedbackEvent(haptic = HapticCue.centerPress, click = state.settings.clicks), null, null))
        }
        MenuAction.OpenExtras -> NavStep(push(state, Page.Extras(index = 0)), plain)
        is MenuAction.OpenExtra -> NavStep(push(state, Page.Extra(action.app)), plain)
        is MenuAction.Play -> {
            state = state.copy(selectedTrackID = action.id)
            state = push(state, Page.NowPlaying(seekMode = false))
            state = state.copy(surface = Surface.player)
            NavStep(state, NavEffect(feedback, TransportRequest.Play(action.id), null))
        }
        is MenuAction.OpenAlbum -> NavStep(push(state, Page.Album(action.key, index = 0)), plain)
        is MenuAction.OpenArtist -> NavStep(push(state, Page.Artist(action.name, index = 0)), plain)
        is MenuAction.OpenFolder -> NavStep(push(state, Page.Folder(action.name, index = 0)), plain)
        MenuAction.AddFiles -> NavStep(state, NavEffect(feedback, null, ImportPresentation.files))
        MenuAction.AddFolder -> NavStep(state, NavEffect(feedback, null, ImportPresentation.folder))
        MenuAction.AddLink -> NavStep(state, NavEffect(feedback, null, ImportPresentation.link))
        MenuAction.ToggleCollection -> {
            state = state.copy(
                collection = if (state.collection == CollectionKind.owned) CollectionKind.demo else CollectionKind.owned,
                page = Page.Home(index = 0),
                backStack = emptyList(),
                selectedTrackID = null,
            )
            NavStep(state, plain)
        }
        MenuAction.CycleShell -> {
            state = state.copy(settings = state.settings.copy(shell = cycled(ShellFinish.entries, state.settings.shell)))
            NavStep(state, plain)
        }
        MenuAction.CycleWheel -> {
            state = state.copy(settings = state.settings.copy(wheel = cycled(WheelTint.entries, state.settings.wheel)))
            NavStep(state, plain)
        }
        MenuAction.CycleLCD -> {
            state = state.copy(settings = state.settings.copy(lcd = cycled(LCDAccent.entries, state.settings.lcd)))
            NavStep(state, plain)
        }
        MenuAction.ToggleHaptics -> {
            state = state.copy(settings = state.settings.copy(haptics = !state.settings.haptics))
            val silenced = FeedbackEvent(
                haptic = if (state.settings.haptics) HapticCue.centerPress else null,
                click = state.settings.clicks,
            )
            NavStep(state, NavEffect(silenced, null, null))
        }
        MenuAction.ToggleClicks -> {
            state = state.copy(settings = state.settings.copy(clicks = !state.settings.clicks))
            NavStep(state, plain)
        }
        MenuAction.CycleShuffle -> {
            state = state.copy(settings = state.settings.copy(shuffle = cycled(ShuffleMode.entries, state.settings.shuffle)))
            NavStep(state, plain)
        }
        MenuAction.CycleRepeat -> {
            state = state.copy(settings = state.settings.copy(repeatMode = cycled(RepeatMode.entries, state.settings.repeatMode)))
            NavStep(state, plain)
        }
        MenuAction.ShuffleSongs -> {
            if (tracks.isEmpty()) {
                NavStep(state, plain)
            } else {
                state = push(state, Page.NowPlaying(seekMode = false))
                state = state.copy(surface = Surface.player)
                NavStep(state, NavEffect(feedback, TransportRequest.ShuffleAll, null))
            }
        }
    }
}

/**
 * The songs a page lists, in the order it lists them. A song chosen there plays on through these,
 * and no further. Pages that list no songs give none.
 */
fun listedTracks(page: Page, tracks: List<Track>): List<Track> = when (page) {
    is Page.Songs -> LibraryIndex.of(tracks).songs
    is Page.GenreSongs -> LibraryIndex.of(tracks).songsInGenre(page.name)
    is Page.Album -> groupAlbums(tracks).firstOrNull { it.key == page.key }?.tracks ?: emptyList()
    is Page.Artist -> {
        val songs = tracks.filter { sameText(it.artist, page.name) }
        if (groupAlbums(songs).size > 1) emptyList() else songs
    }
    is Page.ArtistSongs -> tracks.filter { sameText(it.artist, page.name) }
    is Page.Folder -> LibraryIndex.of(tracks).songsInFolder(page.name)
    else -> emptyList()
}

private fun wheel(state: NavigationState, steps: Int, tracks: List<Track>): NavStep {
    if (steps == 0) return NavStep(state, NavEffect.none)
    return when (val page = state.page) {
        is Page.NowPlaying -> if (tracks.isEmpty() && saysEmpty(state)) {
            NavStep(state, NavEffect.none)
        } else {
            NavStep(
                state.copy(page = Page.NowPlaying(seekMode = true)),
                NavEffect(cue(HapticCue.selection, state.settings), TransportRequest.Seek(by = steps.toDouble() * 2), null),
            )
        }
        is Page.Shelf -> {
            val count = groupAlbums(tracks).size
            if (count <= 0) {
                NavStep(state, NavEffect.none)
            } else {
                val next = ((page.index + steps) % count + count) % count
                val moved = next != page.index
                NavStep(
                    state.copy(page = Page.Shelf(index = next)),
                    NavEffect(if (moved) cue(HapticCue.selection, state.settings) else FeedbackEvent.silent, null, null),
                )
            }
        }
        else -> {
            val rows = menuRows(page, tracks, state.collection, state.settings)
            if (rows.isEmpty()) {
                NavStep(state, NavEffect.none)
            } else {
                val proposed = page.index + steps
                val next = minOf(maxOf(proposed, 0), rows.size - 1)
                val moved = next != page.index
                NavStep(
                    state.copy(page = page.replacingIndex(next)),
                    NavEffect(if (moved) cue(HapticCue.selection, state.settings) else FeedbackEvent.silent, null, null),
                )
            }
        }
    }
}

private fun side(state: NavigationState, delta: Int, tracks: List<Track>): NavStep {
    if (state.page is Page.NowPlaying) {
        return NavStep(state, NavEffect(cue(HapticCue.selection, state.settings), TransportRequest.Skip(delta), null))
    }
    return wheel(state, delta, tracks)
}
