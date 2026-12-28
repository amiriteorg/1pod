# 1Pod

1Pod is a local click-wheel player for files the listener already owns. The iPhone app is native SwiftUI, and on the phone the screen is the player: the photographed housing at its own proportions, a live LCD, and the wheel, on a black screen. The Android app in `Android/` is the same player in Kotlin and Compose, on a port of the same rules. The browser player in `Source/` is the desktop target. There is no account, catalog, or analytics.

Read `HANDOFF.md` before you change playback or the shell. It lists what has been run and what still needs a Mac.

## Repository layout

| Path | What it is |
| --- | --- |
| `Native/OnePodCore` | Swift package. Catalog, import, wheel math, navigation, playback control. No UIKit. |
| `iOS/` | SwiftUI app, `project.yml`, and `1Pod.xcodeproj`. Bundle id `app.1pod.player`. |
| `iOS/1PodWatch` | The Apple Watch player, watchOS 10 and up, carried inside the iPhone app (`app.1pod.player.watchkitapp`). A small clip-on player seen from the front: a CC0 photograph, finished by `Scripts/make-watch-face.py`. |
| `iOS/Shared` | What the iPhone and the watch say to each other. Both targets build it. |
| `Android/core` | Kotlin port of `Native/OnePodCore`, file for file and test for test. Plain JVM, no Android imports, so `./gradlew :core:test` runs on the Mac. |
| `Android/app` | Compose app, ported file for file from `iOS/1Pod`. Application id `app.onepod.player`: Android ids cannot start a segment with a digit. Its pictures, typeface and demo recordings are gathered from the iPhone's files at build time. |
| `Source/` | Browser player. `python3 Source/build.py` writes `1Pod-Player.html`. |
| `Assets/` | Faceplate, mark, sleeves, and the demo recordings. |
| `Design/` and `Figma/` | Measurements and exports. Do not rewrite the SVG files. |
| `Agent-prompts/` | Briefs for later agents. |
| `Scripts/verify.sh` | Web rebuild, `swift test`, and a WKWebView search. |
| `Scripts/check-native-design.py` | Compares layout constants with the Figma exports. |
| `Scripts/check-page-motion.py` | Finds what does not move with its page in a screen recording. Run by hand, needs opencv. |
| `ARCHITECTURE.md` | Data shapes and why the modules are split this way. |
| `Scripts/make-app-icon.swift` | Draws the app icons. The icons in the asset catalog are its output. |
| `Scripts/make-watch-face.py` | Makes the watch player's front, in every finish, from a CC0 photograph. Run by hand, needs Pillow and NumPy. |
| `Scripts/release.sh` | Runs the checks, archives and uploads to TestFlight. The build number is the date and time. |
| `Scripts/check-android-api-guards.py` | Reads the shrunk Android APK and fails when a call into a class newer than Android 10 is not behind a version check. The release script runs it. |
| `Scripts/release-android.sh` | Runs the Android checks, builds and signs the APK, and puts it on the site's Android page. `Release/Android.md` has the steps and where the key is. |
| `Release/` | App Store and TestFlight text, and the privacy policy. |
| `Server/` | A ready Navidrome setup and a guide, for hosting a music server for the family. |
| `Site/` | The pages for 1pod.app. Static files, no build step, no scripts, nothing loaded from other sites. `wrangler.jsonc` deploys them. |
| `CREDITS.md` | Whose photograph and typeface the app uses, and under which licenses. |

## File ownership

Wheel and interaction owns `Native/OnePodCore/Sources/OnePodCore/WheelGesture.swift`, `iOS/1Pod/WheelView.swift`, `iOS/1Pod/Haptics.swift`, and the wheel tests in `WheelAndTagTests.swift`.

Local library and audio owns `LibraryStore.swift`, `Files.swift`, `SQL.swift`, `TagReader.swift`, `PlaybackController.swift`, `DemoCatalog.swift`, `iOS/1Pod/AVPlayerEngine.swift`, `iOS/1Pod/SystemAudio.swift`, and the import methods on `iOS/1Pod/AppModel.swift`. Tests are `LibraryStoreTests.swift`, `SessionTests.swift`, and the playback cases in `NavigationPlaybackTests.swift`.

Local library and audio also owns `Podcasts.swift`, `Nextcloud.swift`, `Subsonic.swift`, `MusicServers.swift`, `Audiobookshelf.swift`, `RadioDirectory.swift`, `Archive.swift`, `Links.swift`, `Lyrics.swift`, `MediaLibrary.swift`, `Audiobooks.swift`, `Spoken.swift`, `Similar.swift`, `Storage.swift`, `Smart.swift`, `Shuffle.swift`, `Sleep.swift` and `Equalizer.swift` in the package, and `iOS/1Pod/Podcasts.swift`, `iOS/1Pod/PodcastPages.swift`, `iOS/1Pod/Nextcloud.swift`, `iOS/1Pod/MusicServer.swift`, `iOS/1Pod/BookServer.swift`, `iOS/1Pod/Radio.swift`, `iOS/1Pod/Archive.swift`, `iOS/1Pod/LinkSheet.swift`, `iOS/1Pod/Fetches.swift`, `iOS/1Pod/Keychain.swift`, `iOS/1Pod/AppleLibrary.swift`, `iOS/1Pod/Library.swift`, `iOS/1Pod/WatchLink.swift`, `iOS/1Pod/SoundShaping.swift`, `iOS/Shared/WatchProtocol.swift`, `iOS/1PodWatch/PhoneLink.swift` and `iOS/1PodWatch/ShufflePlayer.swift`. The package files only build addresses and parse replies. The app files are the only places that may send a request or read `MPMediaLibrary`.

Design fidelity owns `iOS/1Pod/Theme.swift`, `DeviceView.swift`, `LCDScreens.swift`, `Materials.swift`, `Shaders.metal`, `Pages.swift`, `Extras.swift`, `Games.swift`, `RootView.swift`, and `iOS/1PodWatch/ShuffleView.swift`.

Release verification owns `Scripts/verify.sh`, `Scripts/check-native-design.py`, and new tests. Record the device, OS, and Xcode version next to any hardware result.

Agree before editing these shared files.

- `Native/OnePodCore/Sources/OnePodCore/Model.swift`
- `Native/OnePodCore/Sources/OnePodCore/Navigation.swift`
- `Native/OnePodCore/Package.swift`
- `iOS/project.yml`
- `iOS/1Pod.xcodeproj/project.pbxproj`
- `iOS/1Pod/OnePodApp.swift`

## Build and test

From the repository root, with `swift` on `PATH`.

```
cd Native/OnePodCore && swift test
```

```
Scripts/verify.sh
```

```
python3 Scripts/check-native-design.py
```

```
python3 Source/build.py
```

`verify.sh` must print `verify_ok`. The design check must print `All compared values are inside the stated tolerances.` The browser rebuild must leave `1Pod-Player.html` byte-identical. Commit the HTML only when you intended a player change and have rebuilt it.

For Android, from `Android/`, with the Android SDK in `local.properties` or `ANDROID_HOME`:

```
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
```

What only a phone can show, the sound and the touches among it, has tests in `app/src/androidTest`, run on an emulator or phone with `./gradlew :app:connectedDebugAndroidTest`. They remove the debug build and its library from it when they are done.

The Apple Watch player's UI tests run on a watch Simulator paired with an iPhone Simulator, from `iOS/`:

```
xcodebuild test -project 1Pod.xcodeproj -scheme "1Pod Watch" -destination 'platform=watchOS Simulator,name=<watch>'
```

A change to a rule in `Native/OnePodCore` is made in `Android/core` too, with its test, and the other way round. The Kotlin keeps the Swift's names, so the two can be read side by side.

On a Mac, open `iOS/1Pod.xcodeproj` and run the 1Pod scheme. The steps are in `HANDOFF.md`. From `iOS/`, `xcodegen generate` rebuilds the project from `project.yml`. The checked-in project uses paths relative to `iOS/`.

## Conventions

Spell the product 1Pod, with a capital P. Keep the demo collection separate from owned imports. Owned track ids are UUIDs created at commit. Demo ids stay `orbit`, `glass`, and `drift`.

The browser store stays the IndexedDB database `newp3-files` and the `newp3.` localStorage prefix. Do not rename those keys.

Imports copy through a temporary file and rename into Application Support. `recover()` must leave one catalog if a previous import stopped halfway.

## Rules

The iPhone product is native SwiftUI. Do not put a WKWebView wrapper back around `1Pod-Player.html`. `Scripts/verify.sh` fails if `WKWebView` or `import WebKit` appears under `iOS/1Pod`.

The bundle identifier is `app.1pod.player`, from the project's domain 1pod.app. The display name is 1Pod. The deployment target is iOS 17.

Playback of owned files has to work with the radios off. `PlaybackController` plays file addresses, `ipod-library://` addresses for owned DRM-free tracks from the iPhone's iTunes library (`itunes-` / `itunes-book-` ids), `apple-music://` addresses only for tracks from the iPhone's library when the listener explicitly turns on `Cloud & Apple Music` (`apple-` / `apple-book-` ids, played via `MPMusicPlayerController.applicationMusicPlayer`; when such an item cannot be prepared, the system player is asked for the same song by its store id, which plays it from the Apple Music catalog, and the owner chose on 2026-12-03 to keep that), and an HTTPS address only for a track whose id says it is streamed (`server-`: a song from the music server, or a recording on the Internet Archive) or is a radio station (`radio-`). Do not add analytics, and do not add an account with us. The network is used in ten places, and only when the listener asks or has switched it on:

- Podcasts. A search sends the search text to the iTunes directory. Opening a show fetches its feed, and Latest Episodes fetches the feeds of all subscribed shows. Choosing an episode downloads it, and the file is then imported like any other owned file. Settings › Podcasts & Books › Auto-download, off by default, fetches the subscribed feeds when the app is opened and downloads each show's newest episodes, but not over mobile data or in Low Data Mode. A private feed's name and password are kept in the keychain, on the device only, and go to that feed's own host and no other; a redirect to another host is followed without them. They are dropped when the show has no subscription and no episode on the phone any more.
- Online lookup, which is off until it is switched on in Settings › Advanced. It sends artist and album names to MusicBrainz, and to Wikidata where MusicBrainz has no answer, one request a second, and fetches covers from the Cover Art Archive. Nothing else is sent: not song titles, not file names. The owner left both choices open on 2026-11-30, and these are the ones made: an open catalogue as the second source, and no song titles.
- Cloud & Apple Music, which is off until switched on under `Import › iTunes library` (added on 2026-12-02 at the owner's request). When enabled, undownloaded iCloud iTunes purchases and Apple Music library items play via iOS's built-in `MPMusicPlayerController.applicationMusicPlayer`. Apple provides no public API to download iCloud/Apple Music songs to the device for offline storage; `Open Music app` opens Apple's Music app instead.

- Nextcloud, if the listener connects their own server. Sign-in is Nextcloud's browser flow, which hands back a revocable app password. It is kept in the keychain, on the device only. HTTPS only: a plain HTTP address is refused. Once after sign-in it asks that server for the account's id, which names the folder of files and can differ from the name signed in with. Requests go to that server and nowhere else, and follow no redirect to another host.
- Lyrics, from a Lyrica server the listener runs (https://github.com/Wilooper/Lyrica). Off until it is switched on in Settings › Advanced, which asks for the server's address, checks it once at its `/health` path, and keeps it with the settings. Turning it off forgets the address and every answer kept. When the listener opens a song's lyrics on Now Playing, the song's artist and title as 1Pod shows them are sent, and nothing else, not the album. A file with an artist tag but no title tag shows its file name as its title, so that name is what is sent; a file with no artist tag is never asked about. The song after it in the list may be asked for too, and no other song ahead of time. Answers are kept in the app's caches by track id, a "none" for a day. HTTPS only, and requests go to that server and nowhere else. 1Pod ships no lyrics and names no server of its own: the only public instance linked from Lyrica's repository states no operator, terms or privacy policy. Added on 2026-12-04 at the owner's request.
- A music server of the listener's own: Navidrome or another that speaks the Subsonic API, Jellyfin, or Plex. For the Subsonic API the password is turned into its salted token and not kept. Jellyfin is sent the name and password once, and gives a token. What is kept to sign in again is in the keychain, on the device only. HTTPS only. Songs stream from it and are not kept unless the listener chooses Keep on this iPhone. What is typed on its Search page is sent to that server, and a song that counts as played is reported to it. Requests go to that server and nowhere else, but one: a radio station on the server's list is asked for directly, at its own address, when the listener tunes to it. HTTPS only, and nothing about the account goes with it. Jellyfin and Plex were added at the owner's request on 2026-12-28. Plex is the one that needs somebody else's service: signing in goes through plex.tv and Plex's own page in the browser, because Plex offers no other way. plex.tv is told 1Pod's name and a random id made for that sign-in, and with the key it gives it is asked once for the account's servers and their addresses. After that requests go to the chosen server only, which can be reached through Plex's relay when it has no other address that answers. Signing out hands the key back to Jellyfin; Plex's is only forgotten.
- Radio, added at the owner's request on 2026-12-28. The lists and the search ask Radio Browser (`all.api.radio-browser.info`), an open directory, when their page is opened. A search sends what was typed, and the row named after a country sends that country's code. A station is then asked for directly, at its own address. HTTPS only: a station with no HTTPS address is left out. Kept stations are in `radio.json`, on the phone.
- The Internet Archive (`archive.org`), added at the owner's request on 2026-12-28: LibriVox audiobooks, and the live concerts and net-label music that may be downloaded. Nothing else on it is searched, and what can only be streamed on the site or borrowed is left out. A list is asked for when its page is opened, and a search sends what was typed. A recording streams from there, or is downloaded and imported like any other owned file.
- A link the listener adds (Import › Add from a link, Podcasts › Add by address), added at the owner's request on 2026-12-28. That address is asked for once to see what it is: a podcast's feed, a page that names one, an audio file, a radio station, or a list of podcasts. A link from Apple Podcasts sends the show's number to the iTunes directory for its feed. HTTPS only: an http address is asked for over HTTPS. A link opened from another app only fills in the sheet; nothing is asked for before Add is pressed.
- The listener's own Audiobookshelf, added at the owner's request on 2026-12-28. The password is sent to that server once and not kept; the two keys it gives are in the keychain, on the device only. HTTPS only, and requests go to that server and nowhere else, with no redirect to another host followed. A book is downloaded and is then an audiobook like any other. Its place is sent to the server and read back, when it is stopped and when the app is opened or left. Signing out drops the keys and keeps `shelf.json`, which says which books came from which account by a hash of its address and user name, so the same account finds its places again and another does not. A podcast in its library opens from the show's own feed.

Anything else that would reach the network needs the owner's say first.

The Apple Watch player is not another: it uses no network. The listener puts albums, songs, playlists, mixes, On-The-Go, audiobooks and podcasts on the watch from the iPhone ("Add to Apple Watch" in a song or album menu held from the center, at the end of a playlist's, a mix's or a book's page, and in a show's menu), and Settings › Advanced › Apple Watch lists what is on it, a press taking one off. The iPhone copies their files to the paired watch with WatchConnectivity, each choice as a named list, at most 500 files and 2 GB, only files on the iPhone. Nothing chosen takes everything off the watch. With no songs on it, the watch's pad sends play, pause, next and previous to the iPhone's player and asks what it is playing, through the same link. The watch speaks song titles on the watch itself, and nothing else goes anywhere. Added on 2026-12-05 at the owner's request. The owner asked for the same realism as the iPhone's photographed player, and for only what can be seen from the front, as in a straight-on drawing of it: the front is a CC0 photograph, and the two steel parts on top are drawn. Never name it after the product it resembles, in the app or in the App Store text.

The Android app follows the same rules, with three differences. The iTunes library and Cloud & Apple Music do not exist there: the phone's own music library takes their place (Android's media store, `phone-` ids, `content://media/` addresses). It is read only after the listener connects it, which is when the app asks for permission, and it sends nothing anywhere. There is no watch player; `Shuffle.kt` keeps the watch's rules in step with the Swift core all the same. The Android product is native Kotlin and Compose: no web view.

The metal housing is someone else's photograph under CC BY 3.0. Keep the credit in `CREDITS.md` and on Settings › About. `Scripts/check-native-design.py` fails without it.

The player is drawn for portrait only. The housing photograph is never cropped or stretched to fit a phone. Whatever the phone has left over stays black. `Scripts/check-native-design.py` fails if that changes.
