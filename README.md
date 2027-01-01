# Nuvio Remote

Open a movie or episode in [Nuvio](https://github.com/NuvioMedia/NuvioTV) on your Android TV / Google TV, from your phone.

Share an IMDb page to Nuvio Remote (from Chrome or the IMDb app), and Nuvio on the TV opens that title's stream
picker. Movies open right away; for a series, pick the season and episode, then **Open on TV**.

**Watch party** (3.0): the same movie or episode on two (or more) TVs at home, at the same moment, so you can walk from
one room to the next and pick up at the same spot. Search, pick a source on the phone, and the TVs play it together and
stay within a fraction of a second of each other. Pause, play or skip on either TV's remote and the others follow.

## Getting around (4.0)

The bar at the bottom has the four places to watch from (Home, Live TV, Sports, YouTube) and **More**; the round button beside it
is the remote, on every one of them. Each section keeps its place in its lists while you're in another.

- **Home** has the **Party mode** switch right under the TV (party or one TV, the main choice when sending something), then what's playing and Continue watching. Until there's a TV it shows how to connect one.
- **The remote** has the arrows, Back, Home, play and volume on one screen, and voice, search, keyboard, touchpad, sleep and the
  rest as tiles under them. Power is at its top: a tap turns the TV off, or on when it's asleep
  (hold it to pick), and *All off* puts every box to sleep at once. A smart TV without remote keys says so.
- **More** ([MoreUi.kt](app/src/main/java/dev/nuvioremote/MoreUi.kt)): your TV and its apps, launcher settings, home screen & speed;
  parties, addons and the TorBox library; account, notification and volume buttons, appearance, updates; and the logs.
- [Parts.kt](app/src/main/java/dev/nuvioremote/Parts.kt) has the pieces the screens share: the top bar, groups, rows, empty states.

## How it works

- **Finding the TV.** Google TVs announce themselves on the Wi-Fi (mDNS): `_androidtvremote2._tcp` gives the TV's
  name ("Living room TV"), `_adb._tcp` on port 5555 means network debugging is on. No address to type
  ([TvFinder.kt](app/src/main/java/dev/nuvioremote/TvFinder.kt)).
- **The title.** The IMDb id (from the shared link, or typed) gives the name and whether it's a movie or a series,
  through [Cinemeta](https://v3-cinemeta.strem.io), the free catalog Stremio and Nuvio use
  ([Meta.kt](app/src/main/java/dev/nuvioremote/Meta.kt)).
- **Opening it.** Nuvio has no link for a title, but it opens one from these intent extras (the ones it writes to its
  own "Continue Watching" home-screen row). The phone sends them over the TV's ADB, with
  [dadb](https://github.com/mobile-dev-inc/dadb) ([TvLink.kt](app/src/main/java/dev/nuvioremote/TvLink.kt)):

  ```
  am start -n com.nuvio.tv/.MainActivity -f 0x14000000 \
    --es contentId tt42127457 --es contentType series --es videoId tt42127457:1:4 \
    --ei season 1 --ei episode 4 --es launchMode stream --es name 'Agent Kim Reactivated'
  ```

  `launchMode=stream` with a `name` goes to the stream picker; without the name, Nuvio opens the title's page.
  For a movie, `contentType=movie` and `videoId` is just the IMDb id.

## Nuvio account (3.1)

Tap the person button at the top and sign in with the account Nuvio on the TV uses. **Continue watching** then
comes from that account, the same row the TV shows: where you stopped (a progress bar and minutes left), and the next
episode once one is finished. Pick the profile you watch as if the account has more than one.

- Sign-in keeps only the session tokens, never the password. The access token is renewed with the refresh token before
  it runs out, and each new refresh token is saved at once, so the app stays signed in across restarts and updates.
- The row is pulled on launch, each time the app comes back to the front, and 1.5 and 10 minutes after you send
  something; the last row is kept on the phone, so it shows at once (and offline).
- **Parties and casts count too** (3.45). A source picked on the phone plays outside Nuvio, so the phone saves the spot to the
  account the way Nuvio does: every minute, on a pause, at the end, and as watched from 90%. What can't be sent waits on the
  phone and goes later ([WatchSaver.kt](app/src/main/java/dev/nuvioremote/account/WatchSaver.kt)).
- Titles sent from the phone show straight away, until Nuvio on the TV has saved progress for them.
- Removing a card hides it on the phone until you watch that title again; the TV's row isn't changed.
- Code: [account/](app/src/main/java/dev/nuvioremote/account), [AccountSync.kt](app/src/main/java/dev/nuvioremote/AccountSync.kt).

## Cast (3.12)

The cast button next to Play on a title's page sends it to one screen on whatever Wi-Fi the phone is on: a smart
TV's own player (LG, Samsung, Sony and most others, nothing to install) or an Android TV box with USB debugging.
Pick the screen, then the source; it plays the way a party does on one TV: resume, backup sources, next episode, the
phone's relay for links the TV can't open, Wake-on-LAN, and the remote and notification controls. The party's saved
TVs aren't touched. The last screen cast to is offered first.

## Playing on this phone (3.47)

**This phone** is one of the screens: in *Play on…* for live channels, games and YouTube, in Cast, and when moving what a TV
plays. On a title's page, the switch under Play sets where Play and the episodes go: your TV or this phone.
[PhonePlayerActivity.kt](app/src/main/java/dev/nuvioremote/screen/PhonePlayerActivity.kt) plays with Media3 and FFmpeg sound, goes on
in a small window when you leave with Home, tries the next source when one is refused (and `.m3u8` when an Xtream channel's `.ts` is),
offers the next episode, and saves the spot to Continue Watching.

In a **watch party** this phone can be a screen too (3.49): tick *This phone* with the TVs, or *Join in here* while one plays. It opens
the party screen on the phone that runs the party ([HereScreen.kt](app/src/main/java/dev/nuvioremote/screen/HereScreen.kt)), kept in
step like any other screen, in a small window while you use the remote. Closed, it leaves and the TVs play on.

**Change source** (3.50), in the party sheet and as *Source* in the phone's player, lists your addons' sources again and goes on from the
same spot. YouTube on several screens goes through the phone as one clean stream
([HlsRelay.kt](app/src/main/java/dev/nuvioremote/party/HlsRelay.kt)).

## nuTube on the TV (4.2)

A YouTube video sent to a box plays in **nuTube**, the YouTube inside Nuvio Launcher, when the box has Nuvio Launcher 1.3.0 or newer
(betas too) or Notflix Launcher 1.0.75 or newer; otherwise in SmartTube or YouTube as before. An open playlist and a search have a
button that sends all of it to nuTube on your TV. What nuTube plays shows on Home with its picture, and *Move* carries it to another
box's nuTube at the same spot. Play, pause and the time line work as they do for a film. The links are in
[NuTube.kt](app/src/main/java/dev/nuvioremote/watch/NuTube.kt).

## Sound on Google speakers (3.54)

*Google speakers* in the sound card of whatever plays from the phone (and in *Add a device*) sends the sound to a Google Home or
Nest speaker, or a **speaker group** made in the Google Home app, and turns the screen's own sound off. The code is in
[speaker/](app/src/main/java/dev/nuvioremote/speaker).

- **Where the sound comes from.** Those speakers can't open an MKV or decode Dolby and DTS, and a TV box can't hand its sound to
  a Cast group. So the phone reads the same source, decodes the sound (Media3 and FFmpeg, 5.1 and 7.1 mixed to stereo) and
  serves it as a WAV that's made while it's read ([FilmSound.kt](app/src/main/java/dev/nuvioremote/speaker/FilmSound.kt)):
  a byte in it is an exact moment, so a jump lands on the right one.
- **In step with the picture.** The group is one more member of the party, on Google's Default Media Receiver
  ([SpeakerLink.kt](app/src/main/java/dev/nuvioremote/speaker/SpeakerLink.kt)). It follows the first screen's exact spot with small
  speed changes, or short pauses and jumps, less and less often, on speakers that take no speed.
- **By ear, once.** A group is heard a little later than it says. *Sound sooner* and *Sound later* move it by 50 ms, kept per group.
- Asking the speaker to pause pauses the TV. When it's stopped, taken over or out of reach, the TV gets its sound back.
- The phone reads the whole source, picture included, so a big 4K file needs good Wi-Fi. Live channels can't do it: they have no
  spot to keep in step with. A TV playing by itself in Nuvio joins through *Add* on its card: pick the same release.

## Sports (3.47)

Read the way Nuvio Launcher reads it: ESPN's public scoreboards, one request per league **and day** (ESPN refuses a range
of days), with the launcher project's shared copy when ESPN doesn't answer. A league that can't be loaded says why.
**+ Leagues** has about 200, with a search.

- **What's really on a channel.** The TV guides of your playlists (Xtream's, the ones linked in an M3U, and any added in the
  launcher) are read every 8 hours on Wi-Fi, keeping only the sport on your channels
  ([Guide.kt](app/src/main/java/dev/nuvioremote/watch/Guide.kt)). A channel whose programme is the game is under **Showing it**; one
  found only by its name, team or network is a **Maybe**; one with another game on is left out. Opening a game also asks an Xtream
  provider about the Maybes.
- **The right channel.** The pin on a channel uses it from now on for this game, a team's games or a network, or hides it from the game.
- **My teams.** Their games go first, with when they play next, and a notification 15 minutes before. Any other game has its own
  *Remind me*. Teams and channel picks made in the launcher come along with its Setup Sync.
- **Scoring, Stats, Table** on a game's page, and each league's table from its heading.

## TV app settings (3.37, Nuvio Launcher since 3.52)

More → Launcher settings: the TV app's settings on the phone, grouped and searchable, optionally with a restart so they show at once.

- **Nuvio Launcher (1.2.5 or newer).** Read from and saved to the copy its Setup Sync keeps for your Nuvio account, so sign
  in here with the TV's account and have Setup Sync on. A change reaches every TV that syncs. Only plain choices are listed;
  playlists, logins, VPN and favorites in the copy go back untouched (`LauncherSettings.kt`). If something goes wrong, the
  launcher has *Restore Earlier Copy* under Settings → Live TV → Setup Sync.
- **Notflix Launcher.** Straight on the box, through its shell-only `PhoneSettingsProvider`
  (`content call ... --method export|apply`), so it needs a Notflix build that has it.
- **Nuvio** keeps its settings sealed inside the app, so they can't be edited from outside.

## Home & speed (3.36)

More → **Home screen & speed**, per box:

- **Launcher picker.** Every launcher on the box, with the one Home opens now. Tap one to make it Home.
- **Make Notflix the only launcher.** Sets Notflix Launcher as Home, grants it `WRITE_SECURE_SETTINGS` (so it keeps
  itself Home after updates), notification access, keeps it running, then checks Home really opens Notflix. Only
  then does it disable the stock launcher (Google TV, Android TV Home, Leanback) and, by default, uninstall it for
  the TV's user so it stays gone after a restart. If the check fails it stops with the stock launcher untouched.
  Same commands as Notflix's own setup page.
- **Bring back the TV's launcher.** `install-existing` + `pm enable` for the stock launchers, then Home again.
- **Tune-up.** Animations Normal / Fast / Off; turn off Google background extras (recommendations, Play Games,
  Play Movies, feedback and so on; never casting, Play Store, Play Services or voice); compile Notflix, Nuvio and the
  players ahead of time; free memory; compile every app (`bg-dexopt-job`). **Undo tune-up** turns it all back.

## A notification that stays open (3.53)

More → **Remote & notification** → *Always open* (Android 16 and newer). Samsung folds every ordinary notification
and lets no app change that; only a live update stays open. Android draws those, with room for three buttons: the arrows
and volume are in the full remote, a tap on it away.

## Watch party

1. Tap the party button (two people) at the top, tick the TVs, and turn on **Party mode**.
2. Search and open a title as usual; **Watch party** on its page (or an episode) asks for the source:
   - **A source from your addons.** Add the Stremio addons you use (their manifest link, set up with your debrid
     service: Torrentio, Comet, MediaFusion…) under *Addons for sources*. The phone lists their links; the one you pick
     plays on every TV. On the TV boxes it opens in **Nuvio** itself (3.53): signed in here and on the box, the phone
     hosts a Nuvio Watch Together for a few seconds, invites the box, shares that source, presses OK on it, and closes
     the room once Nuvio holds the video at the right spot ([NuvioRoom](app/src/main/java/dev/nuvioremote/party/NuvioRoom.kt)).
     When Nuvio doesn't come in, or with *Play in Nuvio on TV boxes* off, it's
     [Just Player](https://play.google.com/store/apps/details?id=com.brouken.player) or VLC (keep one installed on each).
     Torrents without debrid can't be opened by a TV on its own and are greyed out.
   - **Pick it in Nuvio on each TV.** Nuvio opens its own source list on every TV; choose the same source on each.
3. Each TV is held as soon as it starts. When all are in, they're put at the same spot and started together. The
   party bar and the notification show how each TV is doing, with play/pause and ±10 s for all of them. In Nuvio, the
   next episode lines up again by itself; with a source from the phone, **Next** in the party sheet picks the next one.

How it stays in sync ([party/](app/src/main/java/dev/nuvioremote/party), [sync/](app/src/main/java/dev/nuvioremote/sync)):

- **On each TV, a small helper** ([TvAgent.kt](app/src/main/java/dev/nuvioremote/agent/TvAgent.kt)). The phone pushes
  its own APK to the TV over ADB and starts one class from it with `app_process`, as the shell user (the way scrcpy runs
  its server). It talks to the player's media session: the exact position, and seeks and speed changes straight to the
  player. Android TV 10 and later allow this; on older TVs the party falls back to play/pause keys and `dumpsys`.
- **On the phone, a clock** for the party. Every second each TV is compared with it: a small drift is nudged away by
  playing 5% faster or slower (no jump on screen, same pitch; the way Nuvio's own watch party does it), a big one is a
  seek, aimed a little ahead for the time the player takes to play again (learned per TV). A TV that can't change speed
  is paused for a moment when it's ahead.
- **The other way round**: a TV paused, resumed or moved by its own remote moves the party's clock, and the others
  follow.
- **Binge mode when casting** (on by default, switch in the source sheet, the casting sheet and the quick panel): two
  minutes before an episode ends the phone finds the next one and a source like this one, and plays it on the same TV
  after a 10 s countdown (Cancel stops it). Stopping the TV partway doesn't count as an ending.
- It runs in the remote's foreground service, with the CPU and Wi-Fi kept awake while the party lasts, so it keeps
  going with the phone locked in your pocket. It ends from the party sheet or the notification's ✕, or on its own after
  30 minutes with nothing playing.

## Setup

1. On the TV: Settings → System → About → press *Android TV OS build* 7 times; then Developer options → turn on
   **USB debugging**.
2. Phone and TV on the same Wi-Fi. Open Nuvio Remote: the TV shows up under **Nearby TVs**.
3. The first time you open something, the TV asks **Allow USB debugging?** for the phone: tick *Always allow*.

USB debugging stays on for this to work: anything you allowed on the TV can control it.

## Download

Get the APK from the [latest-build pre-release](../../releases/tag/latest-build): every build replaces it, signed
with the same key, so a new version installs over the old one. (Each build's run in Actions also has it as an artifact,
in a zip.)

## Build

```bash
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

Kotlin, Jetpack Compose with Material 3 Expressive and Material You colors, minSdk 26.

A release (`assembleRelease`) is signed when `KEYSTORE_FILE`, `KEYSTORE_PASSWORD` and `KEY_ALIAS` are set, as the
[release workflow](.github/workflows/release.yml) does from the repo's secrets; `VERSION_NAME` and `VERSION_CODE`
come from the tag and the run number.
