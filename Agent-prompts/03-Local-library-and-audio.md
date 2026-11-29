# Local library and playback agent

Read `AGENTS.md` before editing. You own the library, tag, and playback files named there. `HANDOFF.md` lists the AVPlayer, session, route, and interruption checks that are still open.

Trace Source/tags.js, storage in Source/player.js, and the audio-session bridge before changing the pipeline. Build fixtures for a tagged MP3, a FLAC with embedded art, an untagged file, a multi-disc album and a damaged file. Keep original bytes and filenames intact. Preserve folder browsing when tags are absent and use a bounded artwork cache.

Implement durable native imports with a temporary destination and atomic commit. Persist stable IDs and relative paths. On interruption, restart cleanly; on a repeated import, report duplicates. For linked folders, balance security-scoped access and offer reconnection after permission loss. If storage fills, expose the affected filenames and retain successfully committed items.

Exercise pause/resume, seek, subsequent-track transitions, wired and Bluetooth route changes, headphone unplug and lock-screen commands. Keep codec metadata distinct from the output route. Validate offline with radios disabled. Report measured transitions and interruption behavior before claiming gapless playback or format support.
