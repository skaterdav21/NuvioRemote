# Nuvio Remote for Windows

A PC as a screen in the watch party the Android app runs, next to the TVs, iPads and tablets. Video by mpv (MKV, HEVC, Dolby, DTS,
subtitles). It answers like a smart TV (DLNA AVTransport, port 7272) and is found by Bonjour (`_nuvioscreen._tcp`) or the phone's TV search.

- Space, arrows, F (full screen), Esc; or the on-screen controls. Pausing or jumping takes the TVs along.
- "Start with Windows and wait in the tray": it's always ready, and opens when a party starts.
- Updates itself from the `windows-latest` release (every 4 hours, never during a video). Push to the `windows` branch to release.
- `tests/party_test.py` installs it and plays an MKV on it, on every push.
- Log: `%AppData%\NuvioRemote\log.txt`.
