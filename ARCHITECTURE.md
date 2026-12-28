# Native playback architecture

The iPhone product is a SwiftUI app. Playback, the library index, and navigation live in the Swift package `OnePodCore`. Apple frameworks stay in `iOS/1Pod` and call that package. The browser player in `Source/` is the desktop target and is unchanged.

## Data

`TrackID` is a non-empty string that contains no slash. Demo tracks use the ids `orbit`, `glass`, and `drift`. An owned track gets a UUID when the import commits, and that id stays the same after the app restarts.

`CollectionKind` is `demo` or `owned`. Demo rows are kept in `DemoCatalog` and are not inserted into SQLite. Owned rows live in `Application Support/1Pod/index.sqlite`.

The duplicate fingerprint is the relative path, the byte length, and the modification time in milliseconds. A second import with the same fingerprint returns the existing id. A file is also already in the library when a track has its byte length and the same title, artist, album, disc and number as `describeTrack` makes of the new file's tags, whatever its path or modification time, so a folder added again from the folder above it, or a song from Nextcloud that is also kept from the music server, is not a second track. A track whose own file is gone does not count. The index `tracks_size` on the byte length keeps that lookup at about 2 µs a file; without it every lookup read every row, 0.07 ms at 3,000 tracks and 0.22 ms at 10,000 (SQLite in memory, on an M3 Pro). The browser uses only the three fingerprint fields.

The music menus list each song once (`withoutCopies` in `Browse.swift`): the same artist, album, disc, number and title, ignoring case, and for a song with no number the same size, is one song. The copy listed is one that can play, then the app's own file before the iPhone's library, then lossless before lossy, then the one added first. The others stay in the library and are found by id, so playlists, history and the place to resume still reach them. `SongCopies` finds them once with the list `AppModel.tracks` hands out: deleting a song or album from its menu takes every copy that is the app's own file, or the next copy would take its place, and `countingCopies` counts what was played or rated on a hidden copy for the one listed (plays added, the latest play, the most stars) when the smart lists and mixes are made. `MadePlaylistsCache` keys on the copies as well as the history as given. Now Playing shows the most stars of any copy, and stars set there are set on every copy. A music server album lists each song once too (`distinctAlbumSongs` in `Subsonic.swift`), because Navidrome makes one album of every copy it finds. A server playlist stays as the server lists it. It still stores copies in the IndexedDB database `newp3-files` and preferences under the `newp3.` localStorage prefix. Those keys are unchanged, so this milestone does not migrate a browser collection.

Import copies bytes to `incoming/<id>.partial`, inserts the row while that partial name is set, renames the file to `owned/<id>.<extension>`, then clears the partial. A source marked `staged` is a copy the app already made, and the library renames it into `incoming/` where it would otherwise copy it again. `recover()` finishes a rename that stopped halfway and deletes a partial that never received a row. A second `recover()` leaves the catalog as it is. If the owned file later disappears, the row and the id remain and `available` is false.

`PlaybackCheckpoint` stores the collection, the track id, the position, and whether audio was playing. A cold launch loads that track at that position and leaves the engine paused. `wasPlaying` stays true so the next play resumes it. Starting audio on a cold launch still needs a user action.

The navigation state is a `Page` plus a back stack, the active collection, and the selected id. `reduce` is a pure function. Library, import, album, and Now Playing are pages in that function. The wheel uses 24 stops. One stop seeks two seconds on Now Playing. A move that stays on the same menu row produces no haptic.

## Shape

`OnePodCore` has no UIKit import. The iOS target adapts it.

- `AVPlayerEngine` plays a file URL.
- `SystemAudio` sets `AVAudioSession` category `.playback`, maps `MPRemoteCommandCenter`, and writes `MPNowPlayingInfoCenter`.
- `Haptics` plays each `HapticCue` through Core Haptics. Every event's intensity is multiplied by `PlayerSettings.hapticStrength.scale`, which is 0.5, 0.78 or 1.
- The document picker copies the security-scoped file into a temporary file, then `LibraryStore` commits that temporary file into Application Support.

A second shape would have put SwiftData and `AVAudioEngine` in the app target, or would have kept loading `1Pod-Player.html`. SwiftData and `AVAudioEngine` cannot run on this machine. The HTML shell is the previous product target, and `iOS/1Pod` no longer loads it. A later gapless engine can implement `PlaybackEngine` and replace `AVPlayerEngine` in `AppModel`. The current end-of-track behavior starts the next track, or pauses on the last track. That handoff is not a gapless measurement.

Playlists, podcasts, and the extras drawer are outside this milestone. A playlist can store the owned `TrackID` values. Those ids already survive a restart.

The files `glass.mp3` and `orbit.flac` contain an encoder string and no title. An owned import of them uses the filename. The demo collection still shows Low Orbit, Glass Hours, and Cold Inlet, matching `Source/build.py`.

`Theme.glacier` uses `#92bbaa` from the browser theme list. `design-tokens.json` has violet and smoke and no glacier token. The gold center is a stand-in until the design pass replaces it.

SQLite is the public-domain amalgamation 3.47.2, compiled as the `CSQLite` target. The running app does not open a network connection.

## The player on screen

`DeviceLayout` in `Theme.swift` places the 1024×1536 clear housing photograph at one scale, as wide as the phone allows, and reads the LCD and wheel frames back from the same pixel landmarks (`Art`). Nothing is cropped or stretched. The rest of the screen is black. Settings › Look › Position can rest the player on the bottom inset instead of centering it.

The metal housing is a second photograph, a silver sixth-generation player seen front on (`Classic`, credited in `CREDITS.md`). The LCD does not move between the two. The metal photograph is scaled and placed so its black window sits around that same LCD, and the wheel frame is read from the metal landmarks.

`Materials.swift` builds the housing. The player is one rigid body: `Tilted` turns everything together by a few degrees, and no part is ever offset on its own. An earlier version slid the wheel, its cap and the board by different amounts to fake depth, and on a real phone the wheel visibly came loose from the case. Depth now comes from shading that stays put, the frame's shadow on the board and the wheel's shadow, and from the light moving across the surface. `Scripts/check-native-design.py` fails if a part gets its own tilt offset again.

In metal the housing is the photograph passed through `classicFinish`, which evens out the studio light, dyes the aluminum for the other colors, and turns the pale wheel dark for the black one. `Shaders.metal` also holds `lcdPanel` for the screen, `shellPlastic` for the dye, and `deviceLight` for gloss, glare and the wheel's sheen.

`Light` feeds gravity through `TiltFilter` in the package. Whatever pose the phone is held in counts as level, tremor under about a degree is ignored, and a held tilt settles back over a few seconds. Without a motion sensor the light drifts a little.

Night dim lays black over the whole player and lowers the backlight a little. The LCD and the wheel legends are set in Source Sans 3 (`Font.lcd`).

`LCDScreens.swift` draws every list from `AppModel.rows(for:)` and slides between pages by comparing `Page.screen`: each page is a view with that identity, moved by the `PageSlide` transition, which reads the direction from the model as it moves. The title moves with its page. `PageClock` says when a slide ends, and whatever a loader brings waits for it, so a page does not change while it moves. `openWhenReady` gives a page a quarter second to get its list before it slides in.

Four rules keep a moving page in one piece, and each was broken once.

- A page is a `geometryGroup`. SwiftUI puts a view that is added while its parent is moving where it will be at the end, and there it stands until the parent arrives. Album covers, the notice strip, the LCD and the wheel are groups for the same reason.
- No animation enters a page from outside: `PageSlide` and `LCDButton` clear it. A button animates its label when it is let go, and a highlight moved by that touch faded from row to row. An animation is put on the part it is for, never on the whole device.
- `SlidingText` has everything it draws in place from the first frame. Only opacity and offset change later.
- The player is laid out in one place and at one size, and `DeviceLayout.Place` moves and scales it whole, for Position in Settings and to make room for the keyboard. `RootView` takes no keyboard safe area. Laid out again at another size, each part went to its new place in its own way, and a shader's arguments, which do not animate, jumped there ahead of the player.

Pages whose rows are not tracks (podcasts, playlists, search, artist details, Extras) are still pages in the reducer, so MENU and the back stack work the same way. `AppModel.handleAppPages` reads the wheel for them.

## Importing a selection

A picked file is copied once. `AppModel.runImport` takes the selection one file at a time: `LibraryStore.imported` says whether the file is here already, and if not, `stage` copies it to a scratch folder in `tmp/`, reads its tags and cover from the copy, and hands the library an `ImportSource` with `staged` set and the tags attached. Copying and reading run off the main thread. The library's part, a rename and two rows, runs on it, because `LibraryStore` is used from the main thread only. Each import, album kept from the music server and Nextcloud folder added has a folder of its own inside the scratch folder (`newScratchFolder`) and removes only that one, so one finishing cannot take a file from another still at work. The scratch folder is emptied at launch, so an import that was cut short leaves nothing behind.

`streamCopy` holds one megabyte at a time. Each chunk is released inside its own autorelease pool. Without the pool every chunk stayed alive until the caller returned, and a dozen files of a hundred megabytes took the app past two gigabytes.

## Covers

`readTags(file:)` reads a file by position, so only the parts that hold tags are read and a file of any size costs the same. It reads FLAC, M4A (AAC and ALAC, wherever `moov` is), ID3v2.2 to 2.4 with unsynchronised tags, extended headers and iTunes' 2.4 sizes, ID3v1, APEv2, WAV and AIFF chunks, and Vorbis and Opus comments. A picture's type is taken from its first bytes, not from the label the tagger gave it, and the front cover wins over other pictures. `audioDuration(file:)` reads a length the same way.

When the reader learns to read more, `art_reader` in the library's `meta` table is raised. Every track with no cover is then read once more in the background, and `LibraryStore.settle` records the cover and fills in names the track had only from its file name. A name that came from tags is never changed.

The library keeps one cover a track in `art/`, scaled by `shrunkCover` to fit 600 pixels, about fifty kilobytes. The budget is 512 MB. It used to be 8 MB of full-size pictures, which pushed out all but the newest few. A song with no picture of its own takes the cover file nearest it inside the folder that was picked: beside it, in a folder of scans, or in the album's folder for one disc of it. Picking a folder again gives songs already in the library the cover beside them. Failing that, a song borrows from another song of its album (`AlbumMates`). Nothing reads covers while the library opens: `artworkBacklog` lists the tracks with no answer yet, and the app reads those in the background and reports each with `settleArtwork`.

`Lookup` in `Library.swift` decodes covers at the size they are shown and keeps the decoded ones in a cache with a ceiling. Decoding takes a few milliseconds a cover, enough to make the wheel stutter, so it happens off the main thread: a cover not in memory is `CoverState.pending` for a frame or two, and the page draws again when it arrives. The page is a geometry group, so a cover that arrives while it slides moves with it.

`AppModel.cover(for:)` is one rule for a song however it came in: from Files, a folder, Nextcloud, the music server, the iTunes library or a podcast. `ownCover` finds the picture that belongs to the song: inside its file, beside it in its folder (on the phone or on Nextcloud), on the server it streams from, in the iTunes library (or inside the file, for a song the library has no picture for), its show's, or another song of its album in the library. While that is on its way, or when there is none, a cover another song of the same album has shown, from any source, stands in (`Lookup.share`). Last comes Online lookup, if it is on. The covers of the songs either side of the one playing are fetched ahead, so a change of song shows its cover at once. A song from the music server has a cover id of its own, so without that every change of song waited for the server.

## Search, playlists, and lookup

`Smart.swift` is pure. `SongIndex` folds every track's words once and ranks a query by where it lands, allowing one wrong letter. `smartPlaylist` builds each list from the tracks and a `PlayHistory`. The history is `history.json` next to the library. It counts a track once it ends, or once the listener moves on from it after hearing half, whichever way they move on, and it holds the star rating. Unplayed, Lossless and Top Rated list every track that fits. The lists that are a "latest" or a "most" stop at 50. On Now Playing the center steps from progress to seek to stars, and `AppModel.handleRating` reads the wheel while the stars are up. With Settings › Advanced › Lyrics on, it steps on to the song's lyrics, and `AppModel.handleLyrics` reads the wheel there.

`Mixes.swift` makes what the Playlists page lists by itself. The daily mixes are Today's Mix, a mix for each of the eight genres with the most playable songs (ten or more, named as the Genres page spells them), and a mix for each mood: Chill, Energy, Feel Good and Focus. A mood is read from the genre names through a fixed table of whole words; nothing is sent and nothing more is read from the files. Each mix is a weighted draw of 25 that leans toward what has not been heard lately, with a seed of the day and the mix. Because that draw follows the history, the first draw of a day is kept by song id in `mixes.json` next to the library (`DailyMixes`), and shown for the rest of the day without the songs no longer in the library. The day is counted from local midnight (`localDay`), so the mixes change at midnight where the phone is. A missing or damaged file keeps nothing, and the mixes are drawn again. Forgotten Favorites, after Top Rated, lists songs played three times or more or given four stars or more and not heard for sixty days; it is not kept. `playlistsRows` gives the Playlists page's rows in order, and the app maps each to its line and the page it opens: On-The-Go, the listener's playlists, Today's Mix, Genre Mixes, Mood Mixes, the other smart lists, then the phone library's playlists. `MadePlaylistsCache` builds all of it once for each day, library and history, because the page is drawn again at every turn of the wheel.

`Podcasts.swift` in the package parses the directory reply and RSS. `iOS/1Pod/Podcasts.swift` fetches and downloads. Three episodes download at once and the rest wait their turn in a `DownloadLine`: URLSession lets four connections to one server run at once, and a task waiting behind them is timed from when it was started, so it failed without having begun. A finished episode goes through `LibraryStore.import` under `Podcasts/<show>/`, so playback, the checkpoint and recovery are the same code as for any owned file.

A downloaded episode is an owned file, but `AppModel.tracks` leaves episodes out, so they are listed only under Podcasts. Playing one queues the show's other downloaded episodes.

Podcast files rarely carry tags, so the reader calls them "Unknown artist". `episodeTrack` in the package renames one: the title from the feed, the show's author as the artist, the show as the album. `PodcastLibrary` keeps each show's name and author and each downloaded episode's title in `podcasts.json`, because a feed drops old episodes. `AppModel` applies the names every time it reads the owned tracks. The catalog on disk is not changed.

`reduce` ignores `.play` for an id that is not in the tracks it is given. A playlist, a show's episodes and Nextcloud files are not in `AppModel.tracks`, so `AppModel.send` adds the list about to be played before it calls `reduce`.

`Nextcloud.swift` in the package builds addresses and parses the sign-in replies and WebDAV listings. `iOS/1Pod/Nextcloud.swift` holds `CloudLibrary`: the browser sign-in, the keychain entry, listings, and fetching. The account's folder of files is named by its id, which is not always the name signed in with (an email address or a directory's name), so after signing in the same server is asked once for it (`cloudUserURL`, `parseCloudUserID`), and an account kept from before asks at its next listing. Requests still sign in with the name the listener used. Signing out stops the listings and fetches on their way, and whatever still arrives is let go; a file kept for playing is named by the account as well as its path, and a song from Nextcloud that is loaded is put away, as one from the music server is. A file played from the server is fetched into Caches first and played from there, so `PlaybackController` still only ever plays local files. It is a transient track, not part of the library. "Add this folder" fetches every audio file under a folder and passes each through `LibraryStore.import`, after which they are owned files like any others. Folders picked while one is being added wait in a `DownloadLine`, as albums kept from the music server do.

`Library.swift` holds `Lookup`. Covers come from the file first. With Online lookup on, a missing cover is searched on MusicBrainz and fetched from the Cover Art Archive into `Covers/`. `coverLookupURLs` gives the searches in order: the album as tagged, the album without its edition ("Deluxe Edition", "2014 Remaster", a year, "[FLAC]"), each with the artist as tagged and with the first artist named, then a search among single releases, the title as loose words, and the title as a collection by various artists. `rankCoverMatches` compares the title and the artist of every match itself, because what the database ranks first can be another album. `coverNames` gives the folder's names where a file has no tags, and nothing where those are no better than a guess. The first four matches are asked for a front cover, at 500 pixels, in full, and at two other sizes, each three times: the archive drops connections when it is busy and makes its small sizes late. The database answers 503 when it is busy, which is often. That is asked again. When it has no match, or cannot be reached, Wikidata is searched for an entry that holds the database's id of the album (property P436) and whose title and description name the album and the artist (`rankCatalogueMatches`). When neither can be reached, everything waits together, a minute at first and ten at most. Albums nothing on screen needs are looked for after those that something does. An album the database has no cover for is remembered in `Covers/misses.json` for two weeks.

## Music server

`Subsonic.swift` in the package builds addresses for the Subsonic API and parses its replies: sign-in, artists, an artist's albums, the album lists, an album's songs, playlists, covers, and the song's file. It was checked against Navidrome 0.64.2. The password is turned into the API's token, the MD5 of the password and a random salt, and only the token and salt are kept. `iOS/1Pod/MusicServer.swift` holds `MusicServer`, which sends every request, with an ephemeral `URLSession` so no address carrying the token reaches a disk cache.

A song from the server is a transient track, like a Nextcloud file. Its id starts with `server-`, and `PlaybackController` plays an HTTPS address for such a track and for no other. AVPlayer streams it with range requests, so a large FLAC starts at once. The file is asked for with `format=raw`, the file as it is on the server, never re-encoded. "Keep on this iPhone" downloads each song of an album or playlist straight to disk and passes it through `LibraryStore.import` as a staged file, filed as `Artist/Album/NN Title.ext`. The file's own tags win, and the server's catalog fills in what the file lacks, the cover included. Albums and playlists picked while one is being kept wait their turn in a `DownloadLine`, one at a time in the order picked, and each row shows its own count or "Waiting". The line is in memory only, and signing out empties it and stops the one running after its current song. A song kept once is recognised before it is downloaded again. A song that counts as played is reported with `scrobble`, so the server's own lists stay true.

A radio station from the server's list plays from the station's own address. Its track's id starts with `radio-`. `stationAddresses` gives HTTPS addresses only, two of them for a station listed over plain HTTP on a port of its own. A `.pls`, `.m3u`, XSPF or ASX address is read first for the stream it names. `AppModel.radioFailed` tries what is left when one does not play. The title the station sends is `AppModel.radioTitle`. A station has no length, is not seeked in or rated, and is opened again after a pause.

The Music server page is `Page.server(ServerPlace, index:)`. `AppModel.handleAppPages` reads the wheel on it. The home menu has its row while `PlayerSettings.server` is true, which the app keeps in step with the keychain.

`MusicServers.swift` in the package adds the servers that do not speak the Subsonic API. It builds Jellyfin's and Plex's requests, and reads their replies into the same `ServerArtist`, `ServerAlbum` and `ServerSong`, so the pages, the player and Keep on this iPhone are the same for all three (`ServerKind`). An address typed at sign-in is first asked whether it is Jellyfin; if not, it is taken for Subsonic. Jellyfin is sent the name and password once and gives a token. Plex is signed in to on its own page in the browser: `PlexService` asks plex.tv for a code, waits for it to be used, and then asks for the account's servers. A server's addresses are tried at home first, then from outside, then through Plex's relay, HTTPS only. Both want a device id, which is a random one made at sign-in.

`Server/` holds a Navidrome compose file and a guide for hosting one for a family.

## Audiobookshelf

`Audiobookshelf.swift` in the package builds the requests, and `iOS/1Pod/BookServer.swift` sends them. The server's first key works for about an hour and its second fetches the next, so a request that finds the key spent renews it and asks again. A book is downloaded into the library and is then an audiobook like any other. `shelf.json` holds which book on the phone is which on the server (`ShelfLink`), and whose they are (`ShelfLinks`, by a hash of the address and the user name). It outlives signing out, and is used again only for the same account. `shelfMove` asks which side has moved since the two were last the same, each by its own clock, and only when both have, or it is not known, does the later one win. The book being heard is only ever sent, never moved. A show in a podcast library opens from its own feed.

## Radio, free recordings and links

`RadioDirectory.swift` in the package builds the addresses for Radio Browser and reads its lists, and `iOS/1Pod/Radio.swift` asks for them. A station from there is a `ServerStation` like one from the music server, and plays the same way. The kept ones are `SavedStations`, in `radio.json`.

`Archive.swift`, one in the package and one in the app, does the same for the Internet Archive. `ArchiveShelf` has two shelves, LibriVox's books and the music that may be downloaded, and nothing else there is searched. A recording that is streamed is a transient track with a `server-` id, so `PlaybackController`'s rule for HTTPS addresses covers it.

`Links.swift` reads an address the listener typed, tells from the start of the answer what it is (`linkKind`), and reads and writes the two list files: OPML for podcasts and M3U for playlists. `LinkAdder` in `LinkSheet.swift` does the asking. The same way in serves files and `feed:`, `pcast:` and `itpc:` links opened with 1Pod from another app. On the iPhone `pcast:` is left out of `Info.plist`, as App Store Connect refuses a build that claims it; typed or pasted, such a link still works.

`Fetches.swift` is the one line of downloads for whatever is made of several files: a LibriVox book, a concert, a book from Audiobookshelf. The request for a file is made when its turn comes, so a key renewed during a long book is the one used. No redirect to another host is followed for a file that carries a key. Each file passes through `LibraryStore.import`.

`KeychainItem` in `Keychain.swift` keeps one value in the keychain, on this device only. `LoginStaysHome` follows a redirect to another host without the name and password.

## Files put in the 1Pod folder

The app's Documents folder shows in the Files app and on a computer. What is put there is moved into the library when 1Pod is opened: audio by the import every other file goes through, M3U as a playlist of the songs that are on the phone, and OPML as subscriptions. What nothing came of stays in the folder and is not complained of again. A playlist whose songs are not here yet is tried again when other files come, and a file there was no room for at every opening.

## Lyrics

Settings › Advanced › Lyrics, off until it is turned on. `Lyrics.swift` in the package builds the addresses of a Lyrica server's `/lyrics/` and `/health`, reads its replies, picks the line being sung, and says when a kept answer still stands. `LyricsServer`, at the end of `MusicServer.swift` on both platforms, sends every request, to the listener's own server only. `PlayerSettings.lyricsServer` holds its address; nil is off. Answers are kept in `Caches/1Pod-lyrics`, one file per track named by `stableName` of its id, and a "none" stands for a day.

Lyrica's documentation says a song with no lyrics is a 404, and its code sends that error with a 200. The parser reads the error's message, "No lyrics found", and not the status. Timed lines (`timed_lyrics`) win over plain ones (`lyrics`), which, when timed lines were asked for, can hold the same lines as LRC text.

On Now Playing, the lyrics are one more step for the center after the stars (`AppModel.lyricsShown`), not a page, so MENU and the back stack are unchanged. Timed lines keep the line being sung a third of the way down, highlighted as a menu row is. The wheel scrolls them, and four seconds after it stops they follow the song again. Plain lines scroll with the wheel from the top.

## Apple Watch

`iOS/1PodWatch` is a watchOS app carried inside the iPhone app, a single target (`WKApplication`) with the iPhone app as its companion. The player is seen straight from the front, and only what shows from there is on the screen, as the owner asked: the front is a photograph, and the two steel parts that stand up from its top edge, the button that says the song and the three-way switch's knob, are made by the same script in the same picture: the same pixels to the width, the light from the same side, the photograph's lens and camera noise and the same sharpening, as mirror-polished steel shaded as the owner's reference drawing of the player shades it. Both are the same part, 0.092 of the width across, standing 0.0095 of it above the edge, at 0.598 and 0.823 across, as that drawing has them. On the watch, `Pixels` resamples each picture once, with one high-quality filter, to the exact screen pixels it is shown at and draws it one to one on whole pixels, so the face and the parts are equally sharp. `ShuffleGeometry` places everything from the screen's size, below the band watchOS keeps for the time, at the player's own proportions, and the rest of the screen is black. The finish follows the iPhone's Shell.

`Scripts/make-watch-face.py` makes the front from a CC0 photograph of a yellow one, as the iPhone's housing is a photograph of a silver one. It finds the ring's two edges and the face's clean left and top edges by fitting, places the right and bottom edges, which are lost in the photograph's shadow, by turning those through the ring's middle (the real ring is centered; the width over the height comes out at 1.091 against Apple's 1.090), and straightens the face to them. It takes the yellow out, keeps the ring's own photographed shading, evens out most of the lamp on the metal, makes the player new (the photographed one's dust, scratches and worn spots go: the aluminium keeps its light and bevels under a fresh, even bead-blast grain, the plastic is cleaned by a median, and the grooves are left as photographed), and then does the iPhone's `classicFinish` sums for each finish: the anodized dye, the fixed pool of light, the fleck, and for the black and the silver players a black ring that is the white ring's own plastic darkened evenly, the same texture and light and shade with nothing added, with white symbols, as on the real silver one. The printed symbols are not the photograph's: their places and sizes are measured on it, the photographed print is cleaned off (around the ring by carrying the ring's light around into each place, on the button from a smooth surface fitted to its light), and they are drawn again as exact shapes at four times the size, squared to the ring's middle: grey on the white ring, white on the black one, dark ink on the button. SwiftUI has no shaders on watchOS, so the seven results are pictures in the asset catalog, not a shader at run time. The script prints the ring's place, which `ShuffleGeometry` and the UI tests repeat.

`Shuffle.swift` in the package holds the rules, ported to `Shuffle.kt`: which part of the pad a touch presses (`shuffleControl`, the whole face counts, split along the diagonals), the switch (off, in order, shuffle), the volume in sixteenths, what can be put on the watch (`WatchPick`: a smart playlist, a mix, On-The-Go, a playlist, an album, a song, a book, a podcast) and how a pick goes on and comes off (`toggled`), which of the picks' tracks go (`watchLists`: each pick a named list in the order put on, files on the phone, each once in a list, a file in two lists sent and counted once, at most 500 files and 2 GB, a file too big passed over as Autofill did), what a sync must send and remove (`watchSyncPlan`), and where a book part or an episode starts again (`watchResume`: where it was left, unless in its last half minute; songs always from the start).

On the iPhone, "Add to Apple Watch" is a row in the song and album menus (held from the center: a song, an album, or a whole book), and the last row of a smart playlist's, a mix's, On-The-Go's, a playlist's and a book's page. A show has it in its menu, once an episode is on the phone. It reads "On Apple Watch ✓" once there, and a press takes it off again. Settings › Advanced › Apple Watch (`Page.watch`) shows how many files and how much is on the watch, each pick with its count, a press taking it off, and Take All Off. The picks are kept in `watch.json`. `WatchLink` puts every wanted id, the named lists and the Shell finish in WatchConnectivity's application context and sends each missing file, with its `Track` as JSON in the file's metadata; it cancels transfers no longer wanted. It offers the lists again a second after the library, the Shell, a playlist or the picks change, when the app comes to the front, and when the watch reports what it holds; so a pick follows what it names, today's mix included. `PhoneLink` on the watch moves each arriving file into `Application Support/Songs` as `<id>.<ext>` before the delegate returns, as WatchConnectivity deletes it afterwards, and reports what it holds in its own application context.

`ShufflePlayer` plays the songs with the core's `PlaybackController` over an `AVAudioPlayer` engine, in the order `playOrder` gives: as listed, or shuffled with the playing song first. The list plays round. The long-form audio session is activated before the first sound, so watchOS can ask for headphones. The button on the top edge speaks the title through `AVSpeechSynthesizer`, with the song turned down under it. Held, it opens the list menu, as on the player it looks like: it reads out "All Songs" and each list's name as back and next step through them, the center chooses one and it plays from its start, and a press on the button closes the menu. The list chosen is kept, and found again by name when the phone sends the lists anew. A book part or an episode goes on where it was left (`places` in `state.json`). With no songs on the watch, the pad's play, next and previous go to the phone as messages, answered by `AppModel.handleSession` as a press on headphones would be, and the button speaks what the phone is playing. A part goes down when the finger lands on it and acts when it lifts, and sliding off lets it up without acting, as a real button does. The ring is one rocker: the pressed side tips away from the light and its grooves open, while the far side rises into the light. The center sinks, with the ring's shadow on its upper left, and the button on top sinks into the case. Nothing else is shown that the player does not show. Debug builds take `-OnePodHold <part>` at launch to hold a part down for a screenshot. A press that cannot do anything, switched off or with the phone out of reach, is felt as the watch's failure tap.

`1PodWatchUITests` taps the drawn player on a watch Simulator: `xcodebuild test -scheme "1Pod Watch"` with a watch Simulator as the destination. Its places repeat `ShuffleGeometry`, so a change to the layout is a change to the test. The Simulator delivers no WatchConnectivity files, so copying songs to the watch can only be checked on a paired iPhone and watch; for the playback test, copy a few files into the watch app's `Application Support/Songs` and list them in `songs.json`.

## iTunes library & opt-in Cloud / Apple Music

`MediaLibrary.swift` in the package filters and sorts raw media snapshots and playlists into owned, downloaded, DRM-free `Track`s (`itunes-<hex>` / `itunes-book-<hex>` ids) and `MediaLibraryPlaylist`s, counting cloud-only and DRM-protected items separately. When the listener explicitly turns on `PlayerSettings.appleMusicCloud` (off by default), undownloaded iCloud purchases and Apple Music / DRM library items are also included as `apple-<hex>` / `apple-book-<hex>` tracks with `apple-music://item/<hex>` internal URLs. `iOS/1Pod/AppleLibrary.swift` is the only place that queries `MPMediaLibrary` (`MediaPlayer` only — no separate `MusicKit` catalog or entitlement). It queries both `MPMediaQuery.songs()` and `MPMediaQuery.audiobooks()`, runs scans off the main thread, waits for `PageClock.settled()` before publishing, observes `MPMediaLibraryDidChangeNotification`, and caches `MPMediaItemArtwork` by album persistent id.

When enabled (`PlayerSettings.mediaLibrary`), music tracks join `AppModel.tracks` in the `.owned` collection (and iTunes audiobooks join `AppModel.audiobookTracks`) without copying audio onto disk. Synced iTunes playlists appear under `Music › Playlists` (`Page.mediaPlaylist`). `PlaybackController` plays `ipod-library://` addresses only for `itunes-` tracks and `apple-music://` addresses only for `apple-` tracks (refusing network URLs for both). `AVPlayerEngine` routes `file://`, `ipod-library://`, and `https://` to `AVPlayer`, and hands off `apple-music://` tracks to `MPMusicPlayerController.applicationMusicPlayer` (with contiguous cloud queue items so background playback advances natively, and mutual exclusion so both engines never play simultaneously). Apple offers no public iOS API for third-party apps to download iCloud or Apple Music items offline, so `Import › iTunes library` offers `Open Music app` (`music://`) whenever undownloaded items exist.

## Audiobooks

`Audiobooks.swift` in the package groups `.m4b` files, files imported via `Add audiobook` / `Add audiobook folder` (stored under `Audiobooks/`), and iTunes audiobooks into `Audiobook` entries (`BookKey`), computes chapter navigation targets (`chapterIndex`, `chapterSkipTarget`), formats `H:MM:SS` clocks (`formatBookClock`), and defines `AudiobookSpeed` (`1.0×`–`2.0×`) and `AudiobookBookmark`. `TagReader.swift` sniffs `.m4b` by extension or ISO-BMFF `M4B ` `ftyp` brand and parses Nero `chpl` MP4 chapters (`readMP4Chapters`), while `AppModel` falls back to `AVURLAsset.loadChapterMetadataGroups` for QuickTime chapter tracks. Audiobooks stay out of Music menus, Search, and Smart Playlists, persist per-book resume bookmarks in `Application Support/1Pod/audiobooks.json`, support chapter or ±30s skip on single-file books and 5× wheel-seek scaling on books ≥ 15 minutes, and display speed badges and active chapter titles on Now Playing.

## Lists, browsing and the song menu

A song chosen on a page plays through what that page lists (`listedTracks`), not the whole library. `playOrder` in `Queue.swift` puts that list in the order Shuffle asks (off, songs, albums) from the chosen song; `AppModel.queue` holds it and `queueSource` the shown order, so switching Shuffle re-orders what follows. A song is looked up before the list changes: one that cannot play leaves the list as it was, says so, and the menus go back to where it was chosen. Every play and skip takes a new start ticket (`newStart`), so a start that waits for a Nextcloud file, a station's list or an episode's download plays only if nothing else was started meanwhile. `PlaybackController.listIndex` keeps the place in the list, so a song listed twice plays twice. Repeat is applied at a list's end in `advanceAfterEnd`. Books, episodes and stations are neither shuffled nor repeated.

The list is written to `queue.json` when it changes (`SavedQueue`), so an album, a playlist or a shuffled order goes on after iOS has closed the app. At launch `bringBackQueue` finds its songs again, and once more when the iTunes library has been read. A list the song that comes back is not in is let go.

There is no gap between two songs. In the last eight seconds of a song `AVPlayerEngine` opens the file `PlaybackController.following` names and puts it in line in its `AVQueuePlayer`. It asks again at every step of the clock (five a second), so whatever changes the order still counts. Three things about that player were measured and are easy to break: it says a song has ended before it moves on, and moves past anything put in until then; `replaceCurrentItem` at that moment can leave it empty, where `removeAllItems` and `insert` does not; and an item with an audio tap never follows without a gap. So with the equalizer on, songs change as they did before. Books, episodes and streams are not put in line either.

`WheelSpin` in `WheelGesture.swift` gives a fast wheel more than one row a step in lists of over 40 rows. Lists sorted by name then show the letter they are at (`indexLetter`).

`LibraryIndex` in `Browse.swift` sorts the library for Songs, Artists, Albums, Compilations, Genres and Folders: A to Z by `sortName`, which passes over "The", "A" and "An" and pads numbers so 2 comes before 10. It is built once per track list and kept while the same list is asked about; `AppModel.tracks` hands out the same array until what it is made from changes, so the comparison is free. Genre and the compilation mark are columns of their own in `tracks`, added when an older library opens and read once in the background (`detailsBacklog`, `settleDetails`).

Holding the center (0.6 s in `WheelView`) or a row sends `.hold`. On a song, an album, the shelf or Now Playing the reducer opens `.songMenu` or `.albumMenu`; lists the app fills are handled in `holdOnAppPage`. The menu offers Play Next, On-The-Go, Start a Mix, Add to Playlist, Remove from Playlist, Mark as Played or Finished, and Delete from iPhone. Start a Mix is `similarSongs` in `Similar.swift`, made from what the library knows, with nothing sent. The listener's playlists and On-The-Go are `UserPlaylists`, in `playlists.json`. `LibraryStore.delete` removes a song's row, cover and file, row first; `recover` clears a file in `owned/` that no row refers to.

Episodes keep their place in `episodes.json` (`ResumePoints`): noted every five seconds and at every change, used when an episode starts again, and marked played at its end. A book is marked finished in its bookmark. After a pause both go on a little before where they stopped (`smartRewind` in `Spoken.swift`), unless Settings › Podcasts & Books › Smart rewind is off. The general place is saved every 15 seconds and when the app goes to the background, and a book comes back at launch where its bookmark says.

A show's page and its menu are in `PodcastPages.swift`. Unsubscribing leaves the episodes on the phone; Remove Podcast takes the subscription, the episodes, the cover and the login. Shows are told apart by their feed, not by their name. `latestEpisodes` and `episodesToFetch` in `Spoken.swift` say what Latest Episodes lists and what Auto-download fetches. An episode nobody pressed for waits for a connection that is not mobile data.

`Pages.swift` holds the rows of the pages the app fills itself: Accounts, Advanced and Storage among them. `Storage.swift` in the package says what takes up the phone, the largest first, and what could go: heard episodes, finished books and second copies. A second copy (`spareCopies`) is a song with the same title, artist and album that is as many bytes long, or that plays as long to within 2 seconds.

## Sound

`Equalizer.swift` in the package has the settings of Settings › Sound › EQ, each ten bands of `Biquad` filters, and turns the whole down first by the most a setting raises anything, so nothing clips. `EqualizerTap` in `SoundShaping.swift` runs it inside `AVPlayer` with an audio tap. With EQ off there is no tap. It does not reach Apple Music, which another process plays.

Sound Check measures a song's loudness (`LoudnessMeter`, ITU-R BS.1770) off the main thread before its turn, keeps it in `loudness.json` by the name of the file, which is the song's id, and turns songs over −18 LUFS down to that. Nothing is turned up. Books, episodes and streams are left alone.

`SleepTimer` in `Sleep.swift` is asked by the app at every step of the clock. The sound goes down over its last 20 seconds (`AVPlayerEngine.level`). "End of song" is the end of a chapter in a book, and makes the next song ready, paused.

## Games

The rules of Brick and Music Quiz are in `Games.swift` in the package and take their chance from a `SeededGenerator`, so a test can play a known game. `iOS/1Pod/Games.swift` draws them and runs their clocks. The quiz plays its songs with a player of its own, and `AppModel` pauses the music for it and lets it go on. Best scores are in `scores.json`.

## Outside the app

The lock screen, Control Center and the Dynamic Island are drawn by iOS from what `SystemAudio.update` hands it. That now includes the cover the LCD shows. It is told on every change of track, however the change was asked for, and `NowPlayingGate` finds when what it must be showing is no longer true: a length that became known, a stall, a late cover. A change of track holds a little background time, so the app is not put to sleep in the silence between two. A track with no cover gets the sleeve the LCD draws for it. For the track that is playing, the cover is read again from the file at full size, because the lock screen can show it across the whole display.

## Android

The Android app is a port, not a second design. `Android/core` is `Native/OnePodCore` in Kotlin, one file for each Swift file, with the same names, and its tests are the Swift tests, one for one: 133 of the 140, the rest being the iTunes library's, replaced by tests for the phone's library. `Android/app` is `iOS/1Pod` in Compose, one file for each Swift file. `AVPlayerEngine` became `MediaEngine` and `AppleLibrary` became `PhoneLibrary`; everything else keeps its name, and a parameter is named after its Swift argument label, so the two can be read side by side.

Where Foundation and Kotlin disagree, the core does what Foundation does, because the tests say so. `standardCompare` is `localizedStandardCompare`, `queryString` encodes query items as URLComponents does (a "+" stays a "+"), and trimming uses Foundation's set of spaces, which is not Kotlin's `trim()`. Each port was checked against the Swift package on tens of thousands of generated cases before the tests were ported, which is why the ported tests found nothing to fix.

The core stays plain JVM, so its tests run on the Mac. Two things it needs come from the platform. Pictures are an interface (`Pictures`) the app fills with Android's `ImageDecoder`; the tests use javax.imageio. SQLite is androidx.sqlite's bundled driver, which ships its own SQLite on Android and on the JVM alike, as the iPhone app compiles its own.

Playback runs in a Media3 `MediaSessionService`, so it goes on with the screen off. The service's player is a `ForwardingSimpleBasePlayer` that does nothing on its own: play, pause, next, previous and seek from the notification, a headset or a car become the core's `SessionCommand`s, and the app's own queue answers them, as `MPRemoteCommandCenter` does on the iPhone. No queue is published: with one, Bluetooth logged hundreds of "waiting for metadata" timeouts, which a car shows as late titles. Audio focus is asked for when sound starts, not when the app opens, or opening 1Pod would stop another app's music. Unplugged headphones arrive as `ACTION_AUDIO_BECOMING_NOISY`.

The sound itself differs from the iPhone's in three places. The equalizer is one step in the player's own sound (`EqualizerProcessor`), not a tap on each song, so it is there for streams and stations too, and songs follow each other without a gap with it on. The next song is a second item in the player's playlist for the last eight seconds, asked for again at every step of the clock; `MediaEngine.load` finds it playing already when it is the one that was chosen. And AIFF is read by the app (`Aiff.kt`), for the player, Music Quiz and Sound Check, because neither Android nor Media3 has a reader for it.

The phone's own music library is read from the media store after the listener connects it, which is when the permission is asked for. Its songs have `phone-` ids and its books `phone-book-`; `PlaybackController` plays a `content://media/` address only for those, and refuses a content address from any other provider, which could stand for network storage.

The housing's shaders are AGSL on Android 13 and up, with the Metal maths unchanged. Below 13 the finishes are colour matrices and the LCD is flat. Haptics map Core Haptics' transients onto `VibrationEffect.Composition` primitives on Android 12 and up. Gravity for the light comes from the gravity sensor, fed to `TiltFilter` at 60 a second whatever the sensor's rate, because the filter's constants count samples.

`PageClock` counts on `System.nanoTime`. It once started at `Long.MIN_VALUE`, and `arrives - now` overflowed into a wait of centuries: everything that waits for a page to settle waited for ever.

Nextcloud lists a folder with WebDAV's PROPFIND, which `HttpURLConnection` refuses. `Requests.setMethod` puts the method into the connection's `method` field, and into the HTTP connection inside an HTTPS one. When it does not take, the request is not sent.

## File ownership

Wheel and interaction owns `Native/OnePodCore/Sources/OnePodCore/WheelGesture.swift`, `iOS/1Pod/WheelView.swift`, `iOS/1Pod/Haptics.swift`, and the wheel tests in `WheelAndTagTests.swift`.

Local library and audio owns `LibraryStore.swift`, `Files.swift`, `SQL.swift`, `TagReader.swift`, `PlaybackController.swift`, `DemoCatalog.swift`, `iOS/1Pod/AVPlayerEngine.swift`, `iOS/1Pod/SystemAudio.swift`, and the import methods on `iOS/1Pod/AppModel.swift`. Tests are `LibraryStoreTests.swift` and the playback cases in `NavigationPlaybackTests.swift`.

Design fidelity owns `iOS/1Pod/Theme.swift`, `DeviceView.swift`, `LibraryView.swift`, and `RootView.swift`. Read `Design/` and `Figma/`. Leave the exported SVG files in place.

Release verification owns `Scripts/verify.sh` and new tests. Record the device, OS, and Xcode version next to any hardware result.

These files are shared. Agree before editing them.

- `Native/OnePodCore/Sources/OnePodCore/Model.swift`
- `Native/OnePodCore/Sources/OnePodCore/Navigation.swift`
- `Native/OnePodCore/Package.swift`
- `iOS/project.yml`
- `iOS/1Pod.xcodeproj/project.pbxproj`
- `iOS/1Pod/OnePodApp.swift`

## Commands

From the repository root:

```
python3 Source/build.py
```

```
cd Native/OnePodCore && swift test
```

```
swiftc -parse iOS/1Pod/*.swift
```

`Scripts/verify.sh` rebuilds the browser player in a temporary copy, runs `swift test`, and fails if `WKWebView` appears under `iOS/1Pod`.

On a Mac, open `iOS/1Pod.xcodeproj` and run the 1Pod scheme. From `iOS/`, `xcodegen generate` rebuilds that project from `project.yml`. Paths in the checked-in project are relative to `iOS/`. The bundle identifier is `org.newp3.player`.

## Checks that still need a Mac or a device

This environment ran the package tests and parsed the app sources. It did not compile against the iOS SDK, launch Simulator, or play audio through `AVPlayer`. Still to run on a Mac or a phone: signing, a simulator build, owned MP3 and FLAC playback through `AVPlayer`, the audio session, lock-screen commands, headphone unplug, a call interruption, UIKit haptics, the document picker, and VoiceOver. The design sizes 440 by 956, 402 by 874, and 390 by 844 were not measured here.
