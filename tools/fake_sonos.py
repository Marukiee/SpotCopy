#!/usr/bin/env python3
"""Pretend Sonos speakers (Living Room and Kitchen) for trying SpotCopy's Sonos without real ones.

    python3 tools/fake_sonos.py [advertise-host]     # ports 1400 and 1401 on 127.0.0.1

advertise-host is how the phone reaches this computer (10.0.2.2 from an emulator, the default). FAKE_SONOS_DELAY=<s>
makes Play and Pause answer that much later, as a slow speaker, to try what the app shows meanwhile. Every UPnP call is
printed (stream tokens hidden). A song "plays" for 40 seconds, then the speaker stops, as at the end of a track.
When a song's address points at the phone (an emulator's 10.0.2.x), the test fetch goes through an
"adb forward tcp:<port> tcp:<port>" on 127.0.0.1 instead.

FAKE_SONOS_OTHERS=1 adds speakers that play something else, as another app or the Sonos app would (for Keep playing
this): Bedroom and Study (ports 1402 and 1403, one group) play a Sonos queue of made-up songs, each three minutes, and
Kitchen has a made-up Spotify song paused. Next and Previous move through that queue; covers are plain coloured squares.
"""
import html, os, re, struct, sys, threading, time, urllib.request, zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ADV = sys.argv[1] if len(sys.argv) > 1 else "10.0.2.2"
OTHERS = os.environ.get("FAKE_SONOS_OTHERS") == "1"
ROOMS = {1400: dict(uuid="RINCON_FAKE0001", name="Living Room"), 1401: dict(uuid="RINCON_FAKE0002", name="Kitchen")}
if OTHERS:
    ROOMS[1402] = dict(uuid="RINCON_FAKE0003", name="Bedroom")
    ROOMS[1403] = dict(uuid="RINCON_FAKE0004", name="Study")
for r in ROOMS.values():
    r.update(coordinator=r["uuid"], uri="", meta="", media="", state="STOPPED", started=0.0, offset=0.0, volume=30, queue=None, track=0)
LENGTH = 40.0

# Made-up songs (title, artist, album, seconds, cover colour).
QUEUE = [
    ("Night Signal", "Kestrel Bay", "Harbour Lights", 180, (38, 92, 140)),
    ("Paper Moons", "The Lantern Club", "Slow Fires", 180, (150, 70, 60)),
    ("Northbound", "Kestrel Bay", "Harbour Lights", 180, (38, 92, 140)),
    ("Glass Rivers", "Ada Vale", "Open Water", 180, (60, 130, 90)),
]
SPOTIFY = [("Copper Moon", "Ruby Ash", "Copper Moon", 200, (170, 120, 40))]

if OTHERS:
    bed = ROOMS[1402]
    bed.update(queue=QUEUE, track=0, media="x-rincon-queue:RINCON_FAKE0003#0", state="PLAYING", started=time.time(), offset=52.0)
    ROOMS[1403]["coordinator"] = bed["uuid"]
    kitchen = ROOMS[1401]
    kitchen.update(queue=SPOTIFY, track=0, media="x-sonos-vli:RINCON_FAKE0002:2,spotify:fake", state="PAUSED_PLAYBACK", offset=71.0)


def log(port, text):
    print(f"[{ROOMS[port]['name']}] " + re.sub(r"([?&](t|s|u)=)[^&\s<]+", r"\1***", text), flush=True)


def length(r):
    return float(r["queue"][r["track"]][3]) if r["queue"] else LENGTH


def position(r):
    if r["state"] == "PLAYING":
        p = r["offset"] + time.time() - r["started"]
        if p >= length(r):
            if r["queue"]:
                # A queue goes on to its next song, as a speaker's own queue does.
                r.update(track=(r["track"] + 1) % len(r["queue"]), offset=0.0, started=time.time())
                return 0.0
            r.update(state="STOPPED", offset=0.0)
            return 0.0
        return p
    return r["offset"]


def hms(s):
    s = int(s)
    return f"{s // 3600}:{s // 60 % 60:02d}:{s % 60:02d}"


def queue_meta(r):
    title, artist, album, _, _ = r["queue"][r["track"]]
    e = html.escape
    return ('<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" '
            'xmlns:r="urn:schemas-rinconnetworks-com:metadata-1-0/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/">'
            f'<item id="-1" parentID="-1" restricted="true"><res protocolInfo="sonos.com-http:*:audio/mpeg:*">x-sonos-http:fake{r["track"]}.mp3</res>'
            f'<upnp:albumArtURI>/art/{r["track"] if r["queue"] is QUEUE else 9}.png</upnp:albumArtURI><upnp:class>object.item.audioItem.musicTrack</upnp:class>'
            f'<dc:title>{e(title)}</dc:title><dc:creator>{e(artist)}</dc:creator><upnp:album>{e(album)}</upnp:album></item></DIDL-Lite>')


def png(rgb, size=300):
    """A plain square in one colour, a little lighter towards the top, as a made-up cover."""
    rows = b""
    for y in range(size):
        f = 1.15 - 0.3 * y / size
        c = bytes(min(255, int(v * f)) for v in rgb)
        rows += b"\x00" + c * size
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def probe(port, url):
    """Fetch the first bytes of a song the way a speaker would, to show it can be reached."""
    real = re.sub(r"http://10\.0\.2\.\d+:", "http://127.0.0.1:", url)
    try:
        with urllib.request.urlopen(urllib.request.Request(real, headers={"Range": "bytes=0-1023"}), timeout=5) as r:
            log(port, f"  fetched the song: {r.status} {r.headers.get('Content-Type')} {len(r.read())} bytes")
    except Exception as e:
        log(port, f"  could not fetch the song: {e}")


def topology():
    groups = {}
    for port, r in ROOMS.items():
        groups.setdefault(r["coordinator"], []).append((port, r))
    out = "<ZoneGroupState><ZoneGroups>"
    for coord, members in groups.items():
        out += f'<ZoneGroup Coordinator="{coord}" ID="{coord}:1">'
        for port, r in members:
            out += f'<ZoneGroupMember UUID="{r["uuid"]}" Location="http://{ADV}:{port}/xml/device_description.xml" ZoneName="{r["name"]}"/>'
        out += "</ZoneGroup>"
    return out + "</ZoneGroups></ZoneGroupState>"


def handler_for(port):
    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def send(self, body, kind="text/xml"):
            data = body if isinstance(body, bytes) else body.encode()
            self.send_response(200)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            r = ROOMS[port]
            if self.path.startswith("/xml/device_description.xml"):
                return self.send(f"<root><device><roomName>{r['name']}</roomName><modelName>Sonos One (pretend)</modelName><UDN>uuid:{r['uuid']}</UDN></device></root>")
            m = re.match(r"/art/(\d+)\.png", self.path)
            if m:
                n = int(m.group(1))
                rgb = SPOTIFY[0][4] if n == 9 else QUEUE[n % len(QUEUE)][4]
                return self.send(png(rgb), "image/png")
            self.send_response(404); self.end_headers()

        def do_POST(self):
            r = ROOMS[port]
            body = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode()
            action = (self.headers.get("SOAPACTION") or "").strip('"').split("#")[-1]
            args = {k: html.unescape(v) for k, v in re.findall(r"<(\w+)>(.*?)</\1>", body.split(action, 1)[-1], re.S)}
            if not action.startswith("Get"):
                log(port, action + " " + " ".join(f"{k}={v[:90]}" for k, v in args.items() if k != "InstanceID"))
            out = {}
            if action == "SetAVTransportURI":
                uri = args.get("CurrentURI", "")
                if uri.startswith("x-rincon:"):
                    r["coordinator"] = uri[9:]
                else:
                    r.update(uri=uri, media=uri, meta=args.get("CurrentURIMetaData", ""), state="STOPPED", offset=0.0, queue=None, track=0)
                    threading.Thread(target=probe, args=(port, uri), daemon=True).start()
            elif action == "BecomeCoordinatorOfStandaloneGroup":
                r["coordinator"] = r["uuid"]
            elif action == "Play":
                time.sleep(float(os.environ.get("FAKE_SONOS_DELAY", "0")))
                r.update(state="PLAYING", started=time.time())
            elif action == "Pause":
                time.sleep(float(os.environ.get("FAKE_SONOS_DELAY", "0")))
                r.update(offset=position(r), state="PAUSED_PLAYBACK")
            elif action == "Stop":
                r.update(offset=0.0, state="STOPPED")
            elif action in ("Next", "Previous"):
                if r["queue"]:
                    step = 1 if action == "Next" else -1
                    r.update(track=(r["track"] + step) % len(r["queue"]), offset=0.0, started=time.time())
            elif action == "Seek":
                h, m, s = (int(x) for x in args.get("Target", "0:00:00").split(":"))
                r.update(offset=float(h * 3600 + m * 60 + s), started=time.time())
            elif action == "GetPositionInfo":
                p = position(r)
                if r["queue"]:
                    out = dict(Track=str(r["track"] + 1), TrackDuration=hms(length(r)), RelTime=hms(p), TrackURI=html.escape(f"x-sonos-http:fake{r['track']}.mp3"),
                               TrackMetaData=html.escape(queue_meta(r)))
                else:
                    out = dict(Track="1", TrackDuration=hms(LENGTH) if r["uri"] else "0:00:00", RelTime=hms(p), TrackURI=html.escape(r["uri"]),
                               TrackMetaData=html.escape(r["meta"]))
            elif action == "GetMediaInfo":
                out = dict(NrTracks=str(len(r["queue"] or [1])), CurrentURI=html.escape(r["media"]))
            elif action == "GetTransportInfo":
                position(r)
                out = dict(CurrentTransportState=r["state"], CurrentTransportStatus="OK", CurrentSpeed="1")
            elif action == "GetVolume":
                out = dict(CurrentVolume=str(r["volume"]))
            elif action == "SetVolume":
                r["volume"] = int(args.get("DesiredVolume", r["volume"]))
            elif action == "GetZoneGroupState":
                out = dict(ZoneGroupState=html.escape(topology()))
            urn = "urn:schemas-upnp-org:service:" + ("ZoneGroupTopology:1" if "ZoneGroup" in action else "RenderingControl:1" if "Volume" in action else "AVTransport:1")
            fields = "".join(f"<{k}>{v}</{k}>" for k, v in out.items())
            self.send(f'<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>'
                      f'<u:{action}Response xmlns:u="{urn}">{fields}</u:{action}Response></s:Body></s:Envelope>')
    return H


for p in ROOMS:
    threading.Thread(target=ThreadingHTTPServer(("127.0.0.1", p), handler_for(p)).serve_forever, daemon=True).start()
print("Pretend Sonos: " + ", ".join(f"{r['name']} on {p}" for p, r in ROOMS.items()) + f"; the phone sees them at {ADV}", flush=True)
while True:
    time.sleep(3600)
