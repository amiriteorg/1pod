# Native playback architecture

The iPhone product is a SwiftUI app. Playback, the library index, and navigation live in the Swift package `OnePodCore`. Apple frameworks stay in `iOS/1Pod` and call that package. The browser player in `Source/` is the desktop target and is unchanged.

## Data

`TrackID` is a non-empty string that contains no slash. Demo tracks use the ids `orbit`, `glass`, and `drift`. An owned track gets a UUID when the import commits, and that id stays the same after the app restarts.

`CollectionKind` is `demo` or `owned`. Demo rows are kept in `DemoCatalog` and are not inserted into SQLite. Owned rows live in `Application Support/1Pod/index.sqlite`.

The duplicate fingerprint is the relative path, the byte length, and the modification time in milliseconds. A second import with the same fingerprint returns the existing id. A different modification time creates a new track. The browser uses the same three fields. It still stores copies in the IndexedDB database `newp3-files` and preferences under the `newp3.` localStorage prefix. Those keys are unchanged, so this milestone does not migrate a browser collection.

Import copies bytes to `incoming/<id>.partial`, inserts the row while that partial name is set, renames the file to `owned/<id>.<extension>`, then clears the partial. `recover()` finishes a rename that stopped halfway and deletes a partial that never received a row. A second `recover()` leaves the catalog as it is. If the owned file later disappears, the row and the id remain and `available` is false.

`PlaybackCheckpoint` stores the collection, the track id, the position, and whether audio was playing. A cold launch loads that track at that position and leaves the engine paused. `wasPlaying` stays true so the next play resumes it. Starting audio on a cold launch still needs a user action.

The navigation state is a `Page` plus a back stack, the active collection, and the selected id. `reduce` is a pure function. Library, import, album, and Now Playing are pages in that function. The wheel uses 24 stops. One stop seeks two seconds on Now Playing. A move that stays on the same menu row produces no haptic.

## Shape

`OnePodCore` has no UIKit import. The iOS target adapts it.

- `AVPlayerEngine` plays a file URL.
- `SystemAudio` sets `AVAudioSession` category `.playback`, maps `MPRemoteCommandCenter`, and writes `MPNowPlayingInfoCenter`.
- `UIKitHaptics` maps `HapticCue.selection` to selection feedback and `HapticCue.centerPress` to a medium impact.
- The document picker copies the security-scoped file into a temporary file, then `LibraryStore` commits that temporary file into Application Support.

A second shape would have put SwiftData and `AVAudioEngine` in the app target, or would have kept loading `1Pod-Player.html`. SwiftData and `AVAudioEngine` cannot run on this machine. The HTML shell is the previous product target, and `iOS/1Pod` no longer loads it. A later gapless engine can implement `PlaybackEngine` and replace `AVPlayerEngine` in `AppModel`. The current end-of-track behavior starts the next track, or pauses on the last track. That handoff is not a gapless measurement.

Playlists, podcasts, and the extras drawer are outside this milestone. A playlist can store the owned `TrackID` values. Those ids already survive a restart.

The files `glass.mp3` and `orbit.flac` contain an encoder string and no title. An owned import of them uses the filename. The demo collection still shows Low Orbit, Glass Hours, and Cold Inlet, matching `Source/build.py`.

`Theme.glacier` uses `#92bbaa` from the browser theme list. `design-tokens.json` has violet and smoke and no glacier token. The gold center is a stand-in until the design pass replaces it.

SQLite is the public-domain amalgamation 3.47.2, compiled as the `CSQLite` target. The running app does not open a network connection.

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
