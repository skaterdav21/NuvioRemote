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
