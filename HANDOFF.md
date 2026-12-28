# Handoff

`main` contains the kit, the native playback milestone, and the combined wheel, shell, and library from pull request 7. Pull requests 4, 5, and 6 are closed. Continue from `main`, not from those branches.

## Status

The iOS target builds and runs. On the phone the screen is now the whole player, with the photographed housing, a metal housing, an LCD drawn through a shader, podcasts, search, smart playlists and Extras. Everything below was run on 2026-11-29 on macOS 27.2 with Xcode 27.2 (27B52) and Swift 6.4.2. Nothing has been run on a physical iPhone.

## Verified

- `cd Native/OnePodCore && swift test`: 48 tests, 0 failures.
- `Scripts/verify.sh` printed `verify_ok`. The browser player rebuilt byte-identical.
- `python3 Scripts/check-native-design.py` printed that compared values are inside tolerance. It now checks the photographed-model layout at four phone sizes instead of the Figma page layout.
- `xcodebuild` Debug for the iOS Simulator and Release for `generic/platform=iOS` with signing off: both succeeded.
- In the Simulator, an iPhone 17 Pro on iOS 27.0, driven by taps on the wheel: launch, menus and the slide between them, demo playback with the elapsed time moving, auto-advance at the end of a track, resume after relaunch, both housings and their colors, night dim, the lower position, star ratings from Now Playing, song search with the system keyboard, Playlists, Extras (Clock, Snake, the camera permission prompt), the About page, and Podcasts against the live directory: search, open a show, download an episode, play it.

On 2026-11-30, build 2: the package suite is 51 tests. In the Simulator the Nextcloud page opens, the sign-in sheet appears and refuses a plain HTTP address, and with only a podcast episode in the owned collection, Songs and Playlists are empty as they should be.

The owner ran build 1 on an iPhone 18 Pro Max and reported that the wheel slid against the case as the phone moved. Build 2 makes the player one rigid body. That fix has not been confirmed on the phone yet.

Later on 2026-11-30, for the build after 20261130.0023: the package suite is 61 tests. `EdgeCaseTests.swift` was added to break things on purpose, and it found six defects, all fixed in the same change:

- playing an id that is not in the library moved the menus to Now Playing with nothing to play
- a feed could name a `file:` address as an episode's audio
- an empty file was imported as a track
- Today's Mix crashed on a play count near the top of `Int64`
- one non-finite motion sample froze the light for good
- opening a screen that was already open stacked a second copy of it

In the Simulator, on the same iPhone 17 Pro: Settings › Haptic strength steps Medium, Strong, Light. A Waveform episode downloaded by an earlier build, which used to read "Unknown artist", shows its episode title, MKBHD and the show's name on Now Playing, with the show's cover. Touching a search result opens it. Before this it typed a letter whenever the key strip had the wheel.

1pod.app is live since 2026-11-30, served by Cloudflare from `Site/` as the Worker `1pod-site` with static assets only. `/`, `/privacy`, `/support` and `/credits` answer 200, an unknown address answers 404 with the site's own page, and the served pages hold no script and no reference to another site. The source and mirror links are left out of the menu until the repositories are public. The owner turned on Email Routing for 1pod.app, and the domain has Cloudflare's mail records. Nobody has sent a test message to `hello@1pod.app` or `privacy@1pod.app` yet.

Version 1.0 is on the App Store since 2026-12-01, read that day from the public listing in the United States, the United Kingdom, Germany and Sweden: https://apps.apple.com/app/id6840780346. 1pod.app has an App Store row at the top of its menu since the same day, and the page served is the one in `Site/`. The project is version 1.1 from then on, and build 1.1 (20261201.2128) is waiting for App Review since that evening. `Release/TestFlight.md` has the state and what is left.

On 2026-11-30 the owner reported from the phone that adding ten or more FLAC files of about 100 MB took too long and stopped the app. The cause was in the copy. Every picked file was copied twice, on the main thread, and each megabyte read stayed in memory until the whole selection was done. The same change fixes four more reports: covers missing for some songs, Online lookup finding covers only sometimes, Unplayed not changing, and long names being cut off. The package suite is 76 tests. Four of the new ones failed against the old code: the copy held 94 MB of a 96 MB file, 54 of 60 songs lost their cover to the 8 MB limit, a cover labelled `image/jpg` was refused, and Unplayed stopped at 50.

In the Simulator, an iPhone 17 Pro Max on iOS 27.0, with twelve FLAC files of 100 MB each picked as one folder:

| | build 20261130.0132 | this change |
| --- | --- | --- |
| peak memory (`vmmap`, physical footprint) | 2.3 GB | 45 MB |
| time until all twelve were in the library | 5.5 s | 3.7 s |
| the player during the import | frozen | in use, with "Adding 3 of 12" on the LCD |
| covers kept | 6 of 12: the embedded six | 12 of 12: six embedded, six from `folder.jpg` |

Picking the same folder a second time answered "12 already in your collection" without copying anything. Installed over a library made by the old build, the new build opened it with all twelve tracks and their covers.

Also seen in the Simulator on the same phone: a highlighted row with a long name waits a second and slides, and so do the three lines on Now Playing. A row pressed while it is sliding leaves without jumping back to its start. The two titles in the title bar no longer cross during a page change. After two silent tracks played through, Playlists showed Unplayed at 12 of 14. Read back from the running app with the debugger, the Now Playing information handed to iOS holds a cover, the album, and the track's place in its list.

Online lookup was run against the live services from the Mac, with a throwaway program that uses the package's own search and parsing: nineteen Alicia Keys and Tears for Fears albums as they are commonly tagged. The old search found a cover for 9. The new one found 18. The one left over, a remix EP, is not in the database. In that run the database answered "busy" 20 times, and each was asked again.

While testing, the Simulator played about four seconds of a full-volume noise file through the Mac's speakers. The noise files were deleted and the remaining checks used silent ones.

On 2026-11-30 the owner asked for a music server they can host for the family. 1Pod now plays from Navidrome or any server that speaks the Subsonic API. It was tested against a real Navidrome 0.64.2, the macOS build from the project's release page with its checksum checked, run on 127.0.0.1 with its outbound services off, behind a short-lived local certificate the Simulator was told to trust:

- From the Mac, with the package's own code: 21 of 21 checks against the server's real replies. That includes the file arriving byte for byte, range requests answered, covers, a playlist kept in its own order, and a play reported back.
- In the Simulator, the same iPhone 17 Pro Max: a plain HTTP address is refused, a wrong password is reported as such, signing in with an address typed without https works, the sign-in survives a relaunch, and the main menu gains its Music server row. Artists, an artist's albums, Albums with covers, a playlist and an album all list. A FLAC album streams, moves on to the next song by itself, and the server counts the play. Keep on this iPhone brought an MP3 album in with names and the server's cover, and pressed again it fetched nothing. With the server unreachable, the list says so and retries, and a song says it could not play. Play works again once the server is back. Disconnect removes the row and leaves the player on the phone's own music.

The owner's first message also suggested Apple Music beside it. On 2026-11-30 the owner decided against it: 1Pod has no streaming catalog. Do not add MusicKit.

Later on 2026-11-30, after build 20261130.1200, the owner asked for playable radio stations and a better cover finder, said small visual glitches were still there, and that the lock screen did not follow the music in the background. The package suite is 105 tests. Run in the Simulator, an iPhone 17 Pro Max on iOS 27.0, and checked on the Mac as below. Not run on a phone.

In the Simulator:

- A library made by build 20261130.1200 opened, and was read again once. A folder with M4A (AAC and ALAC), AIFF, WAV, an MP3 with an APE tag and one with an unsynchronised ID3 tag came in with six titles and six covers.
- Radio, against Navidrome 0.64.2 and a silent test station: the list, a live MP3 and AAC, a station behind a .pls and one behind an .m3u, the song title changing on Now Playing, next and previous, pause and play, a dead address and one that is only HTTP, each with its message.
- In the background, read back from the running app: a song that follows on by itself, six times, and Next from the remote command, twice, each with its title, artist, album, length, cover and place in the list. Build 20261130.1200 in the same test still said the first song after Next and never had a length.
- Online lookup with MusicBrainz down: three albums with no cover each got the right one, through Wikidata, without being opened.
- Page changes: 22 recorded and no flash frames. The old build's recordings have none either, so the Simulator cannot show that fault. About one change in ten stands still for a quarter second there, in the old build too. The main thread is then waiting on the Simulator's graphics driver.

On the Mac:

- **Covers.** Files in nine formats made by ffmpeg, and eight more by mutagen in awkward shapes, were read before and after: six of the first nine gave nothing before. All give what they hold now. MusicBrainz was answering 502 and dropping connections that afternoon, so the new MusicBrainz search has been tested on replies in its format and not against the live service. Wikidata was run live: alone, it found 30 of 40 albums tagged the way people tag them. The Cover Art Archive was dropping connections too, on some sizes of an album and not others, which is why a picture is now asked for again and at other sizes.
- **Radio.** Navidrome 0.64.2's own station list was read, and AVPlayer on the Mac played a live MP3 and AAC, reported the song title, and followed the lists. Of ten real stations listed over plain HTTP, eight played over HTTPS. One host no longer exists and one has a bad certificate.
- **Page changes.** A program running the old slide in an invisible window logged the arriving page in its final place, before being moved off the side, on 25 of 25 changes. With the new one it starts off the side, or carries on from where it was when a press comes mid-slide. The work done per click was measured and is not the cause: under a millisecond for 3000 songs, but for Playlists at two.

The owner then sent a screen recording from the phone, made with build 20261130.1330: on opening Now Playing, the long track title stood in its final place over the menu while the page slid in under it. That was new in that build. Its cause, a view added to a page that is already moving, is general, and the owner asked for every page and element to be checked for it.

`Scripts/check-page-motion.py` checks a recording frame by frame: during a page change every frame must be the old page moved out by some distance and the new one in by the same, and it reports what is left over. On the owner's recording it flags the three entries to Now Playing, at the title, and passes the three leaving. On build 20261130.1330 in the Simulator it flags the same. Checking every page with it found more faults of the same family, all older than that build:

- after a touch on a row, the highlight faded in on it while the page was already leaving
- changing Position left the glass's shadow standing across the LCD while the player moved
- changing the shell material went through black instead of from one body to the other
- when the keyboard for a search came up or went down, the player came apart: the wheel crossed the housing and the screen lagged behind it

Also fixed: the last letter of a long title was cut to a stroke, and MENU from a page the app opened on slid the wrong way. When one song ran into the next, the pause mark showed for one frame, and the lock screen was told the same: AVPlayer calls a following track paused for about 20 ms, with its rate already 1.

On the build after these fixes, in an iPhone 17 Pro Max Simulator (iOS 27.0): library, music server, radio, playlists, extras, settings, search, podcasts and a podcast's own page, entered and left. The two pages are the same distance apart in every frame, 407 units of the checker's 400 wide picture. What the checker still reports was looked at as pictures and is not a fault: the clock's seconds changing, a highlight that moved before the slide began, an almost empty page it cannot place. The keyboard was raised and lowered on both bodies and in both positions. It and the player run the same curve. On the first rise after launch, while iOS loads the keyboard, the player set off about 85 ms after it, and later one or two frames after it. Not seen on a phone.

Known and left alone: after the last song of a list has ended, Play does nothing.

On 2026-12-02, for version 1.2 (macOS 27.2, Xcode 27.2 build 27B52): added on-device Apple iTunes / Music library playback (`MediaLibrary.swift` in `OnePodCore`, `iOS/1Pod/AppleLibrary.swift`, `NSAppleMusicUsageDescription` in `Info.plist`, no MusicKit and no streaming catalog). The package suite is 111 tests (0 failures), `Scripts/verify.sh` printed `verify_ok`, `Scripts/check-native-design.py` passed, and both Debug Simulator and Release `generic/platform=iOS` builds succeeded. In the Simulator (`1Pod iPhone 17 Pro Max`, iOS 27.0): `Import music › iTunes library` opens, `Connect iTunes library` presents the system Media & Apple Music prompt with our usage string, granting permission scans cleanly (reporting empty on Simulator), `Import` shows `iTunes library  On`, `Refresh library` and `Disconnect` work via the click wheel, the connected state survives relaunch, and `Settings › About` shows `1.2 (2)`.

Later on 2026-12-02, for version 1.2.1 (macOS 27.2, Xcode 27.2 build 27B52): added opt-in `Cloud & Apple Music` streaming via `MPMusicPlayerController.applicationMusicPlayer` (off by default, under `Import › iTunes library`, plus `Open Music app` shortcut because iOS provides no public API for third-party apps to download iCloud/Apple Music items offline), native audiobook support (`Audiobooks.swift` in `OnePodCore`, `.m4b` sniffing & Nero `chpl` chapter parsing in `TagReader.swift`, `AVURLAsset` chapter fallback, per-book resume bookmarks in `audiobooks.json`, `1.0×`–`2.0×` playback speed, chapter / ±30s skip, 5× seek scaling on long books, `H:MM:SS` clocks, and iTunes audiobook support), classic 1-screen Home menu (`Now Playing`, `Music`, `Audiobooks`, `Podcasts`, `[Music server]`, `Import`, `Extras`, `Settings`) with `Music` submenu and multi-album `Artist` drill-down, end-of-track Play restart, and single-row AX hit-box fix. The package suite is 118 tests (0 failures), `Scripts/verify.sh` printed `verify_ok`, `Scripts/check-native-design.py` passed, and both Debug Simulator and Release `generic/platform=iOS` builds succeeded. In the Simulator (`1Pod iPhone 17 Pro Max`, iOS 27.0): verified 7-row Home screen, `Music` submenu and multi-album `Alicia Keys` drill-down (`As I Am`, `Songs In A Minor`, `All songs`, `About this artist`), imported a silent 3-chapter `.m4b` via `Audiobooks › Add audiobook`, verified all 3 chapters (`Prologue`, `Chapter 1: Into the Fog`, `Chapter 2: The Harbor`), `BOOK` badge + `M4B · 1.5×` + active chapter on Now Playing, playback at 1.5×, Play restart at end of track, chapter skipping via Next, `Resume, 0:06` + `30%` bookmark persistence across cold relaunch, audiobook isolation from `Music › Songs`, `Import › iTunes library` `Cloud & Apple Music` toggle (`On` ↔ `Cloud` badge), single-row AX tap on `Connect iTunes library`, and `Settings › About` showing `1.2.1 (2)`.

On 2026-12-03, on the "1Pod iPhone 17 Pro Max" Simulator (iOS 27.0, macOS 27.2, Xcode 27.2 27B52), covers were checked against a local Navidrome 0.64.2 behind a TLS proxy that held every cover request back 1.5 s, as a home server reached over mobile data would. The owner plays and keeps from Navidrome. Navidrome gives each song with a picture inside it a cover id of its own (`mf-…`), and the album another (`al-…`). With build 1.2.1, playing an album's first song showed its cover 1.93 s after the tap, and each Next showed the placeholder for 1.5 s and the cover 1.8 s after the press. After this change the first song still waits for the server, and every Next shows the right cover at once. Keep on this iPhone gave a FLAC album with no picture inside it the `cover.jpg` the server holds beside it, a FLAC album with a 3000-pixel picture inside kept that picture, and an album with no art at all kept the drawn sleeve. The tag reader was run on files written by ffmpeg 9.0.2, metaflac and mutagen 1.47.0: MP3 (ID3 2.3, 2.4, APE, PNG, a UTF-16 description, an unlabelled type, "other" as the picture type), FLAC (a picture block, a picture in the Vorbis comment, after 3 MB of padding), M4A, ALAC, M4B and MP4 with `moov` first or last, Opus, WAV, AIFF and raw AAC with an ID3 tag. Each gave its cover in under 2 ms. Raw AAC without a tag was labelled MP3; that is fixed.

Later on 2026-12-03, same Simulator and Xcode, Nextcloud was run against a stand-in that answers its sign-in flow and WebDAV and logs every request: a folder of three MP3s with no picture inside and a `cover.jpg` beside them. With build 1.3 (20261203.1516), the cover beside the songs was fetched again after every relaunch, because it was kept in memory only. Now it is kept in the app's caches with the name, size and date of the picture on the server: after a relaunch it shows 1 s after pressing play with no request for it, and when the server's picture changes it is fetched once and replaces the kept one on screen. The same run showed two older faults, also fixed: the next file in the folder was downloaded twice at once when a song started, and a cover that is not square (a portrait 184 × 400 picture) was drawn twice the height of the sleeve on Now Playing, over the count and the clock. Both cover sleeves, on Now Playing and in the album view, now cut the picture to their square; row thumbnails and photos already did.

On 2026-12-04, same Simulator and Xcode, at the owner's choice, book covers are shown whole instead of cut to the square: in the Audiobooks list the whole cover sits in the middle of the thumbnail's square, and on Now Playing a tall cover takes only its own width, lined up with the count, with the title beside it; a wide one takes the full width. Music covers still fill their square. Checked with two `.m4b` files made with ffmpeg 9.0.2, one with a 276 × 600 picture inside and one with 400 × 200, added from the Nextcloud stand-in with Add this folder. That showed one more fault, fixed: books added from Nextcloud opened Songs, which leaves books out and said the collection was empty. They now open Audiobooks, as books added from Files already did.

On 2026-12-03, at the owner's request, after an audit of the 1.2 and 1.2.1 work: shuffle and repeat, lists that play as the list they were chosen from, Albums, Compilations, Genres and A–Z sorting, a song menu held from the center (Play Next, On-The-Go, playlists the listener makes, delete), and resume and played marks for podcasts and books (#24–#27). The package suite is 138 tests. In the "1Pod iPhone 17 Pro Max" Simulator (iOS 27.0, Xcode 27.2), with albums and a 40-second `.m4b` kept from a local Navidrome: Track 2 of a four-song album read 2 of 4; Shuffle Songs began at 1 of 10; Repeat One played a song again; Albums and Songs read A to Z; the song menu opened by holding the center and by holding a row; a song went to On-The-Go and to a playlist that was renamed with the keyboard; Play Next put a song second; Delete removed the song's file and took it out of its playlist; a book was marked Finished, came back at 0:24 after the app was killed there, went on from 0:24, and with Repeat One on stopped at its end as Finished. Genre and the compilation mark were read from MP3, FLAC, M4A and Opus files written by ffmpeg and mutagen.

Later on 2026-12-03 the owner reported covers still coming and going on build 1.3 (20261203.1412). Against a local Navidrome with 300 albums and every cover held back 0.5 s, in the same Simulator: opening the server's Albums sent 300 cover requests, one for every album, though eight rows show; they took 26 s to drain, and a cover for Now Playing waited behind them. The rows were all made at once and each asked for its cover, which predates 1.3. Then, with the list still, the app ran at 800 to 1,000% CPU: covers decoded off the main thread since 1.3 drew the page again when they arrived, the page asked for 300 covers that do not fit the memory kept for them, and each one let go was read and decoded again, without end. After the fix: opening Albums sends 8 requests, the app idles at 4 to 24%, scrolling sends only what passes on screen, a song played straight after showed its cover 1.4 s after the tap (0.5 s of it the server), and covers that failed while the server was unreachable came back by themselves once it answered.

On 2026-12-04 (macOS 27.2, Xcode 27.2 27B52), for the owner's question of why albums show songs more than once, three causes are fixed on both platforms. Navidrome 0.64.2 makes one album of every copy it finds: an album kept as two MP3 copies in different folders and one FLAC copy answered `getAlbum` with each song three times, so the album page listed them, played them back to back, and Keep on this iPhone kept the MP3 and the FLAC. An album now lists each song once (`distinctAlbumSongs`); playlists are left as the server lists them. Import told files apart by path only, so adding a Nextcloud or Files folder and later the folder above it, or keeping from the server a song that came from Nextcloud, made a second track; `LibraryStore` now knows the file by its size and tagged names, whatever its path. And the music menus list a song held twice, as two files or as a file and in the iTunes library (the phone's own library on Android), once (`withoutCopies`). Copies are hidden, not deleted. Run: `swift test` (146 tests), `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`, the design check, and the Simulator build. Nothing was run in a Simulator, an emulator or on a phone.

On 2026-12-04 (macOS 27.2, Xcode 27.2 27B52, JDK 17.0.20, Gradle 9.8.1), after the duplicates, download line, mixes and lyrics work was merged, these were fixed on both platforms unless marked: a slow Nextcloud file or station list that lands late no longer takes over playback, nor does an episode still downloading; signing out of Nextcloud or the music server stops listings, fetches and cover fetches, lets go of whatever still arrives, and puts away a loaded Nextcloud song; files kept for playing are named by account and path; Nextcloud paths use the account's id from `ocs/v1.php/cloud/user`, not the login name; a song that cannot play no longer replaces the queue; Apple Music runs follow Repeat One, Play Next and a new shuffle (iOS); a library song whose id changes while it plays goes on; a headphone play/pause press no longer taps or clicks; a library that cannot be opened is said so and nothing is added to the empty one standing in; linked folders are checked off the main thread at start (Android); Add this folder copies a file the player is using; deleting a song deletes its hidden copies; plays and stars on a hidden copy count for the listed song. Run: `swift test`, the design check, the Simulator build, and `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`. Nothing was run in a Simulator, an emulator or on a phone. The Apple Music queue, the iTunes id change and the start ticket have no test that can run off a device.

On 2026-12-06 (macOS 27.2, Xcode 27.2 27B52, watchOS 27.2 Simulator runtime 24S118), the Apple Watch player, at the owner's request: a watchOS app inside the iPhone app, drawn in code, chosen in Settings › Labs › Apple Watch. Run: `swift test` (195 tests), `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug` (274 tests), `Scripts/verify.sh`, the design check, the Simulator build of the iPhone app with the watch app embedded (its Info.plist has `WKApplication`, `WKCompanionAppBundleIdentifier` `app.1pod.player`, `UIBackgroundModes` `audio` (App Store Connect refused `WKBackgroundModes` `audio` at upload: on watchOS that key only takes watch modes such as `workout-processing`), and the same 1.3 version), and `xcodebuild test -scheme "1Pod Watch"` on a paired "1Pod Watch 46mm" Simulator (Series 11, watchOS 27.2) with "1Pod iPhone 17 Pro Max": both UI tests pass. They tap the drawn player: the volume keys step it, the switch goes round and Off stops the pad, the center plays the first song, Next moves to another and the center pauses. The second test failed until the song shown became a value the screen watches; a skip had not been told to VoiceOver. On the phone, Labs listed Apple Watch, a press chose Today's Mix, and the watch received its 25 ids and the violet of the iPhone's shell in its application context. The phone then queued 25 file transfers, but the Simulator never delivers them: Apple's documentation says `session(_:didReceive:)` is not called in Simulator. Songs were copied into the watch app's folder by hand to test playback. watchOS keeps the time at the top of the screen over any app, so the player sits below it. Mac renders of the drawing at 40, 46 and 49 mm, and in every finish, were looked at.

Later on 2026-12-06, at the owner's word ("the same aesthetic/realism as the main 1pod classic model"), the watch player's front became a photograph: a CC0 photograph of a yellow one from Wikimedia Commons, straightened and finished in every colour by `Scripts/make-watch-face.py`, since SwiftUI's shaders (`colorEffect`, `ShaderLibrary`) are not available on watchOS. Following the owner's notes on the screenshots, the ring is now centered (the first version measured its outer edge on the shadow beyond it, which left a white halo), the face is at full resolution, the black player's ring keeps its light with solid white symbols, the status light and the volume gauge are gone (they cannot be seen from the front), and the two steel parts on top are drawn sharp. Run again: the watch UI tests (both pass, on the new places), the iPhone build with the watch app for the Simulator and for `generic/platform=iOS`, `swift test` (195), the verify script and the design check.

Then, at the owner's questions about presses and the steel parts: presses follow the finger (down on touch, acting on lift), the ring tips and the center sinks under the light of the photograph, and each was looked at held down with `-OnePodHold` in the watch Simulator. The two steel parts are the same size, about 0.09 of the width, as the photograph from above and the straight-on drawing show (the knob had been made smaller from a blurred spot on the front photograph), shaded smoothly with a crisp, pixel-aligned outline. The watch UI tests pass with the new touch handling, and the release build carries no trace of the debug hold.

Then, for "everything should be of the same sharp high resolution image style": the steel parts are no longer drawn in SwiftUI but made by `make-watch-face.py` in the same picture as the face (highly polished, as the owner corrected), and the watch resamples the face and the parts to its exact pixels with the same filter (`Pixels`). Looked at on the watch Simulator, resting and with the button held.

Then, from the owner's reference drawing of the player family (lower right): the two steel parts stand 0.0095 of the width (the drawing has 0.008; 0.026 had them sticking out), sit at 0.598 and 0.823, are shaded mirror-polished as the drawing shades them, and the silver player has a black ring with white symbols, as the drawing and a photograph of a real silver one show. Compared side by side with the drawing; watch UI tests, both builds, `swift test`, verify and the design check pass.

Then, at the owner's word: the photographed player's wear is gone (dust, scratches and worn spots), with the aluminium's grain made new and even; the white rings are a touch whiter; and after trying gloss, the owner settled the black ring as "same texture as the white just black": the white ring's plastic darkened evenly, with white symbols.

Then, at "crisp and clean, these are apple products": a fault was found and fixed (the search for printed symbols took the plastic beside the white ring's reflection for print, leaving grey dashes on the black ring's lower right), and the print is now drawn as exact shapes rather than taken from the photograph, compared with the owner's photograph of a real silver one.

Then, at "test motion/button pressing, the metal button, and the metal slider, and make sure that you can easily transfer albums/playlists, etc", "and audiobooks/podcasts ofc": what goes on the watch is now chosen where the music is (Add to Apple Watch in song and album menus and on playlist, mix, book and show pages), each choice a named list on the watch, chosen there by holding the button on top. In the "1Pod iPhone 17 Pro Max" Simulator, driven by the device tools: a song from Now Playing's menu, the album Late Set from Albums, Most Played from Playlists, the book Songs In A Minor from Audiobooks, and the show Quiet Hours (seeded locally at a `.example` address, then removed) were each put on the watch, and the watch's application context held them as five named lists of 1, 6, 6, 6 and 2; the Labs page showed 20 files, 2.3 MB, and taking the song off left its file on the watch, as Most Played holds it. The files were copied to the watch Simulator by hand, as it delivers none. On the watch Simulator four UI tests pass: the volume keys and the switch, play and skip, every part held in turn (recorded: each side of the ring tips, the center sinks, the button on top goes into the case, the knob slides through its three places), and choosing a list by holding the button on top. Run again: `swift test`, the Kotlin tests (277), lint (0 errors), the Android build, the iPhone build with the watch app for the Simulator and for `generic/platform=iOS`, verify and the design check.

On 2026-12-26 (macOS 27.4, Xcode 27.2, Swift 6.4.2), a pass over the whole project, on `feat/deep-dive`. Each fault was first shown by a failing test or in a Simulator; the commits say what each was. New on the iPhone: a fast wheel with letters, the sleep timer, Brick, Music Quiz, the equalizer, Sound Check, search on the music server, no gap between songs, and a play queue that outlives the app. Run: `swift test` (256 tests), `Scripts/verify.sh`, the design check, Simulator builds of the iPhone and the watch app, the five watch UI tests with songs on the watch, and `Android/core`'s tests (270) with the Kotlin plugin alone, as this Mac had no Android SDK then. In the Simulator ("1Pod iPhone 17 Pro", iOS 27.0) with 900 made songs: every new page and both games, a 15-minute sleep timer to its end, "End of song", an album and a shuffled list going on after a relaunch, and the search against a stand-in for a music server on HTTPS. The gap between songs and the ends of songs were measured on the Mac with the app's own `AVPlayerEngine`, built for Catalyst: 0.0 ms where it was 126 to 170, and a new song played at each of 90 moments around the end of the one before. The equalizer and the loudness meter were measured on files, and agree with their own formulas and with ffmpeg's `ebur128` within 0.1.

Nothing of it was heard or run on a phone. Not seen at all: calls and other apps taking the sound, the wheel when the system takes a touch away, the camera's zoom, the watch's new handling of calls and headphones, and how fades and the equalizer sound.

On 2026-12-28 (macOS 27.4), at the owner's request, on `feat/more-content`: more to listen to, more to sign in to, and a way to remove everything again. New on the iPhone: Radio, free audiobooks from LibriVox and free music from the Internet Archive, Add from a link, private podcasts, Jellyfin and Plex beside Navidrome, Audiobookshelf with the place in a book kept in step, the 1Pod folder in Files, M3U and OPML, Latest Episodes, Auto-download, Remove when heard, Smart rewind, Start a Mix, Remove Podcast and Settings › Storage. Settings is in groups now: Sound, Look, Podcasts & Books, Accounts, Storage and Advanced. Labs is gone, and Lyrics and Apple Watch are under Advanced. Run: `Scripts/verify.sh` (290 tests, 0 failures), the design check and Simulator builds. Android has the same; what was seen there is under Android below.

In the Simulator ("1Pod iPhone 17 Pro", iOS 27.0), against the live services where there is one:

- LibriVox: a search, and a book downloaded, stopped, finished, played and deleted. An album of 12 songs from the Internet Archive, streamed and then downloaded.
- Radio: the lists, the search, keeping a station and letting it go, a plain stream, an HLS station and one added by the address of its `.pls`. Two stations did not play: DR P3, whose stream was broken, and BBC Radio 1 Dance, probably because it plays only in the UK. 1Pod said so.
- Podcasts: one added by its site's address and one by an Apple Podcasts link, a site without a feed refused, Latest Episodes, Auto-download at Newest, Remove when heard, Unsubscribe and Remove Podcast. A private podcast was run against a local stand-in: a wrong and a right password, a relaunch, and the feed and the file fetched with the login.
- Jellyfin's public demo server: sign-in, browsing, playing, keeping, a relaunch and Sign Out. Audiobookshelf's public demo: sign-in, a book of 26 files downloaded, its place kept in step, and Sign Out.
- Plex against a real Plex Media Server in a local container, behind HTTPS, let in by a temporary hook in place of the sign-in: artists, albums, covers, streaming, a played song reported, keeping and search. Plex's real sign-in page opens in Safari. Nobody has signed in with a real Plex account.
- Songs, an M3U and an OPML put in the 1Pod folder. A song and an M3U opened by their address, and the exported OPML opened in 1Pod again.
- Storage and its deletes, every group of Settings, Start a Mix, and the empty pages of a fresh install, from which the center opens Import.

- After a review of the branch, fifteen faults were fixed, on each platform that had them. The rules in the core have tests that failed first; what is in the iPhone app alone was checked in the Simulator. Seen in the Simulator afterwards, against a stand-in Audiobookshelf whose clock was two hours off: a newer place on the server taken and not overwritten, a place of 1Pod's own sent, a book finished elsewhere, a key renewed in the middle of a download, a redirect to another host not followed, a download stopped by signing out, and places in step again for the same account and not for another. Also: an M3U whose songs came later, a file still being copied into the folder left alone until it was whole, a private podcast asking for its login again after it was let go, and Storage's second copies with an MP3, a live take and a FLAC of one song.

Nothing of it was run on a phone.

## On the owner's phone

On 2026-11-30 the owner used the TestFlight builds on an iPhone 18 Pro Max through the night and reported this. They did not name the build or the iOS version.

- The haptics feel right.
- The Extras work. Snake is hard.
- Podcast search works.
- Importing songs and a folder of music works.

Snake was hard for a reason. It took one turn per move and dropped a second one, so a quick U-turn beside a wall lost its second half. A second turn now waits for the next move. The pace also starts at 0.22 seconds a move instead of 0.17, and stops at 0.11 instead of 0.07. `SnakeGame` has no test target, so this was checked by compiling the struct on its own with a small test that failed before the change and passes after. It has not been played on a phone since.

## Not verified

Nobody has run or reported on these.

- whether the wheel now stays fixed to the case as the phone tilts, which was the complaint about build 1
- each of the three haptic strengths, the click sound over music, and device motion driving the light
- the camera by name: the owner said the Extras work without saying which
- the lock screen and Now Playing controls, route changes, interruptions
- how the cover looks on the lock screen, in Control Center and in the Dynamic Island: the Simulator does not draw those for an app's audio
- the large import on the phone itself: the memory and the copy were measured in the Simulator, where storage is the Mac's
- reading covers back out of a large library on the first launch of this version, and how long that takes
- Online lookup inside the app. The search was run from the Mac, not through the app's own queue and retries
- radio on a phone, a station's title on its lock screen, and a connection that is lost
- whether the page changes look right on a phone, where the fault was seen
- how long the second reading of a large older library takes
- the music server on a phone, over the internet or Tailscale, and against any server other than Navidrome 0.64.2 and Jellyfin's public demo
- signing in with a real Plex account, and playing from a server found that way or through Plex's relay
- Auto-download on a phone: over days, and that it leaves mobile data alone
- private podcasts from a real service, and an Audiobookshelf of the listener's own
- the 1Pod folder in Files filled from a computer, and files opened with 1Pod from another app's menu
- the Apple Watch player on a real watch, item by item. On 2026-12-06 the owner tried it on their own iPhone and Apple Watch and reported that it works, songs copied from the iPhone included (device, OS and Xcode versions not recorded). Not reported one by one: how long 100 songs take, playback to AirPods and on the speaker, the long-form audio session's headphone prompt, playing on with the wrist down, the button saying a title over music, the crown, and the pad working the iPhone when the watch has no songs
- Settings › Advanced › Lyrics on either phone and against a real Lyrica server: the sheet, the center stepping from stars to lyrics and back, timed lines following the song, the wheel scrolling, and a change of song while the lyrics are up. Addresses and parsing are unit-tested on both platforms, and the Android `LyricsServer` against a local stand-in; the iPhone's `LyricsServer` has only been built
- `Server/compose.yaml` running: it was only validated with `docker compose config`
- playback after the originals are moved
- downloading a podcast episode, playing it offline, and its name on Now Playing on the phone
- Online lookup for covers and artist details against the live services (parsing is unit-tested)
- Nextcloud against a real server: sign-in, listing, playing a file, adding a folder (addresses and parsing are unit-tested)
- VoiceOver and a hardware keyboard
- frame rate of the shader passes on older phones
- iTunes library playback on a physical iPhone with real synced music, audiobooks, downloaded DRM-free iTunes Store purchases (`ipod-library://` in `AVPlayer`), and opt-in `Cloud & Apple Music` streaming of undownloaded iCloud / Apple Music library tracks (`MPMusicPlayerController.applicationMusicPlayer`, background queue advance, and `Open Music app`) — the iOS Simulator has no synced or iCloud media library

## Known gaps

- A radio station that is only offered over plain HTTP does not play. Allowing it needs an exception to App Transport Security. The owner was asked on 2026-11-30 and decided to leave it off.
- A song with no album tag and no album folder is not looked up online. Finding it would mean sending its title, which the privacy policy says is not sent.
- Search in the main menu searches the phone's own collection. A music server has its own Search, on its page.
- With the equalizer on, the pause between two songs stays (0.5 s on a Mac, as before it was made gapless). Apple's audio tap makes the player start afresh for each item.
- Sound Check leaves songs streamed from a music server as they are, and the equalizer does not reach Apple Music.
- A podcast download stops when the phone is locked long enough for iOS to rest the app. It needs a background `URLSession`.
- Apple Music paused from outside 1Pod can still show as playing. It needs a phone with a library to see.
- Signing out of Plex forgets its key on the phone and does not tell Plex, so the key stays valid until it is removed in the Plex account.
- The place in a book from Audiobookshelf is kept in step for the eight heard last when the app is opened. Older ones are when they are next opened.
- Holding the center on a music server page or a Nextcloud folder does nothing: those songs are not kept, so they cannot be put in a playlist, and Play Next is not offered for them.
- Episode resume and played marks are unit-tested and wired like books, but no episode was played in the Simulator.
- An album of a compilation whose songs have no album artist is still split into one album per artist, on the shelf and under Compilations.
- A server song that was playing is not restored after the app restarts.
- Covers are kept one a track, not one an album, so an album of twelve songs holds twelve copies of its cover.
- Songs the library already holds twice stay on the phone: the menus list one copy and hide the others. Deleting the song from its menu removes every copy that is the app's own file; there is no way to remove only the hidden ones.
- The Album Shelf sorts and groups the whole library every time it is drawn. On an M3 Pro that takes 1 ms for 5,000 songs and 4 ms for 20,000. With the iTunes library joined in, a library can be that large.
- Nextcloud was run only against a stand-in (its sign-in flow and WebDAV, served by a small script), never against a real Nextcloud server. iTunes library covers off the main thread, and the fallback to the picture inside the file, are not run on a phone with a real library: the Simulator has none.
- There is no Live Activity and no widget. The Dynamic Island shows what iOS draws for any app that plays audio.
- A file played from Nextcloud is fetched whole before it starts. It is not streamed in pieces.
- Next and previous in a Nextcloud folder only reach files already fetched. The app fetches one file ahead.
- The Figma screens in `Figma/` still show the earlier page layout with tabs. They no longer match the iPhone app.
- Landscape was removed. The player is portrait only.
- The wheel has 24 steps to a turn. The hardware it imitates had about four times that.
- On Now Playing the wheel seeks. On the hardware it set the volume, and the center stepped to seek.
- Settings › Look › App icon offers sixteen icons. Nine of them are the wheel, in the colors of the shells and the wheel. The icon does not follow the shell by itself: iOS shows a notice every time an icon changes, so it would come up at every step through the colors. The default is the boot wordmark. The owner has not settled on the one for launch.
- The clear finishes turn the hue of the whole photograph, so the copper cables change color with the plastic. In Rose they come out olive.
- A search page's wheel handling lives in `AppModel`, not in the package, so it has no unit test. The touched-result fix was checked in the Simulator only.
- `Release/TestFlight.md` lists what still has to be done by hand before an upload, and what could stop a review.

## Mac steps

These steps go from a clone to a running app.

```
git clone https://github.com/amiriteorg/1pod.git
cd 1pod
cd Native/OnePodCore && swift test
cd ../..
python3 Scripts/check-native-design.py
Scripts/verify.sh
open iOS/1Pod.xcodeproj
```

In Xcode, select the 1Pod scheme. For Simulator, pick an iPhone and press Run. The deployment target is iOS 17. Demo audio is bundled from `Assets/Audio`.

For a device, connect the iPhone and trust the computer. Under Signing & Capabilities, choose your team. Leave the bundle identifier as `app.1pod.player`. Press Run. If the checked-in project will not open, install XcodeGen, run `xcodegen generate` inside `iOS/`, and open `iOS/1Pod.xcodeproj` again.

## Known risks

`AVPlayer`, the audio session, remote commands, haptics, the document picker, security-scoped bookmarks and the camera exist in `iOS/1Pod` and have not been exercised on a device. A green `swift test` does not play audio.

`iOS/1Pod.xcodeproj/project.pbxproj` is written by hand and lists every source file. A new file under `iOS/1Pod` has to be added there, or the project regenerated with `xcodegen generate` from `iOS/`.

The first `swift test` compiles the vendored SQLite amalgamation and takes longer than later runs.

## Android

The Android app is on `android/core` (pull request below), in `Android/`. Everything here was run on 2026-12-04 on macOS 27.2 with JDK 17.0.20, Gradle 9.8.1, AGP 9.4.1 and Kotlin 2.4.21, on two emulators made for it: 1Pod_Pixel (Pixel 9 profile, Android 16, API 36.1, 1080×2424) and 1Pod_Audio (Pixel 8 profile, Android 16, with test music in `/sdcard/Music`). Nothing has been run on a physical Android phone.

Verified:

- `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`: core 150 tests, app 53 tests, 0 failures, lint 0 errors. The core's tests are the Swift tests, ported one for one (133 of 140; the 7 iTunes-library tests are replaced by 12 for the phone's library).
- `python3 Scripts/check-native-design.py` still passes.
- On the emulators: the boot screen and the home menu; the wheel through Music, Songs, Artists and Albums, pages sliding with their titles; a demo song playing with cover, progress, seek and stars; shuffle and repeat; settings and the place in a song surviving a kill; night dim; Extras, with the camera asked for only when opened; importing a file and a folder through the system picker, the folder's cover picked up; search typed on Gboard, the player lifting above it; Play Next, On-The-Go, a playlist made, renamed and deleted from; an audiobook at 1.5×; the phone's music library, with the permission asked only on Connect; Nextcloud and the music server against stand-ins over TLS (the test CA trusted only by an uncommitted debug config), Keep on this phone included; the notification's play, pause, next and seek reaching the app's own queue; playback going on with the screen off; a simulated call pausing and resuming; the launcher icon switch.
- The release build, shrunk by R8 (18 MB), opened, played and rated a song on 1Pod_Pixel, signed for that test with the debug key.

On Android 10 (emulator 1Pod_Android10, API 29, 2026-12-04): 1.0 did not open at all, twice over. The theme's display-cutout mode `always` is Android 11's, and Android 10 throws on it; and in the shrunk build R8 left a cast to `RuntimeShader` (Android 13) on the LCD's path. 1.0.1 fixes both. The launch test (`app/src/androidTest`, `LaunchTest`) fails on Android 10 with the old theme and passes with the new one, and passes on Android 16. `Scripts/check-android-api-guards.py` finds five unguarded calls in 1.0's APK, the crash site among them, and none in 1.0.1's. The unshrunk 1.0.1 opened, played and showed the plain fallbacks for the case and the LCD on Android 10, and Nextcloud's PROPFIND came back 207 from the stand-in there, so the reflection trick works from Android 10 to 16. The shrunk 1.0.1 was not opened on Android 10 by hand: the device tool stopped answering on that emulator ("Daemon request timed out"). It installs over 1.0 on Android 10 and 16, and opens on 16.

Not verified: the lock screen (the emulators have no screen lock), headphones unplugged, headset keys with the screen off, Bluetooth and cars, how the haptics feel and whether the click is heard, smoothness on a real GPU (the emulator renders in software), a real phone below Android 13 (the plain fallbacks were seen on the Android 10 emulator only), TalkBack, podcasts and Online lookup against the real services, radio stations, QuickTime chapter tracks (only Nero chapters are read), and a linked folder losing its permission.

On 2026-12-26 (macOS 27.4, JDK 17, the SDK's Android 16 emulator 1Pod_Pixel_9) the app got what the iPhone got that day: a fast wheel with letters, the sleep timer, Brick, Music Quiz, the equalizer, Sound Check, search on the music server, no gap between songs, a play queue that outlives the app, books and episodes that come back to their place, and server lists read again when opened later. Fixed for Android alone: AIFF files, which came in and never played (`Aiff.kt`, as neither Android nor Media3 reads them); a touch the system takes away, which counted as a press on the wheel; games that went on in the background; the camera, which stayed off after it was allowed in Settings; an old notice shown again; and a file the phone cannot play, which now says so.

- Run: core 271 tests, app 98, lint 0 errors, debug and shrunk builds, `Scripts/check-android-api-guards.py` on the shrunk one. On the emulator, `./gradlew :app:connectedDebugAndroidTest`: the launch test, five of sound (`SoundTest`) and one of the wheel (`WheelTest`). The AIFF, Sound Check and wheel tests fail with their fix taken out. Two songs of 3 s take 6.01 to 6.04 s with the second in line and 6.12 to 6.17 s without. On an emulator kept busy with eight endless loops that comparison failed once in three runs.
- Seen on the emulator with 241 made songs: the fast wheel and its letter, an AIFF song played to its end and the next after it, an album going on after a relaunch, both games and the quiz paused by leaving the app, the sleep timer on the Clock and in a song's menu, "End of song", a 15-minute sleep timer to its end with the app in the background, the equalizer's page, the camera starting on return once it was allowed outside the app, a notice not shown again when the screen was made anew, Play as a headset sends it with the app in the background (just paused, and with nothing played since it opened), and the server search against a stand-in on HTTPS. The shrunk build, signed with a debug key: Phone music, an AIFF song, an album going on after a relaunch with the equalizer still set, and a round of the quiz.
- Not seen: the camera's zoom (the virtual camera has none), how the equalizer, Sound Check and the fade sound, a real phone, and Android 10 with any of this.
- Suspected from reading, not shown and not changed: on Android 10 the search keyboard may cover the player.

On 2026-12-28 (macOS 27.4, the same emulator) the app got the additions listed for the iPhone above. What differs on Android: there is no 1Pod folder in the Files app, lists are exported through the save dialog, and the Files app does not offer `.opml` files to 1Pod, so those come in through Import. The manifest asks for `ACCESS_NETWORK_STATE`, to keep Auto-download off mobile data.

- Run: core 306 tests, app 133, 0 failures, lint 0 errors and 19 warnings, debug and shrunk builds, `Scripts/check-android-api-guards.py` on the shrunk one, and the seven tests that need an emulator. The shrunk build, signed with a debug key, opened on the emulator: a station, LibriVox's list, Jellyfin's demo (sign-in, a song streamed, an album kept), a podcast added by its feed's address, Settings and Storage.
- Seen on the emulator: Jellyfin's and Audiobookshelf's public demos (a book of 26 files among them), a private podcast with a wrong and a right password, Auto-download, an album from the Internet Archive, a LibriVox book, radio, Start a Mix, Storage, podcasts exported and imported, a `feed:` link, an MP3 opened from the Files app, and Plex against the local server by the same temporary hook. Sign in with Plex opens Plex's page in Chrome. The stand-in Audiobookshelf's cases above were seen here too, with its clock two hours the other way.
- Not seen: a file shared to 1Pod from another app's share sheet, a sign-in with a real Plex account, an update over 1.0.1, and a real phone.

Known risks: Nextcloud's folder listing sends PROPFIND by setting `HttpURLConnection`'s method field, and the one inside an HTTPS connection, by reflection. It works on Android 16; a later Android may stop it, and then listing fails rather than sending anything else. OkHttp would remove the trick, at the cost of a dependency.
