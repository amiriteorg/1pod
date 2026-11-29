# 1Pod project handoff

Open 1Pod-Player.html for the working player. The three original demo recordings let you try playback immediately. Library accepts personal music files and folders.

| Goal | Start here |
| --- | --- |
| Browse every Figma screen offline | Figma/index.html |
| Edit shared Figma components, typography, and prototype interactions | [Live design](https://www.figma.com/design/h161nsNBGvU3IMRAhXZznD/?node-id=7-3) |
| Reuse an individual screen or master | Figma/Screens and Figma/Components contain SVG exports linked to original node IDs in inventory.json |
| Run the iOS application | HANDOFF.md, then open iOS/1Pod.xcodeproj on a Mac with Xcode |
| Change the browser player | Edit Source and run python3 Source/build.py |
| Continue as a coding agent | AGENTS.md for ownership and commands, HANDOFF.md for what is verified |
| Assign implementation work | Start with Agent-prompts/01-Lead.md, then use the focused briefs |
| Understand release scope and platform choices | Design/Product-and-iOS.md, README.md, and ARCHITECTURE.md |
| Reuse artwork, faceplate and sounds | Assets |

The Figma folder contains portable exports and a prototype map. The live file retains the component relationships, editable text and variables. A native .fig binary could not be exported in this environment. For an archival native copy, use File → Save local copy inside the linked editor.

Physical iPhone haptics, signing and the Xcode build still need hardware or macOS verification. Prototype hotspots demonstrate navigation. Use the HTML or iOS target for real local-file playback.

Design/Artwork-masters contains the higher-resolution faceplate and album art used to produce the compact runtime assets. Design/Reference contains the supplied physical player photograph.

The gallery includes all 60 screens. Of its 44 component references, 32 are direct master exports, 11 are crops of placed Figma instances, and one uses the original app-icon SVG. The source of each fallback is recorded in Figma/inventory.json.
