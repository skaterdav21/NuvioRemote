# Nuvio Desktop with Nuvio Remote's receiver

The official Nuvio Desktop (macOS and Windows), unchanged except for one small addition: a receiver the
Nuvio Remote phone app talks to over your Wi-Fi.

With it, the phone can:

- find the computer by itself (Home shows it under the TVs playing now),
- open a title's page in Nuvio on the computer (the computer button on a title's page),
- join a Watch Together party by its code (TVs with Notflix Launcher or Nuvio Launcher join the same way),
- add an addon,
- drive the player: play/pause, 10 s back and ahead, volume, back, subtitles, audio, episodes.

## Get it

Download from the `desktop-latest` release of this repo:

- `Nuvio-Desktop-Remote-macOS-x86_64.dmg`: Intel Macs (the 2019 MacBook Pro)
- `Nuvio-Desktop-Remote-macOS-arm64.dmg`: Apple silicon Macs
- `Nuvio-Desktop-Remote-Windows-x64.msi`: Windows PCs

The Mac build isn't signed: the first time, right-click Nuvio in Applications and choose Open (or run
`xattr -dr com.apple.quarantine /Applications/Nuvio.app`). Windows SmartScreen may ask too: More info, Run anyway.

If Nuvio offers to update itself, that installs the official build without the receiver; get the new one from
this release instead (it is rebuilt when the receiver changes or on request).

## How it works

`src/desktopMain/kotlin/com/nuvio/app/remote/RemoteReceiver.kt` is copied into the Nuvio Desktop source and
started from `main()` by `patch.py`. It listens on port 7171 (local network only):

| Request | Does |
|---|---|
| `GET /nuvio-remote` | says who it is (the phone's search) |
| `POST /open` with a `nuvio://` or `stremio://` link | opens it in Nuvio |
| `POST /command` with `play_pause`, `seek_back`, `seek_forward`, `volume_up`, `volume_down`, `back`, `subtitles`, `audio`, `episodes`, `sources`, `chrome` | the player's own command |

The build (`.github/workflows/desktop.yml`) checks out a pinned Nuvio Desktop release (`UPSTREAM_REF`), adds the
receiver and builds on GitHub's macOS and Windows machines. To follow a newer Nuvio Desktop, change `UPSTREAM_REF`.
