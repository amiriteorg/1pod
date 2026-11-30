# TestFlight and App Store text

Everything here is ready to paste into App Store Connect. The last two sections are what still has to be done by hand, and what could stop a review.

## Listing

**Name** 1Pod

**Subtitle** Click wheel for your own music

**Category** Music

**Promotional text**
Your files, a click wheel, and nothing else. No account, no catalog, no tracking.

**Description**
1Pod turns your iPhone into a click-wheel music player for the files you already own.

The whole screen is the player. Turn the wheel with your thumb and feel every step. Press the center to choose. MENU takes you back. It works the way you remember, with the radios off.

Bring your own music from Files, one track or a whole folder. MP3, FLAC, AAC, ALAC, WAV and AIFF play as they are. Your library stays on your iPhone.

What is in it:

• A click wheel with a detent you can feel, and an optional click you can hear
• Now Playing with a play head you scrub with the wheel, and star ratings
• Albums on a shelf, artists, songs and folders
• Search across your songs that forgives a wrong letter
• Playlists that build themselves: Today's Mix, Recently Added, Most Played, Top Rated and more
• Podcasts: search, follow, download and listen offline, kept apart from your music
• Nextcloud: browse your own server, play from it, or add whole folders to the phone
• Two bodies, clear plastic that shows the parts inside or anodized metal, in six colors each
• Night dim for dark rooms
• Extras: a camera, a clock with a stopwatch, and a game

No account. No ads. No analytics. Nothing about you is collected.

1Pod is an independent project and is not connected with Apple.

**Keywords**
click wheel,music player,offline,flac,local music,mp3,podcast,retro,lossless,files

**Support URL** https://1pod.app/support
**Marketing URL** https://1pod.app
**Privacy policy URL** https://1pod.app/privacy

## Beta information

**Beta app description**
A click-wheel player for the music files you already own. This build is the first one on a real phone, so the feel of the wheel is what we most want to hear about.

**What to test**
1. The wheel. Turn it slowly and fast. Does each step land under your thumb? Is anything too strong, too weak or late? Try Settings › Haptic strength (Light, Medium, Strong) and Click sound, and tell us which strength you kept.
2. Reach. Hold the phone in one hand. If the wheel sits too high, try Settings › Position › Lower and tell us which you kept.
3. Import. Main menu › Import music. Add a few files, then a folder. Add the same files again and check they are not doubled.
4. Playback. Lock the phone and use the lock screen controls. Take a call. Unplug or disconnect headphones. Music should pause and resume sensibly.
5. Now Playing. Press the center once to seek with the wheel, again to rate.
6. Podcasts. Search for a show, open it, download an episode, then play it in airplane mode. Episodes should not appear under Songs, and Now Playing should name the episode, the show and its author.
7. Nextcloud. Main menu › Import music › Nextcloud. Sign in, open a folder, play a file, then use "Add this folder" on an album.
8. Tip the phone while it plays. The wheel should stay fixed to the case, and only the light should move.
9. Settings › Shell material and Shell.
10. Extras › Camera. Take a photo, then find it under Photos.

**Feedback email** hello@1pod.app. It is set in App Store Connect, and testers see it. Neither it nor privacy@1pod.app receives mail until Email Routing is turned on for 1pod.app in Cloudflare.

## App Review notes

1Pod plays audio files the user imports through the system file picker. No account is needed. Three short demo recordings are bundled, so the app can be reviewed without importing anything: open it and press play.

The app uses the network only for user-initiated features: the podcast directory (iTunes Search API), the feeds and audio of podcasts the user opens, an optional cover and artist lookup (MusicBrainz, Cover Art Archive) that is off by default, and the user's own Nextcloud server if they connect one.

Nextcloud sign-in is optional and is not an account with us. It uses Nextcloud's standard login flow in the browser, on the user's own server. To review it without a server, skip it: nothing else depends on it.

The camera is used only by the Camera screen under Extras. Photos are stored inside the app.

Background audio is used to keep music playing when the app is not in front.

## App Privacy answers

**Data collection:** Data Not Collected.

That answer is correct as long as the app has no server of ours, no analytics SDK and no third-party code that gathers data, which is the case today. A Nextcloud connection is the user's own server and their own files, so it is not collection either. The podcast search and the optional lookup send a search term or names to a third party to answer that one request. Apple does not count that as collection by the app. The privacy policy still says it plainly.

**Tracking:** No.

`iOS/1Pod/PrivacyInfo.xcprivacy` declares no tracking, no collected data, and the two required-reason APIs the app touches: file timestamps (for the files the user picks and the app's own files) and system boot time (to time the gap between wheel steps).

**Export compliance:** `ITSAppUsesNonExemptEncryption` is `NO` in Info.plist. The app uses only the system's HTTPS.

**Age rating:** 4+. The podcast directory can return any show, so "Unrestricted Web Access" is the honest answer if App Store Connect asks whether users can reach arbitrary third-party audio.

## Where it stands

As of 2026-11-30, done through the App Store Connect API:

- Build 0.1 (20261130.44) is in the Internal group and the External group, and was submitted for Beta App Review. It is waiting for review.
- The External group has a public link, limited to 100 testers: https://testflight.apple.com/join/N4tDauw6. It lets people in once Apple approves the build.
- Test information: the beta description, What to test, the feedback email, the marketing URL and the privacy policy URL.
- The beta review contact is the account holder, with the review notes above.
- The App Store listing for the version in preparation: subtitle, category Music, description, keywords, promotional text, support, marketing and privacy URLs, and the App Review contact and notes.

## Still to do by hand

1. Turn on Email Routing for 1pod.app in Cloudflare and forward `hello@` and `privacy@` to a real inbox. Both addresses are published.
2. Decide the first store version. The listing in preparation says 1.0 and the builds say 0.1. A build can only be attached to a listing with the same version.
3. Screenshots for the 6.9-inch iPhone. The listing has none, and it cannot be submitted without them.
4. In App Store Connect: the age rating questions, App Privacy (Data Not Collected), content rights, the price, and the copyright line. The answers this document suggests are under "App Privacy answers".
5. Choose the launch icon. Settings › App icon offers eight, all drawn by `Scripts/make-app-icon.swift`. The default is the boot wordmark.
6. Run through "What to test" on a real iPhone. See `HANDOFF.md` for what has and has not been run on hardware.
7. New builds: `ONEPOD_TEAM=<team id> Scripts/release.sh` runs the checks, archives and uploads. The build number is the date and time, `YYYYMMDD.HHMM`. Apple drops the leading zeros, so 20261130.0044 is listed as 20261130.44. A new build has to be added to the External group and submitted again.

## What could stop a review

**It looks like an iPod.** App Review guideline 5.2 covers apps that imitate an Apple product or use Apple's trade dress, and Apple has removed click-wheel players from the store before. Internal TestFlight testers need no review, so that part is safe. External testers and the store both go through review. The metal body is a photograph of an actual iPod classic, which is the most exposed part. The clear body is the project's own artwork. If review objects, shipping with the clear body only is the smallest change.

**The photograph's license.** The metal body is a Wikimedia Commons photograph under CC BY 3.0. The credit is in `CREDITS.md` and on Settings › About, which is what the license asks for. CC BY does not cover trademark, so it does not help with the point above.

## Worth adding next

In rough order of how much a listener would miss them.

1. Lock screen artwork. The title and controls are published, the cover is not.
2. Shuffle and repeat. There is no way to shuffle an album or the whole library.
3. Volume on the wheel. On the original the wheel sets volume on Now Playing, and the center steps to seek. Here it goes straight to seek.
4. Playlists the listener makes by hand, and On-The-Go.
5. A played mark and resume per podcast episode. Episodes are already kept apart from songs.
6. Deleting music and episodes from inside the app.
7. Gapless playback for albums that need it.
8. A backlight that dims after a few seconds and wakes on touch, as the hardware did.
9. A first-run hint for the wheel, for people who never used one.
10. A VoiceOver pass on the LCD pages added in this round.
11. CarPlay, and AirPlay route selection from Now Playing.
12. Backup. The library is not in iCloud, so a new phone starts empty.
