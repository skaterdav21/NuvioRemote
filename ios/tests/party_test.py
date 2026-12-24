"""Plays a real MKV (HEVC, AC3, a subtitle track) on the app in the simulator, controlled like the phone does."""
import base64, http.server, json, os, re, socket, subprocess, sys, threading, time, urllib.error, urllib.request
from xml.sax.saxutils import escape

UDID, APP, PORT, FILES = os.environ["UDID"], os.environ["APP"], 7272, 8099
EXTRA, PREFIX = os.environ.get("EXTRA", "").split(), os.environ.get("PREFIX", "")
os.makedirs("media", exist_ok=True)
open("media/s.srt", "w").write("1\n00:00:01,000 --> 00:01:50,000\nSubtitle from the MKV\n")
subprocess.run("ffmpeg -y -loglevel error -f lavfi -i testsrc2=size=1280x720:rate=24:duration=120 -f lavfi -i sine=frequency=440:duration=120 "
               "-i media/s.srt -c:v libx265 -preset ultrafast -x265-params log-level=error:keyint=240 -pix_fmt yuv420p10le -c:a ac3 -c:s srt "
               "-metadata:s:a:0 language=eng -metadata:s:s:0 language=eng media/movie.mkv", shell=True, check=True)
# YouTube's kind: a playlist of qualities, the sound apart. As the phone passes it on (one quality), and as it comes (24).
for kind, opts in (("v", "-an -c:v libx264 -profile:v high -preset ultrafast -g 48"), ("a", "-vn -c:a aac")):
    subprocess.run(f"ffmpeg -y -loglevel error -i media/movie.mkv -t 60 -sn {opts} -pix_fmt yuv420p -f hls -hls_time 5 -hls_playlist_type vod -hls_segment_filename media/{kind}%d.ts media/{kind}.m3u8", shell=True, check=True)
sound = '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English original",DEFAULT=YES,AUTOSELECT=YES,LANGUAGE="en",URI="a.m3u8"\n'
quality = '#EXT-X-STREAM-INF:BANDWIDTH={},CODECS="avc1.64001f,mp4a.40.2",RESOLUTION=1280x720,FRAME-RATE=24,AUDIO="a"\nv.m3u8{}\n'
open("media/one.m3u8", "w").write("#EXTM3U\n#EXT-X-INDEPENDENT-SEGMENTS\n" + sound + quality.format(2000000, ""))
open("media/many.m3u8", "w").write("#EXTM3U\n" + sound + "".join(quality.format(2000000 + i, f"?{i}") for i in range(24)))
seen = []

class Files(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        seen.append(dict(self.headers))
        if self.path == "/hop.mkv":                 # addons send you on to the debrid server
            self.send_response(302); self.send_header("Location", "/movie.mkv"); self.end_headers(); return
        name = self.path[1:].split("?")[0]
        if re.fullmatch(r"\w+\.(m3u8|ts)", name):
            time.sleep(.25)                          # the way out to the internet and back
            d = open("media/" + name, "rb").read()
            self.send_response(200); self.send_header("Content-Length", str(len(d))); self.end_headers()
            try: self.wfile.write(d)
            except OSError: pass
            return
        if self.path != "/movie.mkv": self.send_error(404); return
        d = open("media/movie.mkv", "rb").read()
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
def shot(n): subprocess.run(["xcrun", "simctl", "io", UDID, "screenshot", f"shots/{PREFIX}{n}.png"], stderr=subprocess.DEVNULL)
def launch(): subprocess.run(["xcrun", "simctl", "launch", f"--stdout={os.getcwd()}/shots/app.log", f"--stderr={os.getcwd()}/shots/app.err", UDID, APP, "-startPane", "Watch Party", "-dim.after", "15", *EXTRA], check=True)

launch()
time.sleep(12)
shot("1-ready")
# Found by Bonjour.
p = subprocess.Popen(["dns-sd", "-B", "_nuvioscreen._tcp", "local."], stdout=subprocess.PIPE, text=True); time.sleep(4); p.kill()
out = p.stdout.read(); check("announced on the Wi-Fi", "_nuvioscreen._tcp." in out and "Add" in out)
p = subprocess.Popen(["dns-sd", "-Z", "_nuvioscreen._tcp", "local."], stdout=subprocess.PIPE, text=True); time.sleep(4); p.kill()
uid = re.search(r'id=([0-9a-f-]{36})', p.stdout.read()); check("its id is in the announcement", bool(uid))
desc = urllib.request.urlopen(f"http://127.0.0.1:{PORT}/nuvio/{uid[1] if uid else 'x'}/description.xml", timeout=8).read().decode()
check("describes itself as a player", "MediaRenderer:1" in desc and "<manufacturer>NuvioRemote</manufacturer>" in desc, tag(desc, "friendlyName"))
control = f"http://127.0.0.1:{PORT}" + re.search(r"<controlURL>([^<]*/av/control)</controlURL>", desc)[1]
check("nothing on yet", info() == "NO_MEDIA_PRESENT")

headers = base64.b64encode(json.dumps({"X-Party": "a, b"}).encode()).decode()
meta = f'<DIDL-Lite><item id="0"><dc:title>Test &amp; Movie</dc:title><desc id="h" nameSpace="urn:nuvioremote">{headers}</desc></item></DIDL-Lite>'
soap("SetAVTransportURI", CurrentURI=f"http://127.0.0.1:{FILES}/hop.mkv", CurrentURIMetaData=meta); soap("Play", Speed=1)
check("MKV plays, through a redirect", wait("PLAYING"))
check("request headers reach the server", any(h.get("X-Party") == "a, b" for h in seen))
check("length", abs(secs(tag(soap("GetPositionInfo"), "TrackDuration")) - 120) < 1)
time.sleep(1); a, ta = pos(); time.sleep(5); b, tb = pos()
check("plays at normal speed", abs((b - a) - (tb - ta)) < .25, f"{b-a:.2f}s in {tb-ta:.2f}s")
shot("2-playing")
soap("Pause", ); check("pause", wait("PAUSED_PLAYBACK", 5))
a, _ = pos(); time.sleep(2); b, _ = pos(); check("stands still when paused", a == b)
soap("Seek", Unit="REL_TIME", Target="0:01:00.500"); time.sleep(2); a, _ = pos()
check("jumps to the exact spot", abs(a - 60.5) < .1, f"{a:.3f}"); check("still paused after a jump", info() == "PAUSED_PLAYBACK")
shot("3-paused")
soap("Play", Speed=1); wait("PLAYING", 10); time.sleep(1)
soap("X_SetSpeed", Speed="1.05"); time.sleep(.5); a, ta = pos(); time.sleep(6); b, tb = pos(); rate = (b - a) / (tb - ta)
check("speeds up 5% to line up", 1.03 < rate < 1.07, f"{rate:.3f}"); check("says so", tag(soap("GetTransportInfo"), "CurrentSpeed").startswith("1.05"))
soap("X_SetSpeed", Speed="1")
soap("X_SetLevel", Level="0"); check("silent for another room", info() == "PLAYING"); soap("X_SetLevel", Level="100"); soap("X_Volume", Step="-5")
# Away and back: the phone has to be told, so it lines this iPad up instead of following it.
subprocess.run(["xcrun", "simctl", "launch", UDID, "com.apple.Preferences"], check=True)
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
soap("SetAVTransportURI", CurrentURI=f"http://127.0.0.1:{FILES}/none.mkv", CurrentURIMetaData=""); time.sleep(5)
check("a dead link is an error", tag(soap("GetTransportInfo"), "CurrentTransportStatus") == "ERROR_OCCURRED")
soap("SetAVTransportURI", CurrentURI=f"http://127.0.0.1:{FILES}/movie.mkv", CurrentURIMetaData=meta); check("the next video plays after that", wait("PLAYING"))
for name in ("one", "many"):
    soap("SetAVTransportURI", CurrentURI=f"http://127.0.0.1:{FILES}/{name}.m3u8", CurrentURIMetaData=meta); t = time.time()
    ok = wait("PLAYING", 60); t = time.time() - t
    if name == "one":
        check("a YouTube stream from the phone plays", ok, f"after {t:.1f}s")
        time.sleep(1); a, _ = pos(); time.sleep(4); b, _ = pos(); check("and moves", 3.5 < b - a < 4.5, f"{b-a:.2f}")
        soap("Seek", Unit="REL_TIME", Target="0:00:30.000"); time.sleep(4); a, _ = pos(); check("and jumps", 30 < a < 36, f"{a:.1f}"); shot("5b-youtube")
    else: print(f"  the same with 24 qualities: {'plays' if ok else 'nothing'} after {t:.1f}s")
try: soap("SetAVTransportURI", CurrentURI="file:///etc/hosts", CurrentURIMetaData=""); check("only takes web links", False)
except urllib.error.HTTPError as e: check("only takes web links", e.code == 500)
soap("Stop"); time.sleep(4); check("stop", info() == "NO_MEDIA_PRESENT"); shot("6-stopped")
def dimmed(): return tag(soap("GetTransportInfo"), "X_Dimmed")
soap("X_Dim", On="1"); time.sleep(1); check("the phone dims it, and still reaches it", dimmed() == "1"); shot("7-dimmed")
soap("SetAVTransportURI", CurrentURI=f"http://127.0.0.1:{FILES}/movie.mkv", CurrentURIMetaData=meta); wait("PLAYING"); check("a video brings it back up", dimmed() == "0")
time.sleep(18); check("not while a video plays", dimmed() == "0")
soap("Pause"); time.sleep(20); check("but when it's left paused", dimmed() == "1")
soap("X_Dim", On="0"); time.sleep(1); check("the phone brings it back", dimmed() == "0")
soap("Stop"); time.sleep(13); check("soon after a stop", dimmed() == "1" and info() == "NO_MEDIA_PRESENT"); shot("8-dimmed-by-itself")
print("headers seen:", [h.get("X-Party") for h in seen][:4])
subprocess.run("cat shots/app.log shots/app.err | cut -c1-220 | sort | uniq -c | sort -rn | head -40", shell=True)
print(f"{len(failures)} failed", failures); sys.exit(bool(failures))
