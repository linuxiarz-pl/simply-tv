# simply-tv

Android TV app for [simply-dvb](../simple-dvbt) (works with tvheadend too). It makes the DVB
server a **source of the TV's own live-TV app** (Android TV Input Framework): channels with
logos and the programme guide appear in the TV's channel list and guide, and playback runs in
the TV's player with hardware decoding (HEVC, AC-3/E-AC-3, MPEG-2…).

* **Protocol**: tvheadend's HTSP (port 9982) for channels, EPG, recordings and tickets; streams
  over HTTP (port 9981, `/stream/channelid/<id>`), exactly like tvheadend clients.
* **Channels & logos**: synced into the TV database (Android `TvContract`), logos from the
  server (`/imagecache/<id>`) – no paid logo packs.
* **Programme guide**: 7 days, genres, descriptions; refreshed every hour and on demand.
* **Recording**: on the server (simply-dvb DVR). From the app (*Programme guide & recording*,
  OK on a programme) and – where the TV app supports it – from the TV's own guide. Finished
  recordings are listed in the app (*Recordings*: play, stop, delete) and in the TV's
  recordings list.
* **Playback**: ExoPlayer (Media3) on the surface of the TV app; audio-track and DVB subtitle
  selection from the TV's menu; recordings with seeking.
* **Own player** (*simply-tv player*): full screen, channel up/down and numbers on the remote, OK = channel list with logos and what's on, info banner with now/next. Works independently of the TV app – both can be used.
* Languages: English, Polish (follows the TV's language).

Target: Android TV 8.0+ (tested target: Sony BRAVIA with Android TV 12).

## Build

Only Docker is needed:

```sh
scripts/build-apk.sh            # -> dist/simply-tv-<version>.apk
```

The first build creates the builder image (JDK 17 + Android SDK, ~1.5 GB) and a signing key in
`keystore/`. **Keep the `keystore/` folder** (back it up): Android installs updates only when
they are signed with the same key.

## Install on the TV

1. TV: *Settings → System → About* – press *Build* 7 times (developer mode).
2. TV: *Settings → System → Developer options* – turn on *Network debugging* (*ADB debugging*).
3. Computer (same network):

   ```sh
   scripts/install-tv.sh <TV address>      # e.g. 192.168.1.50
   ```

   The first time the TV asks whether to allow this computer – choose *Always allow* and run the
   command again if it stopped.

## Pairing with a QR code

On the setup screen enter only the server address and choose **Pair with QR code**. Scan the code with a phone, sign in to the simply-dvb panel and confirm – the TV receives its own access token, nothing has to be typed with the remote (alternatively type the 6-character code in the panel under *Access → Pair a TV*).

## Several servers

simply-tv keeps a list of servers (*Servers* on the start screen, also opened by the TV app's "set up channels"). For each server:

* **Use in player** – makes it the active server for the own player, guide and recordings. In the player, open the channel list (OK) and press **left** to switch servers; the last channel is remembered per server.
* **TV app source on/off** – whether its channels are loaded into the TV's own live-TV app. Several servers can feed the TV app at once; the server name is shown as the channel's network. Switching a server off removes its channels (and recordings) from the TV app on the next sync.
* **Load channels into the TV app** syncs all enabled servers right away.

## Moving from 0.8 and older (`io.simplydvb.tv`)

From 0.9 the app id is `io.simplytv`, so Android installs it as a new app next to the old one. After installing: add the server again (QR pairing), switch autostart on again if you used it, set up the channels in the TV app (the input is new), then uninstall the old one: `adb uninstall io.simplydvb.tv`.

## Start screen

The player comes first: *Watch TV* has the focus, so OK opens it on the last channel. Under the title the screen shows that channel and what is on it right now, with a progress bar – read from the server (`/api/epg/events/grid`), refreshed when the programme ends. Below: Programme guide, Recordings, TV app (the TV's built-in live-TV app with the simply-tv channels) and Settings (servers are managed there). Then the list of servers – green dot: the server answers, red: unreachable (checked every minute), with its address, version and what the last sync brought; OK on a server makes it the active one; Sync refreshes all. At the bottom the remote's keys in the player.

## On-screen display (OSD)

On every channel change, and with INFO or the left arrow at any time, the player shows at the bottom: channel number, logo and name; small chips with the picture (Full HD 1920×1080 50 fps), audio (E-AC-3 5.1), signal and SNR from the server (green / amber / red) and the bitrate the TV actually receives, plus REC while the channel is being recorded; the clock and date; what is on **now** with its time, a progress bar, minutes left and a short description; and what was on **before**, what comes **next** and **later**. INFO / left again or BACK hides it.

## New in 0.17.0 – steady playback

* **Damaged packets no longer end the playback.** Media3's MPEG-TS parser gave up on the whole stream (`ERROR_CODE_IO_UNSPECIFIED`) at a damaged piece of DVB subtitles, AC-3, H.264 or HEVC. Now only that piece is skipped, in the player, the TV app, previews and recordings.
* **The picture comes back sooner:** the first reconnect after 0.3 s, the next ones after 1, 2 and 5 s. A message appears only when the outage lasts, and says in plain words what happened.
* **Tunnelling:** when the TV's video path fails twice in a row on a channel, tunnelling is switched off until the channel changes.
* **Playback diagnostics** (*Settings*, at the bottom): the last problems with time, channel and technical cause.
* **Recordings:** *Resume from…* or *From the beginning*; after an error playback continues from the same place.
* **Sleep timer** 30–120 min: assign it in *Settings → Remote shortcuts*.

Tests: `gradle :app:testDebugUnitTest`; try a recording of your own with `TS_FILE=/path/file.ts`.

## Fixed in 0.12.1 – remote bindings

The remote-action picker now fits the TV screen. Its choices scroll with D-pad navigation, the close button stays visible, and focus starts at the current binding.

## New in 0.12.0 – personalization

In **Settings** three new submenus configure the **OSD** (style, width, position, spacing, fonts), **technical card** (charts, history window, palette, visibility), and **remote shortcuts** (optional long OK/left/right, remappable coloured buttons). Existing defaults and previously fixed graph/OSD behaviour are preserved.

## Settings

*Settings* on the start screen: OSD on channel change, display time (3–15 s), technical details and description in the OSD; the detailed tuner card on channel change (off by default – the OSD carries the main figures; BLUE still switches it during playback); tunnelled video; start with the TV; server management; version. The left column explains the highlighted option.

## Player remote keys

Up / CH+ – next channel, down / CH- – previous · digits – channel number · OK – channel list (left: other server, right: programme grid) · right arrow or GUIDE – programme grid · left arrow or INFO – OSD (and the tuner card if switched on) · RED / REC – record the current programme (again: stop) · GREEN – audio track · YELLOW – subtitles · BLUE – tuner card on/off · last-channel key – previous channel.

**Programme grid** (also *Programme guide* on the start screen): channels down, time across, a "now" line and the details of the highlighted programme on top. Up/down – channel, left/right – programme, CH+/CH- – a page, OK – details with record / watch, RED – record or cancel, GREEN – back to now, BACK – close. Some Sony remotes keep the GUIDE key for the TV's own guide – the right arrow always works.

The tuner card (top right, optional) shows the adapter, frequency, lock, three small charts – signal/SNR, server CPU (whole host and the simply-dvb process, needs simply-dvb 0.1.13+) and the stream bitrate actually received by the TV (multiplex bitrate below) – plus modulation/FEC, BER and error counters. The charts cover the last 3 minutes: signal/SNR and CPU come from the statistics history simply-dvb keeps in memory (every 2 s, 15 minutes; simply-dvb 0.1.18+), the received bitrate is measured by the TV while it plays – so a chart is full as soon as the card opens.

**Smooth video:** *Tunnelled video playback* (*Settings*, on by default) lets the TV's own video pipeline decode and sync the picture – the same path the built-in tuner uses. If a channel shows no picture with it, switch it off. The tuner card's white line shows what the TV does with the stream: resolution, frames shown per second, dropped frames (red), buffer and decoder; the last line shows simply-dvb's driver timing (time of a signal statistics read and the longest pause in the stream).

**Start with the TV:** *Start the player with the TV* (*Settings*) opens the own player on the last channel when the TV boots and when it wakes up from standby. Android only lets an app open a screen from the background with the *Display over other apps* permission – the app opens that settings screen; if the TV has none, grant it once from a computer: `adb shell appops set io.simplytv SYSTEM_ALERT_WINDOW allow`. The home screen also has a second tile, *simply-tv Live*, that goes straight into the player. The TV button on the remote always opens the TV's own TV app – simply-tv channels play there too (via the TV input).

## First start

**Easiest – QR code:** enter only the server address and choose *Pair with QR code*. Scan the code with a phone, sign in to the simply-dvb panel and confirm – the server creates an access token for the TV and the TV picks it up by itself (no typing of tokens on the remote). Without a phone: panel → Access → *Pair a TV* and type the 6-character code shown on the TV.

Manually:

1. simply-tv opens the server settings: address of the simply-dvb server, HTSP port (9982),
   HTTP port (9981). In the local network no user/password is needed; from outside use any
   user name and an **access token** as the password (simply-dvb panel → Access → tokens).
2. *Connect and load channels* – channels, logos and the guide are written to the TV.
3. Open the TV app (Sony: *TV* button / Inputs) and choose the **simply-tv** source. Channel
   up/down, numbers and the guide button work like with the built-in tuner.

## Layout

```
app/src/main/java/io/simplytv/
  htsp/      HTSMSG codec and HTSP client (hello, SHA-1 auth, request/response, async)
  tif/       TvInputService (playback + recording sessions), EPG/channel sync, WorkManager job
  player/    ExoPlayer setup for DVB MPEG-TS
  ui/        start screen, settings, servers (also the TV input setup), guide, recordings, player with OSD
scripts/     build-apk.sh, install-tv.sh, docker/android.Dockerfile
```

Tests: `gradle :app:testDebugUnitTest` (HTSMSG codec); with
`SIMPLYTV_TEST_HOST=<server> SIMPLYTV_TEST_PORT=9982` also against a running server.

## Home screen styles (0.14.0–0.14.3)

*Settings → Home screen style* lists eleven distinct styles, each with a one-line description; styles that open live video are tagged **LIVE VIDEO**. Styles that only differed in corner radius (Classic Rounded, Modern Edge, Channel Matrix, Netflix, YouTube TV) were merged, and Studio Desk and Horizon Strip were removed – an earlier choice moves to its closest successor automatically (Classic Rounded, Studio Desk and Horizon become Standard).

| Style | What it is |
| --- | --- |
| **Standard** (default) | the original rounded home: big “Watch TV” panel, four shortcut tiles, servers and the remote keys |
| **Broadcast STB** | big “Watch TV” panel with a shortcut column, square set-top-box look |
| **DVB Multi-view** · live | two muted live windows. With two or more servers one server per window; with a **single server two different channels** of it. **CH+ / CH−** changes the channel of the focused window (the choice is remembered per window), OK opens it full screen |
| **Channel Surf** · live | channel list with now/next and progress on the left, a **live preview of the highlighted channel** on the right with the programme, its description and what follows. Up/down browses, OK watches, CH± works from anywhere |
| **Cinema Live** · live | the last channel plays **muted behind the whole screen**; programme title over it, translucent shortcut shelf. CH± changes the backdrop channel, OK watches it |
| **Channel Wall** | every channel as a card: now, progress, next, on-air and recording dots |
| **Side Rail** | navigation rail on the left, player and servers on the right |
| **OLED Minimal** | pure black, a large thin clock and plain text links – nothing lit when idle |
| **OLED Ambient** · live | a screensaver: huge thin clock over the channel playing **dimmed, softened (blur on Android 12+) and slowly zooming**, edges fading to true black |
| **OLED Window** · live | black screen with the clock and plain links; one small rounded live window in a **slowly breathing accent halo** |
| **OLED Orbit** · live | the channel inside a **glowing circle** between the time and the programme, everything else black |

The OLED styles fade the picture in once the first frame arrives (and out while CH+/CH− switches), and every minute shift their content by a few dp so nothing stays lit on the same pixels.

Channel Surf, Cinema Live, Channel Wall and the OLED styles have a **server pill** instead of the server list: OK switches to the next server (or opens the server list when there is only one).

## OSD styles

*Settings → OSD appearance* is one screen: every option of the OSD style on the left and the OSD itself on the right, redrawn on every change over a sample picture (dusk or day, for legibility); *Full-screen preview* shows it at real size. Left/right changes a value, OK steps to the next one.

| Style | Matches | Look |
|---|---|---|
| **Classic** | Standard, Side Rail | the original OSD: channel row with logo and technical chips, now with progress and description, before · next · later |
| **Decoder** | Broadcast STB, Multi-view | square set-top-box bar: number block in the accent colour, segmented progress, EPG table, colour-key strip |
| **Cinema** | Cinema Live | no box: a large light title over the picture, thin progress line, letterbox bars with channel and clock |
| **Card** | Channel Surf, Channel Wall | floating card with a timeline before / now / next / later, neighbouring channels above and below, separate clock |
| **OLED** | OLED Minimal, OLED Ambient | typography only: thin title, hairline progress, centred or left |
| **Capsule** | OLED Window, OLED Orbit | compact capsule, progress as a ring around the channel number, smaller capsules for description and next |

*Automatic* (default) picks the style matching the home style. Every style keeps its own settings: amount of information (minimal / standard / full), text size S–XL, font (Roboto, Condensed, Mono), text shadow, **gradient on/off**, panel under the text (none / translucent / solid), opacity, channel logo, technical details, description, clock, progress bar (line / thick / segments / hidden), the style's own switch (colour keys, letterbox bars, neighbouring channels, centring), position, width, margin and rounded corners. The OSD settings of 0.14 become the Classic style's settings on the first start.

**tvheadend servers (0.14.2).** When a server is added the app recognises its software from the HTSP handshake (simply-dvb reports `servername = simply-dvb`); servers added earlier are recognised on the home screen from `/api/serverinfo`. While the active server is a **tvheadend**, the styles built on simply-dvb's lineup API – Channel Surf, Cinema Live, Channel Wall and OLED Ambient / Window / Orbit – are greyed out in the style list (*requires simply-dvb*) and the home shows **Standard** instead. Standard, Broadcast STB, DVB Multi-view, Side Rail and OLED Minimal work with both. Your choice is kept: switching back to a simply-dvb server shows it again.

**Lineup data.** simply-dvb 0.1.24+ answers the lineup in one request (`/api/simply/lineup`: now/next per channel, whether the channel's multiplex is already tuned – a green dot, previewing it costs no extra tuner – recordings and free tuners). With a plain tvheadend the app falls back to the HTSP channel list and `/api/epg/events/grid?mode=now` (no next programme, on-air or tuner data).

**Device limits.** Live styles use separate, non-tunnelled Media3 players with audio disabled (Multi-view two, the other live styles one). Concurrent playback depends on hardware decoders, stream formats, free tuners and network. A window that cannot play shows a message and OK still opens the normal player. All preview players are **released when the home screen leaves the foreground**; quick CH± presses are debounced so the stream follows only when the remote rests. Turn live video off under *Settings → Live video on the home screen*. Styles with a single stream (Channel Surf, Cinema Live, OLED Ambient / Window / Orbit) can also play its sound: *Settings → Sound in single previews* (off by default; Multi-view always stays muted).

Static checks (no Android SDK): `python3 scripts/check-home-layouts.py`; unit tests: `gradle :app:testDebugUnitTest`. Still verify focus navigation and multi-decoder playback on a real TV.

## Layout fixes (0.13.1)

The home-style picker now keeps the **Cancel button permanently visible** while the theme list scrolls. DVB Multi-view has a wider shortcut panel, compact single-line secondary labels, tuned spacing, and a properly sized live-TV action. On shorter screens the previews become slightly shorter and secondary shortcut labels are hidden so the server list remains visible. Remote navigation and the two silent live previews are preserved.
