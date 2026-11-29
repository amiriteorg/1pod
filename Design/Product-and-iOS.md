# 1Pod · Product and iOS design

## The first thirty seconds

A listener has a folder of FLAC rips and a few loose MP3s. From Library, they pick the folder, open Album Shelf and turn the wheel until they recognize a sleeve. One center press opens the track list. A second starts playback. Airplane mode leaves the entire flow available for downloaded files. The first import switches the demo to the listener’s own collection.

## The front panel

Keep the shell optically clear with violet concentrated along molded edges. A black board, exposed solder, gold switch and copper flex cable give the plastic a sense of depth. Preserve an opaque LCD over the electronics. The neutral display, pale blue selection gradient, square artwork, album title and pair of elapsed/remaining clocks recreate the reference at thumb scale.

The upper status bar carries the title and playback state. LOCAL identifies the source. Use a real system-provided charge level if a battery indicator becomes necessary. The current design uses the space for source status. A filename fallback cover uses concentric grooves. Each shell finish preserves the same wheel position.

| Layer | Design decision |
| --- | --- |
| Housing | Atomic violet default, Clear smoke and Glacier presets. Keep the same physical proportions in portrait. |
| Wheel | Black and slightly textured. Opaque white transport symbols. Optional Carbon and Plum tints. |
| Selector | A clear cap exposes the gold contact. Keep the center free of text. |
| Screen | Warm LCD surface with a cooler title strip, navy-blue selection and compact left-aligned content. |
| Motion | Move one item per angular step. Preserve selection on the way back. Expose a static album shelf in reduced-motion environments. |
| Brand | Spell **1Pod** with a capital P. The standalone mark combines a click-wheel silhouette and three equalizer bars. |

## Phone layouts

The implementation sizes itself from the measured viewport and live safe-area insets. These are design and emulation sizes in logical pixels at normal scale.

| Phone | Portrait | Landscape | Portrait priority |
| --- | --- | --- | --- |
| iPhone 18 Pro Max | 440 × 956 | 956 × 440 | Scale the entire faceplate to the wider phone. Keep the wheel low and centered. |
| iPhone 17 | 402 × 874 | 874 × 402 | Preserve album art and two transport times. |
| iPhone 17e | 390 × 844 | 844 × 390 | Retain the center switch and wheel diameter. Let long menus scroll inside the LCD. |

The ambiguous “17æ” is covered by including both 17 models. The two persistent mobile views are Player and Library. Library uses regular-size text and direct import controls. A phone in landscape has the LCD at left and the wheel at right on a continuous circuit-board surface. Switching views or rotating preserves the current track and position.

**Implementation details.** The shell fits the smaller of the available width and height after safe areas, navigation and the lower finish control. Portrait LCD and wheel coordinates share a single faceplate coordinate system. Landscape sizes the ring independently. Menu rows and five wheel controls have a 44 CSS px minimum mobile hit area. The native wrapper defers the top and bottom insets to the embedded player. The wheel handles angular wraparound at the top of the circle and suppresses a generated tap after a drag.

**Verification.** Chromium checks covered six named viewport orientations, a reduced-height 390 × 680 viewport and a compact 320 × 650 viewport. The checks asserted in-bounds wheel/layout geometry, at least 44 × 44 CSS px for each of the five wheel controls and the two view buttons, and access to Library import. The inset values in the checks model conservative cutout and gesture areas. Actual insets come from the system. Playback, two-file local import, duplicate handling, local blob storage and album selection also passed. Release checks still include WebKit file selection, VoiceOver, Display Zoom, call interruption, real haptics and output-route changes on physical hardware.

Apple device specifications and touch guidance: [18 Pro Max](https://www.apple.com/iphone-18-pro/specs/), [17](https://support.apple.com/en-us/125089), [17e](https://support.apple.com/da-dk/126470), [Buttons](https://developer.apple.com/design/human-interface-guidelines/buttons).

## Native release plan

| Capability | User interaction | Implementation and release criterion |
| --- | --- | --- |
| File ownership | Import files or a folder. The import summary lists additions, duplicates and failures. | The shipped preview copies bytes into browser storage. For a production iOS library, copy via a temporary file and commit to Application Support after success. Preserve originals and recover unfinished imports. |
| Large libraries | Browse the folder tree as stored on disk, or browse tags by artist and album. | Index metadata off the UI thread in SQLite. Group compilations by album artist where available. Cache scaled covers on disk. Verify a 10,000-track fixture and make scrolling independent of total library length. |
| Linked folders | Add an external folder and select Rescan or Reconnect if access expires. | Planned native option. Use document-picker directory URLs and security-scoped bookmarks. Balance access calls. Retain unavailable entries and offer local copies for offline playback. |
| Playback and queue | Center selects. Long press on a song opens Play next, Add to playlist and File info. | The shipped player has linear transport and seek. Production adds editable Up Next, repeat, shuffle, tested gapless transitions, interruption recovery, and system remote commands. Track source format and actual output route separately. |
| Playlists | Create a named list, reorder tracks, import and export M3U8. | Store stable track IDs. Resolve relative paths from the selected folder. Show missing entries and keep their positions. |
| Podcasts | Import downloaded episodes from Files, then resume a series at the last timestamp. | Store per-episode bookmark and speed. Show an episode cover or local fallback. |
| Personal photos | Browse selected images or choose a personal cover. | Use the system picker for individual selections. Keep photo access optional. |

Apple platform references: [directory access](https://developer.apple.com/documentation/uikit/providing-access-to-directories), [audio scheduling](https://developer.apple.com/documentation/avfaudio/avaudioplayernode), [playback session](https://developer.apple.com/documentation/avfaudio/avaudiosession/category-swift.struct/playback), [remote commands](https://developer.apple.com/documentation/mediaplayer/mpremotecommandcenter).

## Optional Extras drawer

These are later design modules. The shipped prototype contains the core player and appearance settings. Extras can be enabled individually from Settings; keep the default main menu focused on music.

| Screen | What the listener sees and does |
| --- | --- |
| Snake | A two-tone LCD grid and score. Left/right rotate the current heading by 90°. Center pauses. The user’s music continues underneath. |
| Solitaire | A landscape tableau. A tap or wheel step changes the selected pile. Center selects and places a card. MENU offers Undo and Save game. |
| Identify | The user taps Listen, grants microphone access, and receives a match restricted to fingerprints of imported files. Show the file and an Open album action; offer “No local match” explicitly. This needs acoustic fingerprint matching and noise tests. |
| Clock | An offline clock and sleep timer with End of track and time presets. The timer fades playback to silence. |
| Photo Booth | A shutter button and import-to-gallery action. Request camera access when opened and offer a local preview before saving. |
| Weather | An opt-in panel with a manually chosen city, provider attribution, last-updated time and offline cached state. This optional module alone requires weather data. |
| Activity | Optional read-only daily step count after a system Health authorization request. Show an empty permission state if access is unavailable. |

**Release order.** First verify native file durability, format support, gapless playback and lock-screen controls. Then ship playlists and podcast resume. Introduce Extras as independently removable modules. The intended distribution is free, with the source and all core player functions available under MIT.
