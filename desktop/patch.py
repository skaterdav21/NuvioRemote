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
