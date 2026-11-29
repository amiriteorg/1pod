# Release verification agent

Start from `HANDOFF.md`. The unverified Mac and device list there is this brief. The commands are in `AGENTS.md`.

Extract a clean copy, rebuild the single-file player with Python, and compare the resulting behavior with the bundled HTML. Build the Xcode target on macOS and run on simulator and hardware. Record OS, Xcode version, device, signing approach, test inputs and outcome; report unavailable equipment explicitly.

Cover first launch, folder import, duplicate import, process termination, restart, storage pressure and missing-source recovery. Verify optional clicks do not interrupt music. Exercise every mobile viewport in both orientations, compact height with browser controls visible, larger text, reduced motion, VoiceOver, and control reachability.

Use Figma/prototype.json for expected navigation and check the same tasks in the running app. Use an independent audio file for at least one test. Distinguish visual prototypes, automated geometry checks and measured hardware behavior in the release notes. Deliver reproducible failures with exact steps and the smallest appropriate regression test.
