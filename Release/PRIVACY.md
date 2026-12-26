# 1Pod privacy policy

Last updated 26 December 2026.

1Pod does not collect any data. There is no account, no advertising, no analytics and no tracking. We do not run a server that the app talks to, so there is nothing of yours for us to hold.

## What stays on your iPhone

- The audio files you import, and the index 1Pod builds from them.
- Your settings, play counts, ratings, audiobook bookmarks and the place you stopped in a track.
- Photos you take with the Camera under Extras. They are saved inside 1Pod, not to your photo library.
- The podcasts you follow and the episodes you download.
- If you connect a Nextcloud server: its address, your user name, your account's id on it and an app password, kept in the iPhone's keychain. The app password comes from your server's own sign-in page. 1Pod never sees your real password, and you can revoke the app password on your server at any time.
- If you connect a music server such as Navidrome: its address, your user name, and the key the server accepts in place of your password, kept in the iPhone's keychain. 1Pod does not store your password. Songs you play from the server are not kept on the iPhone unless you choose Keep on this iPhone.
- If you turn on Lyrics under Settings › Labs: the address of your Lyrica server, kept with your settings, and the lyrics it sends back, kept in 1Pod's caches. Turning Lyrics off forgets both.

Deleting the app deletes all of it.

## When 1Pod uses the network

Only when you use one of these features. The request goes straight from your iPhone to the service. It does not pass through us.

| Feature | What is sent | Where it goes |
| --- | --- | --- |
| Podcast search | The words you search for | Apple's iTunes Search service |
| Opening a podcast, downloading an episode | A request for the feed, the cover and the audio file | The podcast's own host |
| Online lookup, which is off until you turn it on in Settings | The artist and album names of music that has no cover, or the artist you ask about | MusicBrainz, Wikidata and the Cover Art Archive |
| Nextcloud, if you connect one | Once after you sign in, a request for your account's id on the server. Then requests for your folders and files. Each carries your app password | Your own Nextcloud server, over HTTPS only |
| Music server, if you connect one | Requests for your artists, albums, playlists, covers and songs, and what you type on its Search page, with your user name and that key. When a song counts as played, a note saying so. | Your own server, over HTTPS only |
| A radio station on your music server's list, if you play one | A request for its stream. Nothing about your account. | The station's own host, over HTTPS only |
| Lyrics, which is off until you turn it on in Settings › Labs | When you turn it on, a check that the address is a Lyrica server. When you open a song's lyrics, that song's artist and title as 1Pod shows them, and the next song's in the list. Nothing else. For a file with no title tag, the title 1Pod shows is the file's name. | Your own Lyrica server, over HTTPS only. 1Pod comes with no lyrics and no lyrics server of its own. |
| Cloud & Apple Music, which is off until you turn it on under Import › iTunes library | Playback of undownloaded iCloud purchases or Apple Music library items, handled by iOS's built-in MediaPlayer | Apple, through iOS |

Like any service you connect to, these can see your IP address, and they have their own privacy policies. 1Pod sends them no identifier, and nothing about you or your device beyond what the request needs.

Playing files on your iPhone uses no network at all.

## On Apple Watch

If you put albums, songs, playlists, audiobooks or podcasts on your Apple Watch, 1Pod copies them from your iPhone to the Apple Watch paired with it, using Apple's WatchConnectivity, and keeps them on the watch with their titles, artists and albums, the names of the lists, and where you stopped in a book or an episode. Taking them off under Settings › Labs › Apple Watch removes them from the watch. When the watch has no songs of its own, its buttons ask your iPhone to play, pause or change the song, and the button on its top edge asks the iPhone what is playing and says it aloud on the watch. Nothing of this goes to us or to anyone else.

## Permissions

- **Camera**, only if you open Camera under Extras. Nothing from it leaves your iPhone.
- **Files**, for the audio files or folder you pick to import.
- **Media & Apple Music**, only if you connect your iTunes library under Import. By default 1Pod reads only owned, downloaded, DRM-free songs, audiobooks and playlists stored on your iPhone and plays them locally without copying them. If you also turn on Cloud & Apple Music, iOS's built-in music player streams undownloaded iCloud or Apple Music library tracks on your behalf. Nothing from your library is sent to us.

## On Android

1Pod for Android collects nothing either. It uses the network for the same features, and only when you use them. Cloud & Apple Music does not exist on Android. What is different:

- Nextcloud's app password and your music server's key are encrypted with a key held in the phone's own secure storage (the Android Keystore), on the phone only.
- 1Pod is left out of Android's cloud backup and of moving to a new phone, so nothing it holds is copied off the phone.
- **Music and audio** is asked for only if you connect Phone music under Import. 1Pod then reads the songs, audiobooks and playlists on your phone and plays them where they are, without copying them. Nothing from your library is sent anywhere.
- **Camera** is asked for only if you open Camera under Extras. Nothing from it leaves your phone.
- Files and folders you import are chosen in Android's own picker, which lets 1Pod read what you pick and nothing else.
- While music plays, Android shows a notification with the song's name, artist and cover and the controls, as it does for any player.

## This website

1pod.app is a few static pages. It sets no cookies, runs no scripts and no analytics, and loads nothing from other sites. It is served by Cloudflare, which, like any host, receives your IP address and the page you asked for in order to deliver it.

## Contact

Questions about this policy: privacy@1pod.app
