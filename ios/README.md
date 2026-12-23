# Nuvio Remote for iPad

A native SwiftUI version of Nuvio Remote, laid out for the iPad (works on iPhone too). It talks to the same things
the Android app does:

- **Android TV boxes** over their own ADB on port 5555 (the iPad has its own key; the TV asks "Allow USB debugging?"
  once). Found on the Wi-Fi by Bonjour (`_androidtvremote2._tcp` for the name, `_adb._tcp` for debugging), or added
  by address.
- **Nuvio Desktop** (Mac and Windows builds with the remote receiver, port 7171), found by sweeping the Wi-Fi.
- **Your Nuvio account** (api.nuvio.tv) for Continue Watching, and **Cinemeta** for browsing and search.

## What's in it

- Sidebar with Home (billboard and rows), Search, Continue Watching, Remote, TVs & Computers, TV Tools, Settings.
- The remote stays open on the right while you browse (toggle it in the toolbar).
- D-pad with hold-to-repeat, or a swipe pad; media and volume keys; typing and Search on the TV.
- Hardware keyboard as the remote: arrows, Return (OK), Esc (Back), Space (play/pause), H (Home), +/- volume.
- Now playing from the TV's media session or Nuvio Desktop's state.
- TV Tools: screenshot of the TV's screen, its apps (launch any), Watch Together code, add an addon, Live TV, sleep/wake.
- Notflix look with the six accent colours.
- **Update check**: on opening (at most every 4 hours) and by hand, against the `ipad-latest` release.

## Watch party

The iPad can be one of the screens in the Android app's watch party, next to the TVs. Open **Watch Party** in the sidebar
(it keeps the iPad awake), then on the phone tick the iPad in the party's TV list (Android app 3.40 or newer).

- The iPad answers like a smart TV's own player (DLNA AVTransport on port 7272, announced as `_nuvioscreen._tcp`), so
  the phone's party engine lines it up like any TV. It also reports exact times and takes the 5% speed nudges.
- The video is played by mpv ([MPVKit](https://github.com/mpvkit/MPVKit)): MKV, HEVC, AC3/DTS, subtitles, straight from the source.
- Pausing or jumping on the iPad takes the TVs along. Closing the player or leaving the app doesn't: the iPad catches
  up when it's back.
- **Sound timing** shifts one iPad earlier or later, for TVs whose sound comes late.
- `tests/party_test.py` runs all of this in the simulator on an MKV, on every push.

## Nuvio Party (iPadOS 15 and 16)

A second app, `NuvioParty`, is only the watch party screen, for iPads too old for this one (iPad Air 2, mini 4). It's in the same release
(`NuvioParty-iPadOS15.ipa`) and the same SideStore source. If the graphics chip can't draw the usual way it switches to OpenGL by itself.
These iPads have no HEVC decoder: 1080p H.264 sources play best.

## Install

Every push under `ios/` builds an unsigned `.ipa` on GitHub Actions and publishes it to the `ipad-latest` release:

- IPA: https://github.com/skaterdav21/NuvioRemote/releases/download/ipad-latest/NuvioRemote-iPad.ipa
- SideStore / AltStore source: https://github.com/skaterdav21/NuvioRemote/releases/download/ipad-latest/altstore-source.json

Add the source in SideStore or AltStore and they install, re-sign and update it. Sideloadly works too with the .ipa.

## Build locally

```
brew install xcodegen
cd ios && xcodegen generate && open NuvioRemote.xcodeproj
```
