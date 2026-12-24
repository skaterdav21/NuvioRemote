"""Plays a real MKV (H.264, E-AC3, a subtitle track) on the party screen in an emulator, controlled like the phone does."""
import base64, glob, http.server, json, os, re, socket, subprocess, sys, threading, time, urllib.error, urllib.request
from xml.sax.saxutils import escape

APP, PORT, FILES = "com.dave.nuvioremote", 7272, 8099
def adb(*a, **k): return subprocess.run(["adb", *a], capture_output=True, text=True, **k)
os.makedirs("shots", exist_ok=True)
os.makedirs("media", exist_ok=True)
open("media/s.srt", "w").write("1\n00:00:01,000 --> 00:01:50,000\nSubtitle from the MKV\n")
subprocess.run("ffmpeg -y -loglevel error -f lavfi -i testsrc2=size=1280x720:rate=24:duration=120 -f lavfi -i sine=frequency=440:duration=120 "
               "-i media/s.srt -c:v libx264 -preset ultrafast -g 240 -pix_fmt yuv420p -c:a eac3 -c:s srt "
               "-metadata:s:a:0 language=eng -metadata:s:s:0 language=eng media/movie.mkv", shell=True, check=True)
subprocess.run("ffmpeg -y -loglevel error -i media/movie.mkv -map 0:v -map 0:a -c:v copy -c:a aac media/aac.mkv && ffmpeg -y -loglevel error -i media/movie.mkv -map 0:v -c copy media/silent.mkv", shell=True, check=True)
seen = []

class Files(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        seen.append(dict(self.headers))
        if self.path == "/hop.mkv":                 # addons send you on to the debrid server
            self.send_response(302); self.send_header("Location", "/movie.mkv"); self.end_headers(); return
        if self.path not in ("/movie.mkv", "/aac.mkv", "/silent.mkv"): self.send_error(404); return
        d = open("media" + self.path, "rb").read()
        m = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        a = int(m[1]) if m else 0
        b = int(m[2]) if m and m[2] else len(d) - 1
        self.send_response(206 if m else 200)
        self.send_header("Accept-Ranges", "bytes"); self.send_header("Content-Length", str(b - a + 1))
        if m: self.send_header("Content-Range", f"bytes {a}-{b}/{len(d)}")
        self.end_headers()
        try: self.wfile.write(d[a:b + 1])
        except OSError: pass

threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", FILES), Files).serve_forever, daemon=True).start()
AV = "urn:schemas-upnp-org:service:AVTransport:1"
control = None
failures = []

def soap(action, **args):
    body = f'<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:{action} xmlns:u="{AV}"><InstanceID>0</InstanceID>' + "".join(f"<{k}>{escape(str(v))}</{k}>" for k, v in args.items()) + f"</u:{action}></s:Body></s:Envelope>"
    r = urllib.request.Request(control, body.encode(), {"SOAPACTION": f'"{AV}#{action}"', "Content-Type": "text/xml"})
    return urllib.request.urlopen(r, timeout=8).read().decode()

def tag(x, n):
    m = re.search(f"<{n}>(.*?)</{n}>", x, re.S); return m[1] if m else None
def secs(t): h, m, s = t.split(":"); return int(h) * 3600 + int(m) * 60 + float(s)
def info(): return tag(soap("GetTransportInfo"), "CurrentTransportState")
def pos():
    a = time.time(); x = soap("GetPositionInfo"); b = time.time(); return secs(tag(x, "RelTime")), (a + b) / 2
def wait(state, t=40):
    end = time.time() + t
    while time.time() < end:
        s = info()
        if s == state: return True
        time.sleep(.25)
    print("  last state", s); return False
def check(name, ok, note=""):
    print(("PASS " if ok else "FAIL ") + name, note, flush=True)
    if not ok: failures.append(name)
def shot(n): open(f"shots/{n}.png", "wb").write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
def launch(): print(adb("shell", "am", "start", "-W", "-n", f"{APP}/dev.nuvioremote.screen.PartyScreenActivity").stdout)

adb("root"); time.sleep(4); adb("wait-for-device")
print(adb("install", "-r", glob.glob("app/build/outputs/apk/release/*.apk")[0]).stdout)
adb("shell", "settings", "put", "global", "device_name", "Kitchen tablet"); adb("logcat", "-c")
launch(); adb("forward", f"tcp:{PORT}", f"tcp:{PORT}"); time.sleep(6); shot("1-ready")
desc = urllib.request.urlopen(f"http://127.0.0.1:{PORT}/nuvio/description.xml", timeout=8).read().decode()
check("describes itself as a player", "MediaRenderer:1" in desc and "<manufacturer>NuvioRemote</manufacturer>" in desc, tag(desc, "friendlyName"))
nsd = adb("shell", "dumpsys", "servicediscovery").stdout
check("announced on the Wi-Fi", "_nuvioscreen._tcp" in nsd)
control = f"http://127.0.0.1:{PORT}" + re.search(r"<controlURL>([^<]*/av/control)</controlURL>", desc)[1]
check("nothing on yet", info() == "NO_MEDIA_PRESENT")

headers = base64.b64encode(json.dumps({"X-Party": "a, b"}).encode()).decode()
meta = f'<DIDL-Lite><item id="0"><dc:title>Test &amp; Movie</dc:title><desc id="h" nameSpace="urn:nuvioremote">{headers}</desc></item></DIDL-Lite>'
soap("SetAVTransportURI", CurrentURI=f"http://10.0.2.2:{FILES}/hop.mkv", CurrentURIMetaData=meta); soap("Play", Speed=1)
check("MKV plays, through a redirect", wait("PLAYING"))
check("request headers reach the server", any(h.get("X-Party") == "a, b" for h in seen))
check("length", abs(secs(tag(soap("GetPositionInfo"), "TrackDuration")) - 120) < 1)
time.sleep(1); a, ta = pos(); time.sleep(5); b, tb = pos()
print(f"  with E-AC3 on the emulator's fake sound card: {(b-a)/(tb-ta):.2f}x")
shot("2-playing")
soap("Pause", ); check("pause", wait("PAUSED_PLAYBACK", 5))
time.sleep(1); a, _ = pos(); time.sleep(3); b, _ = pos(); check("stands still when paused", a == b, f"{a} then {b}")
soap("Seek", Unit="REL_TIME", Target="0:01:00.500"); time.sleep(2); a, _ = pos()
check("jumps to the exact spot", abs(a - 60.5) < .1, f"{a:.3f}"); check("still paused after a jump", info() == "PAUSED_PLAYBACK")
shot("3-paused")
soap("Play", Speed=1); wait("PLAYING", 10); time.sleep(1)
soap("X_SetSpeed", Speed="1.05"); time.sleep(.5)
check("says so", tag(soap("GetTransportInfo"), "CurrentSpeed").startswith("1.05"))
soap("X_SetSpeed", Speed="1")
# Away and back: the phone has to be told, so it lines this iPad up instead of following it.
adb("shell", "input", "keyevent", "KEYCODE_HOME")
for _ in range(20):
    time.sleep(1)
    try: s = info()
    except Exception as e: s = "asleep"
    if s in ("X_AWAY", "asleep"): break
check("away while another app is open", s in ("X_AWAY", "asleep"), s)
launch(); time.sleep(3)
s = info(); check("tells the phone it was away", s == "X_AWAY", s); check("then plays on", wait("PLAYING", 15))
time.sleep(2); shot("4-back")
soap("Seek", Unit="REL_TIME", Target="0:01:56.000"); check("stops at the end", wait("STOPPED", 20)); shot("5-end")
soap("SetAVTransportURI", CurrentURI=f"http://10.0.2.2:{FILES}/none.mkv", CurrentURIMetaData="")
for _ in range(20):
    time.sleep(1)
    if info() == "STOPPED": break
check("a dead link is an error", tag(soap("GetTransportInfo"), "CurrentTransportStatus") == "ERROR_OCCURRED")
soap("SetAVTransportURI", CurrentURI=f"http://10.0.2.2:{FILES}/movie.mkv", CurrentURIMetaData=meta); check("the next video plays after that", wait("PLAYING"))
def rate(t=8): a, ta = pos(); time.sleep(t); b, tb = pos(); return (b - a) / (tb - ta)
for f in ("aac", "silent"):
    soap("SetAVTransportURI", CurrentURI=f"http://10.0.2.2:{FILES}/{f}.mkv", CurrentURIMetaData=""); wait("PLAYING"); time.sleep(3)
    r = rate()
    if f == "aac": print(f"  with AAC on the emulator's fake sound card: {r:.2f}x")
    else:
        check("plays at normal speed (no sound card involved)", .98 < r < 1.02, f"{r:.3f}")
        soap("X_SetSpeed", Speed="1.05"); time.sleep(1); r = rate(); check("speeds up 5% to line up", 1.03 < r < 1.07, f"{r:.3f}")
try: soap("SetAVTransportURI", CurrentURI="file:///etc/hosts", CurrentURIMetaData=""); check("only takes web links", False)
except urllib.error.HTTPError as e: check("only takes web links", e.code == 500)
soap("Stop"); time.sleep(4); check("stop", info() == "NO_MEDIA_PRESENT"); shot("6-stopped")
log = adb("logcat", "-d").stdout
check("sound the device can't decode goes through FFmpeg", "FfmpegAudioRenderer" in log)
for l in [l for l in log.splitlines() if "AndroidRuntime" in l or "ExoPlayer" in l or "fmpeg" in l or "CCodec" in l and " E " in l][:40]: print("  ", l[:200])
def bright():
    m = re.findall(r"sbrt=([0-9.]+)|screenBrightness=([0-9.]+)", adb("shell", "dumpsys", "window", "windows").stdout); return m
soap("X_Dim", On="1"); time.sleep(2); on = bright(); shot("8-dimmed"); check("the phone dims the screen", any(float(a or b) == 0 for a, b in on), on)
check("and still reaches it", info() == "NO_MEDIA_PRESENT")
soap("SetAVTransportURI", CurrentURI=f"http://10.0.2.2:{FILES}/movie.mkv", CurrentURIMetaData=meta); wait("PLAYING"); time.sleep(1)
check("a video brings it back up", not any(float(a or b) == 0 for a, b in bright()), bright()); soap("Stop"); time.sleep(1)
print(f"{len(failures)} failed", failures); sys.exit(bool(failures))
