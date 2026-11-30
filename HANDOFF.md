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

The app is version 1.0 from build 20261130.0112 on. That build is attached to the App Store listing, which is filled in but not submitted. `Release/TestFlight.md` has the state and what is left.

## Not verified

None of these have been run.

- anything on a physical iPhone, including signing
- haptics, the three haptic strengths, the click sound over music, and device motion driving the light (the Simulator has none of them)
- the camera feed and saving a photo (the Simulator has no camera)
- the lock screen and Now Playing controls, route changes, interruptions
- the document picker, folder import, and security-scoped bookmarks in the new shell
- Online lookup for covers and artist details against the live services (parsing is unit-tested)
- Nextcloud against a real server: sign-in, listing, playing a file, adding a folder (addresses and parsing are unit-tested)
- VoiceOver and a hardware keyboard
- frame rate of the shader passes on older phones

## Known gaps

- A file played from Nextcloud is fetched whole before it starts. It is not streamed in pieces.
- Next and previous in a Nextcloud folder only reach files already fetched. The app fetches one file ahead.
- The Figma screens in `Figma/` still show the earlier page layout with tabs. They no longer match the iPhone app.
- Landscape was removed. The player is portrait only.
- The wheel has 24 steps to a turn. The hardware it imitates had about four times that, with acceleration on long lists.
- On Now Playing the wheel seeks. On the hardware it set the volume, and the center stepped to seek.
- Settings › App icon offers eight icons. The default is the boot wordmark. The owner has not settled on the one for launch.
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
