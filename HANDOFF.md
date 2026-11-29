# Handoff

`main` contains the kit, the native playback milestone, and the combined wheel, shell, and library from pull request 7. Pull requests 4, 5, and 6 are closed. Continue from `main`, not from those branches.

## Status

The package tests, the browser rebuild, and the design-constant check have been run on Linux. The iOS SDK has not been compiled here. A local agent on a Mac should treat the unverified list below as the release gate from `Agent-prompts/04-Release-verification.md`, then the design pass from `Agent-prompts/05-Design-maintainer.md`.

## Verified

These commands passed on the integration branch before it merged, and the fresh-clone check after this handoff is recorded in the pull request.

- `cd Native/OnePodCore && swift test` reported 41 tests and 0 failures on Swift 6.4.3 during integration.
- `Scripts/verify.sh` printed `verify_ok`. The browser player SHA at that run was `7ca27dc9058b5848c3901fa438ce5a681daedb038783df483b4b09a0d6cb59b9`.
- `python3 Scripts/check-native-design.py` reported that compared values were inside the stated tolerances.
- `swiftc -parse iOS/1Pod/*.swift` exited 0. That parse does not typecheck Apple frameworks.

The tests cover durable import of real and fixture audio, restart recovery, duplicate fingerprints, a missing owned file that keeps its id, wheel stops and drag suppression, library to album to Now Playing, and saved shell settings. Demo tracks stay out of the SQLite index.

## Not verified

None of these have been run on this project.

- iOS SDK build
- signing
- Simulator
- AVPlayer playback of an owned MP3 and of an owned FLAC
- the audio session
- the lock screen and Now Playing controls
- route changes
- interruptions, including a call
- haptics
- the document picker
- security-scoped bookmarks
- VoiceOver
- a hardware keyboard
- the real device sizes 440 by 956, 402 by 874, and 390 by 844

`python3 Scripts/check-native-design.py` compares numbers in Swift with the Figma exports. It does not look at a running phone.

## Next steps

1. Release verification, from `Agent-prompts/04-Release-verification.md`. On a Mac with Xcode, clone a clean tree, rebuild the browser player, and confirm `1Pod-Player.html` does not change. Build the 1Pod scheme. Run it in Simulator and on a device. Cover first launch, folder import, a second import of the same files, force quit, relaunch, a full disk if you can provoke one, and a missing source file. Confirm click sounds do not cut off the music. Walk the navigation in `Figma/prototype.json` in the running app. Use one audio file that is not in `Assets/Audio`. Write down the OS, Xcode version, device, signing approach, and the result. Say when a check could not be run.
2. Design maintenance, from `Agent-prompts/05-Design-maintainer.md`. After the app runs, check a very long title, an unknown artist, a missing cover, and an empty imported library. Compare one portrait layout at each of the three widths above and one landscape layout. Walk Album Shelf to a song, then Library through the file picker into the personal collection. Keep the 1Pod spelling and the three equalizer cuts in the mark. If a screen has to change, name the node and the exact edit in `Source/style.css` or `Source/player.js`.

Playlists, podcasts, and the extras drawer stay behind those two passes.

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

For a device, connect the iPhone and trust the computer. Under Signing & Capabilities, choose your team. Leave the bundle identifier as `org.newp3.player`. Press Run. If the checked-in project will not open, install XcodeGen, run `xcodegen generate` inside `iOS/`, and open `iOS/1Pod.xcodeproj` again.

## Known risks

The Xcode project was written to match `iOS/project.yml` and has not been opened in Xcode. A Mac build is the first check that the local package path `../Native/OnePodCore` and the audio resources resolve.

`AVPlayer`, the audio session, remote commands, route changes, interruptions, haptics, the document picker, and security-scoped bookmarks exist in `iOS/1Pod` and have not been exercised on a device. A green `swift test` does not play audio.

The first `swift test` compiles the vendored SQLite amalgamation and takes longer than later runs.

Do not start from pull requests 4, 5, or 6. Their changes are already on `main` through pull request 7.
