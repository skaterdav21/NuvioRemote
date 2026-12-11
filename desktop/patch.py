"""Adds Nuvio Remote's receiver to a Nuvio Desktop checkout: starts it with the app."""
import sys, pathlib
root = pathlib.Path(sys.argv[1])
main = root / "composeApp/src/desktopMain/kotlin/com/nuvio/app/Main.kt"
s = main.read_text()
anchor = "    handleDesktopLaunchArgs(args)\n"
assert anchor in s, "Main.kt changed upstream: update desktop/patch.py"
if "RemoteReceiver.start()" not in s:
    s = s.replace(anchor, anchor + "    com.nuvio.app.remote.RemoteReceiver.start()\n", 1)
    main.write_text(s)
print("patched", main)

# The player screen keeps RemotePlayer up to date (title ids, episode, position, playing) for GET /state.
ui = root / "composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeUi.kt"
u = ui.read_text()
anchor = "    val currentGestureFeedback = liveGestureFeedback ?: gestureFeedback\n"
assert anchor in u, "PlayerScreenRuntimeUi.kt changed upstream: update desktop/patch.py"
if "RemotePlayer.update(" not in u:
    hook = """    LaunchedEffect(parentMetaId, activeVideoId, seasonNumber, episodeNumber, playbackSnapshot.isPlaying, playbackSnapshot.positionMs / 2000L) {
        com.nuvio.app.remote.RemotePlayer.update(
            metaId = parentMetaId, type = parentMetaType, videoId = activeVideoId, title = runtime.title,
            season = seasonNumber, episode = episodeNumber, positionMs = playbackSnapshot.positionMs,
            durationMs = playbackSnapshot.durationMs, playing = playbackSnapshot.isPlaying,
        )
    }
    DisposableEffect(Unit) { onDispose { com.nuvio.app.remote.RemotePlayer.clear() } }

"""
    u = u.replace(anchor, hook + anchor, 1)
    ui.write_text(u)
print("patched", ui)

# This build's number (the workflow's run), for RemoteUpdater.
import os
num = int(os.environ.get("GITHUB_RUN_NUMBER", "0") or 0)
bf = root / "composeApp/src/desktopMain/kotlin/com/nuvio/app/remote/RemoteBuild.kt"
bf.write_text("package com.nuvio.app.remote\n\nobject RemoteBuild {\n    const val NUMBER = %d\n}\n" % num)
print("build", num)

# The official updater would install official builds (no receiver): off. RemoteUpdater updates from desktop-latest.
up = root / "composeApp/src/desktopMain/kotlin/com/nuvio/app/features/updater/AppUpdaterPlatform.desktop.kt"
t = up.read_text()
anchor = "        get() = currentOs != DesktopUpdaterOs.UNKNOWN && linuxInstallMethod != LinuxInstallMethod.FLATPAK\n"
if anchor in t:
    up.write_text(t.replace(anchor, "        get() = false\n", 1))
else:
    assert "get() = false" in t, "AppUpdaterPlatform.desktop.kt changed upstream: update desktop/patch.py"
print("patched", up)

# The update banner over the window.
s = main.read_text()
anchor = "                        MiddleClickAutoscroll { App() }\n"
assert anchor in s, "Main.kt window content changed upstream: update desktop/patch.py"
if "RemoteUpdateBanner()" not in s:
    s = s.replace(anchor, anchor + "                        com.nuvio.app.remote.RemoteUpdateBanner()\n", 1)
    main.write_text(s)
print("patched banner", main)
