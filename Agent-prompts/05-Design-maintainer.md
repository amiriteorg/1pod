# Design maintenance agent

Read `AGENTS.md` for the files you own. Run `python3 Scripts/check-native-design.py` after a layout change. `HANDOFF.md` says the device comparison is still open, and it comes after the release checks in `Agent-prompts/04-Release-verification.md`.

Start from the component and screen links in Figma/index.html. Use the live masters for changes shared across the phone layouts. Use the exported SVGs as geometry and appearance references when working offline. Preserve 1Pod casing and the three equalizer cutouts in the circular mark.

On Now Playing, give priority to track, artist, album and playback position. Use the screen surface for text and the transparent case for material depth. Check a very long title, unknown artist, missing cover and an empty imported library. Ensure optional click sounds have a visible or tactile counterpart. Keep hit regions aligned when the faceplate scales, especially across the camera cutout and the system gesture area.

For each changed component, inspect one instance at all three portrait widths and one landscape layout. Verify inherited styles and any instance overrides. Walk through Album Shelf → album → song, then Library → file picker → personal collection. Deliver editable master changes, updated affected screens, links to touched nodes, and a short handoff describing the exact changes required in Source/style.css or Source/player.js.
