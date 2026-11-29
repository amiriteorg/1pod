# Lead implementation agent

Read `AGENTS.md` for ownership and commands, and `HANDOFF.md` for what is already verified. The playback milestone those files describe is on `main`.

Develop 1Pod from this source tree. Start by running the bundled player and reading README.md, Design/Product-and-iOS.md and the Figma screen inventory. Trace the path from Library → Add audio files → album → Now Playing. Record which behaviors already exist, which require native verification, and which appear only in mockups. Preserve the exact 1Pod capitalization, original assets, MIT license and local-only music model.

Deliver one complete playback milestone first: durable import, restart recovery and playback of an owned MP3 and FLAC in airplane mode. Keep the demo collection separate. Preserve existing storage keys and the bundle identifier during a rebrand. If you change storage, migrate a seeded older collection and demonstrate that playlists and track identities survive.

Work through the normal UI and the iOS target. Keep project-relative build paths reproducible. Use the focused briefs for implementation details. At handoff, identify changed files, exact build/test commands, devices actually exercised, failures reproduced, and remaining hardware-only checks. Separate subsequent extras from release-critical playback.
