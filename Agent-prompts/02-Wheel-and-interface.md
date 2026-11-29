# Wheel and interaction agent

Read `AGENTS.md` before editing. You own `WheelGesture.swift`, `WheelView.swift`, and `Haptics.swift`. `HANDOFF.md` lists the device checks that are still open.

Refine the existing gesture recognizer in Source/player.js and the native feedback in iOS/1Pod/Haptics.swift and WheelView.swift. PlayerApp.swift is gone. The app does not load the HTML player. Start from the 24 angular stops per revolution. Test a clockwise turn across the angle discontinuity, reversal halfway between stops, and rapid rotation followed by immediate lift. Scrolling should end where the finger stops. Lifting after a drag must never select a row or skip a song. At a menu boundary, suppress feedback for a move that changes nothing.

Give scrolling a small selection tick and center selection a distinct impact. Honor independent sound and haptic settings. Verify the disabled combination with music playing. Keep the center cap visibly depressed only during contact; label the button for VoiceOver. Provide a direct tap and keyboard path to every core action.

Use Figma/Screens for portrait and landscape. Preserve the black wheel, clear center switch, legible pale LCD and visible violet shell. At 440×956, 402×874 and 390×844, check all five wheel targets, safe areas, long filenames and reachability after rotation. Use a physical phone to compare slow and fast detents; list device, OS, settings and perceived missed/double ticks.
