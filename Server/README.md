# A music server for your family

1Pod plays from a server of your own that speaks the Subsonic API. [Navidrome](https://www.navidrome.org) is the one it was built and tested against (version 0.64.2). It runs on any computer that stays on: a Mac mini, a NAS, a small Linux box. Your music stays on that machine, and each person in the family signs in with their own name, so their playlists and play counts are their own.

This guide sets up Navidrome. If you already run Jellyfin or Plex, 1Pod plays from those too, and you only need step 4.

1Pod only talks to a server over HTTPS. Step 3 gives yours an https address.

## 1. Start Navidrome

You need Docker on the machine that holds the music.

```
cd Server
cp .env.example .env        # then set MUSIC_FOLDER in .env
docker compose up -d
```

Open http://localhost:4533 on that machine and create the first user. That user is the admin.

## 2. Add the family

In Navidrome: the person icon, top right › Users › +. One user for each person. Give each their own password.

## 3. Give it an https address

Pick one.

**Private, with Tailscale.** Nothing is open to the internet. Install [Tailscale](https://tailscale.com) on the server and on each phone, and invite the family to your tailnet. Then, on the server:

```
tailscale serve --bg 4533
```

It prints an address like `https://mac-mini.your-tailnet.ts.net`. That is the address each person types into 1Pod. Tailscale has to be on in the phone for the music to play away from home.

**Public, with your own domain.** Anyone can reach the sign-in, so every user needs a strong password. Point a name such as `music.example.org` at the machine, forward ports 80 and 443 on the router to it, set `MUSIC_DOMAIN` in `.env`, and start the HTTPS front as well:

```
docker compose --profile public up -d
```

Caddy gets the certificate by itself. The address for 1Pod is `https://music.example.org`.

Do not put a music server behind Cloudflare's proxy or a Cloudflare Tunnel. Cloudflare's terms for those services do not allow serving mostly audio.

## 4. On each iPhone

1Pod › Import › Accounts › Music server. Settings › Accounts has it too. Type the address from step 3, the person's name and password, and Sign in. The main menu then has a Music server row.

- A song plays straight from the server. Nothing is kept on the phone.
- Keep on this iPhone, at the top of an album or playlist, copies it into the phone's own collection, so it plays with the radios off.
- Songs heard to the end, or past half, count as played on the server too, so Recently Played and Most Played follow you.
- Radio plays the stations added in Navidrome (Radios, in its menu; only an admin can add them). 1Pod plays a station over HTTPS only. One listed with an http address is tried over HTTPS, which works for most.
- Sign Out is at the bottom of the Music server page.

## Lyrics

1Pod can show a song's lyrics on Now Playing, when you turn it on in Settings › Advanced › Lyrics. It needs a [Lyrica](https://github.com/Wilooper/Lyrica) server you run yourself. 1Pod comes with no lyrics and no lyrics server of its own.

Set Lyrica up as its own README says. With Docker, that is `docker compose up -d` in its folder, after `cp .env.example .env`, and it answers on port 7860. Give it an https address of its own, as in step 3, and type that address when you turn Lyrics on. 1Pod checks that a Lyrica server answers there, and refuses a plain http address.

When you open a song's lyrics, 1Pod sends that server the song's artist and title, and nothing else. Lyrica looks the words up on lyrics sites such as LRCLIB and Genius. Lyrics are copyrighted, and what those sites allow is up to them.

## What 1Pod keeps

The address, the name, and the key the Subsonic API asks for in place of the password, in the iPhone's keychain. 1Pod does not store the password itself. That key opens the account the way the password does, so if a phone is lost, change that person's password in Navidrome.
