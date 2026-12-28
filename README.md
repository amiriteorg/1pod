# 1Pod

A free, open-source click-wheel player for your own audio files. The transparent violet housing, matte black wheel, exposed center switch and pale LCD take their proportions from a clear-shell portable player.

## Play

Open **1Pod-Player.html** in a current desktop browser. It is self-contained and works offline. On iPhone, use the included Xcode project or serve the HTML from a static web origin and open it in Safari. The Files app can present an HTML preview with limited scripting.

Choose **Library → Add audio files** on a phone, or **Add audio files** on desktop. Choose **Add folder** to keep folder groupings when the picker supports directory selection. Importing opens your personal collection. The three bundled original samples are a separate demo collection.

Turn the wheel with your finger or mouse. MENU goes back, the clear center selects, and the lower key plays or pauses. On Now Playing, the center toggles seek mode. Turning the ring seeks in two-second steps. Previous restarts the track after three seconds of playback. On a keyboard, arrows move, Enter selects, Escape goes back, and Space plays or pauses. Album covers and menu rows also accept direct taps.

Open **MENU → Settings** to change the shell, wheel tint, LCD accent, clicks, or haptics. Browser haptics depend on the device. The native iOS app drives the Taptic Engine through Core Haptics: a tick for each wheel detent that lightens as you turn faster, and a press and release for the center. Settings › Sound › Haptic strength sets how hard they land: Light, Medium or Strong.

## Run on an iPhone

1. On a Mac, open **iOS/1Pod.xcodeproj** in Xcode, or regenerate it from **iOS/project.yml** with XcodeGen.
2. Choose the **1Pod** target. The bundle identifier is `app.1pod.player`. For a physical iPhone, select your development team in Signing & Capabilities.
3. Run the app. It is a native SwiftUI player. Demo audio is copied from `Assets/Audio`. Your imports go to Application Support.

On the phone the whole screen is the player. Settings has the housing in clear plastic or anodized metal, each in seven colors. The main menu also has Playlists built from what you play, Search across your songs, Podcasts, and Extras with a camera, a clock, a sleep timer and three games. The network is used only for what you ask of it: podcasts, internet radio, free recordings from LibriVox and the Internet Archive, links you add, the optional Online lookup for covers and artist details, and servers of your own (Navidrome, Jellyfin, Plex, Nextcloud, Audiobookshelf). `Release/PRIVACY.md` lists what each is sent.

The deployment target is iOS 17. Local agents should start at `AGENTS.md` and `HANDOFF.md`. `ARCHITECTURE.md` explains the module split. The browser player stays in `Source/`.

## Collection and formats

- MP3, FLAC and AAC in M4A were verified using original audio samples. Other accepted extensions include WAV, AIFF, AAC, Ogg and Opus. Playback depends on the browser or platform decoder and the actual codec in the container.
- The preview reads common MP3 ID3v2.3/2.4 and FLAC Vorbis metadata and embedded artwork within the first 4 MiB. Missing tags use the filename and folder. M4A and MP4A indexing walks MP4 atoms, including metadata after the audio payload. Album artist and disc/track numbers are used for grouping and sorting.
- Selected files are copied into IndexedDB when storage is available. If a write fails, a notice identifies session-only imports. Clearing site data removes stored copies. Your source files remain under your control.
- The duplicate check compares relative path, byte length and modification time. Different encodes and renamed files can coexist. The browser player makes no network requests. Neither player has analytics, an account with us, or a paid streaming catalog.

## Contents

| Path | Material |
| --- | --- |
| 1Pod-Player.html | Playable offline player |
| Design/1Pod-Interface.svg | Editable interface board with live vector labels and embedded faceplate, suitable for vector editors |
| Design/1Pod-Interface.png | High-resolution preview |
| Design/Product-and-iOS.md | Interaction design, phone sizing, release scope and engineering handoff |
| Assets | Source faceplate, mark, app icon, album sleeves and original audio samples |
| Source | UI, playback, metadata parsing and single-file builder |
| iOS | Native SwiftUI app and Xcode project |
| LICENSE | MIT license |

## Rebuild

Run `python3 Source/build.py` from the project root. The builder uses the Python standard library. Edit the template, styles, scripts or assets, rebuild, then run the HTML or the Xcode target. No package installation is required for the browser player.

The wheel has 24 angular stops per revolution. The native center button uses a medium impact, while scrolling uses selection feedback. Figma design: https://www.figma.com/design/h161nsNBGvU3IMRAhXZznD/?node-id=7-3

## iPhone and Nextcloud album folders

In the iOS build, open Library → Add folder. Choose an album or collection under On My iPhone or an enabled Files location. For Nextcloud, sign in to the Nextcloud iOS app and enable its location in Files → Browse. Select audio files individually if the provider does not offer folder selection. The picker grants access to the selection. The importer recursively reads supported recordings, requests provider content through coordinated reads, and stores local copies. Re-select a folder to pick up additions. This is manual importing; server changes and deletions are not mirrored. Offline cloud files must download before import can finish. Session-only entries are reported when persistent storage is unavailable.

Portrait scales the upper LCD to the available height independently from the circular wheel. Landscape places the screen beside the wheel. The original Figma layouts remain visual references for the shell and controls. Verify the updated layout, folder picker, large imports and tactile feedback on actual iPhones.
