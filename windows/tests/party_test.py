"""Plays a real MKV (HEVC, AC3, a subtitle track) on the installed Windows app, controlled like the phone does."""
import base64, http.server, json, os, re, socket, subprocess, sys, threading, time, urllib.error, urllib.request
from xml.sax.saxutils import escape

PORT, FILES = 7272, 8099
EXE = os.path.expandvars(r"%LOCALAPPDATA%\Programs\Nuvio Remote\NuvioRemote.exe")
os.makedirs("shots", exist_ok=True)
os.makedirs("media", exist_ok=True)
open("media/s.srt", "w").write("1\n00:00:01,000 --> 00:01:50,000\nSubtitle from the MKV\n")
subprocess.run("ffmpeg -y -loglevel error -f lavfi -i testsrc2=size=1280x720:rate=24:duration=120 -f lavfi -i sine=frequency=440:duration=120 "
               "-i media/s.srt -c:v libx265 -preset ultrafast -x265-params log-level=error:keyint=240 -pix_fmt yuv420p10le -c:a ac3 -c:s srt "
               "-metadata:s:a:0 language=eng -metadata:s:s:0 language=eng media/movie.mkv", shell=True, check=True)
seen = []

class Files(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        seen.append(dict(self.headers))
        if self.path == "/hop.mkv":                 # addons send you on to the debrid server
            self.send_response(302); self.send_header("Location", "/movie.mkv"); self.end_headers(); return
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
def shot(n):
    from PIL import ImageGrab
    ImageGrab.grab().save(f"shots/{n}.png")

subprocess.run([os.path.abspath("out/NuvioRemote-Setup.exe"), "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"], check=True, timeout=300)
check("installs without questions, and opens", os.path.exists(EXE)); time.sleep(12); shot("1-ready")
from zeroconf import ServiceBrowser, Zeroconf
found = {}
class Seen:
    def add_service(self, z, t, n):
        i = z.get_service_info(t, n, 4000); found[n] = (i.parsed_addresses(), i.port, i.properties) if i else None
    def update_service(self, *a): pass
    def remove_service(self, *a): pass
z = Zeroconf(); ServiceBrowser(z, "_nuvioscreen._tcp.local.", Seen()); time.sleep(8); z.close()
print("  bonjour:", found); check("announced on the Wi-Fi", any(v and v[1] == PORT for v in found.values()))
u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); u.settimeout(3)
u.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
locs = set()
u.sendto(b'M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: "ssdp:discover"\r\nMX: 2\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n', ("239.255.255.250", 1900))
try:
    while True: locs.update(re.findall(rb"LOCATION: (\S+)", u.recv(4096)))
except OSError: pass
print("  tv search:", locs); check("answers a TV search", any(b"/nuvio/" in l for l in locs))
desc = urllib.request.urlopen(f"http://127.0.0.1:{PORT}/nuvio/description.xml", timeout=8).read().decode()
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
soap("X_SetSpeed", Speed="1"); soap("X_SetLevel", Level="0"); check("silent for another room", info() == "PLAYING"); soap("X_SetLevel", Level="100"); soap("X_Volume", Step="-5"); time.sleep(3); shot("4-again")
soap("Seek", Unit="REL_TIME", Target="0:01:56.000"); check("stops at the end", wait("STOPPED", 20)); check("and that's no error", tag(soap("GetTransportInfo"), "CurrentTransportStatus") == "OK"); shot("5-end")
soap("SetAVTransportURI", CurrentURI=f"http://127.0.0.1:{FILES}/none.mkv", CurrentURIMetaData=""); time.sleep(5)
check("a dead link is an error", tag(soap("GetTransportInfo"), "CurrentTransportStatus") == "ERROR_OCCURRED")
soap("SetAVTransportURI", CurrentURI=f"http://127.0.0.1:{FILES}/movie.mkv", CurrentURIMetaData=meta); check("the next video plays after that", wait("PLAYING"))
try: soap("SetAVTransportURI", CurrentURI="file:///etc/hosts", CurrentURIMetaData=""); check("only takes web links", False)
except urllib.error.HTTPError as e: check("only takes web links", e.code == 500)
soap("Stop"); time.sleep(4); check("stop", info() == "NO_MEDIA_PRESENT"); shot("6-stopped")
def running(): return "NuvioRemote.exe" in subprocess.run(["tasklist"], capture_output=True, text=True).stdout
# An update: the installer again, over the running app, as the app's own updater starts it.
p = subprocess.Popen([os.path.abspath("out/NuvioRemote-Setup.exe"), "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"]); time.sleep(3)
subprocess.run(["taskkill", "/IM", "NuvioRemote.exe"]); time.sleep(1)
if running(): subprocess.run(["taskkill", "/F", "/IM", "NuvioRemote.exe"])
check("updates over itself", p.wait(300) == 0); time.sleep(10)
check("and opens again", running() and info() == "NO_MEDIA_PRESENT"); shot("7-updated")
# The app's own updater: told it's build 0, it gets the published release, installs it and comes back.
subprocess.run(["taskkill", "/F", "/IM", "NuvioRemote.exe"]); time.sleep(2)
def pid():
    m = re.search(r"NuvioRemote\.exe\s+(\d+)", subprocess.run(["tasklist"], capture_output=True, text=True).stdout); return m and m[1]
old = os.path.getmtime(EXE)
subprocess.Popen([EXE], env={**os.environ, "NUVIOREMOTE_BUILD": "0"}); time.sleep(4); first = pid(); done = False
for _ in range(60):
    time.sleep(3)
    if pid() and pid() != first: done = True; break
time.sleep(8)
try: s = info()
except Exception as e: s = str(e)
check("finds, downloads and installs an update by itself", done and s == "NO_MEDIA_PRESENT", s); shot("8-self-updated")
log = os.path.expandvars(r"%APPDATA%\NuvioRemote\log.txt")
print(open(log, encoding="utf-8").read()[-5000:] if os.path.exists(log) else "no log")
print(f"{len(failures)} failed", failures); sys.exit(bool(failures))
