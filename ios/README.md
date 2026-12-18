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
