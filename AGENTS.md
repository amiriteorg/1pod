# 1Pod

1Pod is a local click-wheel player for files the listener already owns. The iPhone app is native SwiftUI. The browser player in `Source/` is the desktop target. There is no account, catalog, or analytics.

Read `HANDOFF.md` before you change playback or the shell. It lists what has been run and what still needs a Mac.

## Repository layout

| Path | What it is |
| --- | --- |
| `Native/OnePodCore` | Swift package. Catalog, import, wheel math, navigation, playback control. No UIKit. |
| `iOS/` | SwiftUI app, `project.yml`, and `1Pod.xcodeproj`. Bundle id `org.newp3.player`. |
| `Source/` | Browser player. `python3 Source/build.py` writes `1Pod-Player.html`. |
| `Assets/` | Faceplate, mark, sleeves, and the demo recordings. |
| `Design/` and `Figma/` | Measurements and exports. Do not rewrite the SVG files. |
| `Agent-prompts/` | Briefs for later agents. |
| `Scripts/verify.sh` | Web rebuild, `swift test`, and a WKWebView search. |
| `Scripts/check-native-design.py` | Compares layout constants with the Figma exports. |
| `ARCHITECTURE.md` | Data shapes and why the modules are split this way. |

## File ownership

Wheel and interaction owns `Native/OnePodCore/Sources/OnePodCore/WheelGesture.swift`, `iOS/1Pod/WheelView.swift`, `iOS/1Pod/Haptics.swift`, and the wheel tests in `WheelAndTagTests.swift`.

Local library and audio owns `LibraryStore.swift`, `Files.swift`, `SQL.swift`, `TagReader.swift`, `PlaybackController.swift`, `DemoCatalog.swift`, `iOS/1Pod/AVPlayerEngine.swift`, `iOS/1Pod/SystemAudio.swift`, and the import methods on `iOS/1Pod/AppModel.swift`. Tests are `LibraryStoreTests.swift`, `SessionTests.swift`, and the playback cases in `NavigationPlaybackTests.swift`.

Design fidelity owns `iOS/1Pod/Theme.swift`, `DeviceView.swift`, `LibraryView.swift`, and `RootView.swift`.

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

On a Mac, open `iOS/1Pod.xcodeproj` and run the 1Pod scheme. The steps are in `HANDOFF.md`. From `iOS/`, `xcodegen generate` rebuilds the project from `project.yml`. The checked-in project uses paths relative to `iOS/`.

## Conventions

Spell the product 1Pod, with a capital P. Keep the demo collection separate from owned imports. Owned track ids are UUIDs created at commit. Demo ids stay `orbit`, `glass`, and `drift`.

The browser store stays the IndexedDB database `newp3-files` and the `newp3.` localStorage prefix. Do not rename those keys.

Imports copy through a temporary file and rename into Application Support. `recover()` must leave one catalog if a previous import stopped halfway.

## Rules

The iPhone product is native SwiftUI. Do not put a WKWebView wrapper back around `1Pod-Player.html`. `Scripts/verify.sh` fails if `WKWebView` or `import WebKit` appears under `iOS/1Pod`.

The bundle identifier is `org.newp3.player`. The display name is 1Pod. The deployment target is iOS 17.

The app is local only. Do not add a network client, analytics, or sign-in. Playback of owned files has to work with the radios off.
