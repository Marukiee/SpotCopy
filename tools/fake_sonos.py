#!/usr/bin/env python3
"""Pretend Sonos speakers (Living Room and Kitchen) for trying SpotCopy's Sonos without real ones.

    python3 tools/fake_sonos.py [advertise-host]     # ports 1400 and 1401 on 127.0.0.1

advertise-host is how the phone reaches this computer (10.0.2.2 from an emulator, the default). FAKE_SONOS_DELAY=<s>
makes Play and Pause answer that much later, as a slow speaker, to try what the app shows meanwhile. Every UPnP call is
printed (stream tokens hidden). When a song's address points at the phone (an emulator's 10.0.2.x), the test fetch goes
through an "adb forward tcp:<port> tcp:<port>" on 127.0.0.1 instead.

Each room has a Sonos queue, as a real speaker: AddURIToQueue, RemoveAllTracksFromQueue, RemoveTrackRangeFromQueue,
RemoveTrackFromQueue, ReorderTracksInQueue (numbers as before the change, the song that plays keeps playing), SetAVTransportURI x-rincon-queue:<uuid>#0, Seek TRACK_NR, Browse of Q:0, GetTransportSettings and SetPlayMode. The
song metadata sent with AddURIToQueue is read with a real XML parser, so an escaping mistake fails loudly. The queue
plays on by itself, also when the phone is gone. A song lasts as long as its res duration says (40 s without one);
FAKE_SONOS_LENGTH=<s> makes every song that long, for quick tests. A single stream (SetAVTransportURI with an http
address) plays once and stops.

FAKE_SONOS_OTHERS=1 adds speakers that play something else, as another app or the Sonos app would (for Keep playing
this): Bedroom and Study (ports 1402 and 1403, one group) play a Sonos queue of five songs, each three minutes, looping.
The first two are streams from the pretend Navidrome (FAKE_SONOS_ND, default http://10.0.2.2:4544) with the library's
song ids, the fourth has a library song's title and artist but a file address, the others are made up. Kitchen has a
made-up Spotify song paused. Covers are plain coloured squares.
"""
import html, os, random, re, struct, sys, threading, time, urllib.request, zlib
import xml.etree.ElementTree as ET
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ADV = sys.argv[1] if len(sys.argv) > 1 else "10.0.2.2"
OTHERS = os.environ.get("FAKE_SONOS_OTHERS") == "1"
ND = os.environ.get("FAKE_SONOS_ND", "http://10.0.2.2:4544")
FIXED = float(os.environ["FAKE_SONOS_LENGTH"]) if os.environ.get("FAKE_SONOS_LENGTH") else None
LENGTH = 40.0
LOCK = threading.RLock()

ROOMS = {1400: dict(uuid="RINCON_FAKE0001", name="Living Room"), 1401: dict(uuid="RINCON_FAKE0002", name="Kitchen")}
if OTHERS:
    ROOMS[1402] = dict(uuid="RINCON_FAKE0003", name="Bedroom")
    ROOMS[1403] = dict(uuid="RINCON_FAKE0004", name="Study")
for r in ROOMS.values():
    r.update(coordinator=r["uuid"], media="", stream=None, state="STOPPED", started=0.0, offset=0.0, volume=30, queue=[], track=0,
             mode="NORMAL", loop=False)
BY_UUID = {r["uuid"]: r for r in ROOMS.values()}
COLOURS = [(38, 92, 140), (150, 70, 60), (60, 130, 90), (120, 80, 150), (170, 120, 40)]


def nd(song_id):
    return f"{ND}/rest/stream?u=mark&t=fake&s=fake&v=1.16.1&c=PixelPlayer&id={song_id}&format=raw"


def song(title, artist, album, seconds, uri, art):
    return dict(title=title, artist=artist, album=album, seconds=seconds, uri=uri, art=art)


if OTHERS:
    # Another app's queue: two Navidrome streams of library songs, one library song by title and artist only, two made up.
    bed = ROOMS[1402]
    bed.update(media="x-rincon-queue:RINCON_FAKE0003#0", state="PLAYING", started=time.time(), offset=52.0, loop=True, queue=[
        song("Night Signal", "Kestrel Bay", "Midnight Arcade", 180, nd("kestrel_bay_midnight_arcade_0"), "/art/0.png"),
        song("Late Train to Lisbon", "Odile Brandt Trio", "Blue Hour Sessions", 180, nd("odile_brandt_trio_blue_hour_sessions_0"), "/art/1.png"),
        song("Paper Moons", "The Lantern Club", "Slow Fires", 180, "x-file-cifs://nas/music/paper-moons.flac", "/art/2.png"),
        song("Golden Static", "The Paper Comets", "Sunday Static", 180, "x-file-cifs://nas/music/golden-static.flac", "/art/3.png"),
        song("Glass Rivers", "Ada Vale", "Open Water", 180, "x-file-cifs://nas/music/glass-rivers.flac", "/art/4.png"),
    ])
    ROOMS[1403]["coordinator"] = bed["uuid"]
    kitchen = ROOMS[1401]
    kitchen.update(media="x-sonos-vli:RINCON_FAKE0002:2,spotify:fake", state="PAUSED_PLAYBACK", offset=71.0,
                   stream=song("Copper Moon", "Ruby Ash", "Copper Moon", 200, "x-sonos-spotify:spotify%3atrack%3afake?sid=9", "/art/9.png"))


class Fault(Exception):
    def __init__(self, code):
        self.code = code


def log(port, text):
    print(f"[{ROOMS[port]['name']}] " + re.sub(r"([?&](t|s|u)=)[^&\s<]+", r"\1***", text), flush=True)


def on_queue(r):
    return r["media"].startswith("x-rincon-queue:")


def current(r):
    if on_queue(r):
        return r["queue"][r["track"]] if 0 <= r["track"] < len(r["queue"]) else None
    return r["stream"]


def length(r):
    c = current(r)
    if c is None:
        return LENGTH
    return FIXED or float(c["seconds"] or LENGTH)


def position(r):
    """Where the room is in its song; a finished song moves the queue on, as a speaker does on its own."""
    with LOCK:
        while r["state"] == "PLAYING":
            p = r["offset"] + time.time() - r["started"]
            if p < length(r):
                return p
            over = p - length(r)
            n = len(r["queue"])
            if on_queue(r) and n:
                if r["mode"] in ("REPEAT_ONE", "SHUFFLE_REPEAT_ONE"):
                    nxt = r["track"]
                elif r["mode"].startswith("SHUFFLE") and n > 1:
                    nxt = random.choice([i for i in range(n) if i != r["track"]])
                elif r["track"] + 1 < n:
                    nxt = r["track"] + 1
                elif r["loop"] or r["mode"] in ("REPEAT_ALL", "SHUFFLE"):
                    nxt = 0
                else:
                    r.update(state="STOPPED", offset=0.0)
                    print(f"[{r['name']}] end of the queue", flush=True)
                    return 0.0
                r.update(track=nxt, offset=0.0, started=time.time() - over)
                print(f"[{r['name']}] on to track {nxt + 1}: {r['queue'][nxt]['title']}", flush=True)
                continue
            r.update(state="STOPPED", offset=0.0)
            return 0.0
        return r["offset"]


def hms(s):
    s = int(s)
    return f"{s // 3600}:{s // 60 % 60:02d}:{s % 60:02d}"


def parse_hms(v):
    h, m, s = (v or "0:00:00").split(":")
    return int(h) * 3600 + int(m) * 60 + float(s)


DIDL = ('<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" '
        'xmlns:r="urn:schemas-rinconnetworks-com:metadata-1-0/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/">')


def item_xml(s, item_id="-1", parent="-1"):
    e = html.escape
    return (f'<item id="{item_id}" parentID="{parent}" restricted="true"><res protocolInfo="http-get:*:audio/mpeg:*" '
            f'duration="{hms(FIXED or s["seconds"] or LENGTH)}">{e(s["uri"])}</res>'
            + (f'<upnp:albumArtURI>{e(s["art"])}</upnp:albumArtURI>' if s.get("art") else "")
            + f'<upnp:class>object.item.audioItem.musicTrack</upnp:class><dc:title>{e(s["title"])}</dc:title>'
            f'<dc:creator>{e(s["artist"])}</dc:creator><upnp:album>{e(s["album"])}</upnp:album></item>')


def from_didl(uri, meta):
    """A song as an app sends it with AddURIToQueue or SetAVTransportURI. A parse error or a res that doesn't match the
    address is a fault, as on a real speaker."""
    try:
        root = ET.fromstring(meta)
    except ET.ParseError:
        raise Fault(402)
    ns = {"d": "urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/", "dc": "http://purl.org/dc/elements/1.1/",
          "upnp": "urn:schemas-upnp-org:metadata-1-0/upnp/"}
    res = root.find(".//d:res", ns)
    if res is None or res.text != uri:
        raise Fault(402)
    def text(path):
        el = root.find(path, ns)
        return el.text if el is not None and el.text else ""
    secs = parse_hms(res.get("duration")) if res.get("duration") else LENGTH
    return song(text(".//dc:title"), text(".//dc:creator"), text(".//upnp:album"), secs, uri, text(".//upnp:albumArtURI"))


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
    if not url.startswith("http"):
        return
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


def keep(r, change):
    """Changes the queue; the song that plays keeps playing, at its new number. When it was taken out, the one now in its
    place plays from the start."""
    playing = current(r) if on_queue(r) else None
    r["queue"] = change(r["queue"])
    if playing is not None:
        at = next((i for i, s in enumerate(r["queue"]) if s is playing), None)
        if at is None:
            r.update(track=min(r["track"], max(0, len(r["queue"]) - 1)), offset=0.0, started=time.time())
            if not r["queue"]:
                r.update(state="STOPPED")
        else:
            r["track"] = at


def act(port, action, args):
    r = ROOMS[port]
    if action == "SetAVTransportURI":
        uri = args.get("CurrentURI", "")
        if uri.startswith("x-rincon:"):
            r["coordinator"] = uri[9:]
        elif uri.startswith("x-rincon-queue:"):
            r.update(media=uri, stream=None, state="STOPPED", offset=0.0, track=0)
        else:
            r.update(media=uri, stream=from_didl(uri, args.get("CurrentURIMetaData", "")), state="STOPPED", offset=0.0)
            threading.Thread(target=probe, args=(port, uri), daemon=True).start()
        return {}
    if action == "BecomeCoordinatorOfStandaloneGroup":
        r["coordinator"] = r["uuid"]
        return {}
    if action == "AddURIToQueue":
        s = from_didl(args.get("EnqueuedURI", ""), args.get("EnqueuedURIMetaData", ""))
        at = int(args.get("DesiredFirstTrackNumberEnqueued") or 0)
        if 1 <= at <= len(r["queue"]):
            r["queue"].insert(at - 1, s)
        else:
            r["queue"].append(s)
            at = len(r["queue"])
        if len(r["queue"]) == 1:
            threading.Thread(target=probe, args=(port, s["uri"]), daemon=True).start()
        return dict(FirstTrackNumberEnqueued=str(at), NumTracksAdded="1", NewQueueLength=str(len(r["queue"])), NewUpdateID="1")
    if action == "RemoveAllTracksFromQueue":
        r.update(queue=[], track=0)
        if on_queue(r):
            r.update(state="STOPPED", offset=0.0)
        return {}
    if action == "RemoveTrackRangeFromQueue":
        start, count = int(args["StartingIndex"]), int(args["NumberOfTracks"])
        if start < 1 or count < 0 or start - 1 + count > len(r["queue"]):
            raise Fault(402)
        keep(r, lambda q: q[:start - 1] + q[start - 1 + count:])
        return dict(NewUpdateID="1")
    if action == "RemoveTrackFromQueue":
        m = re.fullmatch(r"Q:0/(\d+)", args.get("ObjectID", ""))
        if not m or not 1 <= int(m.group(1)) <= len(r["queue"]):
            raise Fault(402)
        n = int(m.group(1))
        keep(r, lambda q: q[:n - 1] + q[n:])
        return dict(NewUpdateID="1")
    if action == "ReorderTracksInQueue":
        start, count, before = int(args["StartingIndex"]), int(args["NumberOfTracks"]), int(args["InsertBefore"])
        n = len(r["queue"])
        if start < 1 or count < 1 or start - 1 + count > n or not 1 <= before <= n + 1:
            raise Fault(402)
        def move(q):
            moved = q[start - 1:start - 1 + count]
            rest = q[:start - 1] + q[start - 1 + count:]
            at = before - 1 - (count if before - 1 >= start - 1 + count else 0)
            return rest[:max(0, at)] + moved + rest[max(0, at):]
        keep(r, move)
        return dict(NewUpdateID="1")
    if action == "Play":
        time.sleep(float(os.environ.get("FAKE_SONOS_DELAY", "0")))
        if current(r) is None:
            raise Fault(701)
        if r["state"] != "PLAYING":
            r.update(state="PLAYING", started=time.time())
        return {}
    if action == "Pause":
        time.sleep(float(os.environ.get("FAKE_SONOS_DELAY", "0")))
        r.update(offset=position(r), state="PAUSED_PLAYBACK")
        return {}
    if action == "Stop":
        r.update(offset=0.0, state="STOPPED")
        return {}
    if action in ("Next", "Previous"):
        n = len(r["queue"])
        if not on_queue(r) or not n:
            raise Fault(701)
        t = r["track"] + (1 if action == "Next" else -1)
        if not 0 <= t < n:
            if not (r["loop"] or r["mode"] != "NORMAL"):
                raise Fault(711)
            t %= n
        r.update(track=t, offset=0.0, started=time.time())
        return {}
    if action == "Seek":
        if args.get("Unit") == "TRACK_NR":
            n = int(args.get("Target", "0"))
            if not 1 <= n <= len(r["queue"]):
                raise Fault(711)
            r.update(track=n - 1, offset=0.0, started=time.time())
        else:
            r.update(offset=parse_hms(args.get("Target")), started=time.time())
        return {}
    if action == "GetPositionInfo":
        p = position(r)
        c = current(r)
        if c is None:
            return dict(Track="0", TrackDuration="0:00:00", RelTime="0:00:00", TrackURI="", TrackMetaData="")
        return dict(Track=str(r["track"] + 1 if on_queue(r) else 1), TrackDuration=hms(length(r)), RelTime=hms(p),
                    TrackURI=c["uri"], TrackMetaData=DIDL + item_xml(c) + "</DIDL-Lite>")
    if action == "GetMediaInfo":
        return dict(NrTracks=str(len(r["queue"]) if on_queue(r) else 1), CurrentURI=r["media"])
    if action == "GetTransportInfo":
        position(r)
        return dict(CurrentTransportState=r["state"], CurrentTransportStatus="OK", CurrentSpeed="1")
    if action == "GetTransportSettings":
        return dict(PlayMode=r["mode"], RecQualityMode="NOT_IMPLEMENTED")
    if action == "SetPlayMode":
        mode = args.get("NewPlayMode", "")
        if mode not in ("NORMAL", "REPEAT_ALL", "REPEAT_ONE", "SHUFFLE_NOREPEAT", "SHUFFLE", "SHUFFLE_REPEAT_ONE"):
            raise Fault(712)
        r["mode"] = mode
        return {}
    if action == "GetVolume":
        return dict(CurrentVolume=str(r["volume"]))
    if action == "SetVolume":
        r["volume"] = int(args.get("DesiredVolume", r["volume"]))
        return {}
    if action == "GetZoneGroupState":
        return dict(ZoneGroupState=topology())
    if action == "Browse" and args.get("ObjectID") == "Q:0":
        # The group's queue, as the Sonos app and a following app read it: one DIDL item per song, its address in res.
        q = BY_UUID[r["coordinator"]]["queue"]
        start, count = int(args.get("StartingIndex") or 0), int(args.get("RequestedCount") or 100) or 100
        items = "".join(item_xml(s, f"Q:0/{n}", "Q:0") for n, s in enumerate(q[start:start + count], start + 1))
        return dict(Result=DIDL + items + "</DIDL-Lite>", NumberReturned=str(len(q[start:start + count])), TotalMatches=str(len(q)), UpdateID="1")
    raise Fault(401)


URNS = {"ZoneGroup": "ZoneGroupTopology:1", "Volume": "RenderingControl:1", "Browse": "ContentDirectory:1"}


def handler_for(port):
    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def send(self, body, kind="text/xml", code=200):
            data = body if isinstance(body, bytes) else body.encode()
            self.send_response(code)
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
                return self.send(png(COLOURS[int(m.group(1)) % len(COLOURS)]), "image/png")
            self.send_response(404); self.end_headers()

        def do_POST(self):
            body = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode()
            action = (self.headers.get("SOAPACTION") or "").strip('"').split("#")[-1]
            args = {k: html.unescape(v) for k, v in re.findall(r"<(\w+)>(.*?)</\1>", body.split(action, 1)[-1], re.S)}
            if not action.startswith("Get") and action != "Browse":
                log(port, action + " " + " ".join(f"{k}={v[:90]}" for k, v in args.items() if k != "InstanceID"))
            urn = "urn:schemas-upnp-org:service:" + next((u for k, u in URNS.items() if k in action), "AVTransport:1")
            try:
                with LOCK:
                    out = act(port, action, args)
            except Fault as f:
                log(port, f"  fault {f.code} for {action}")
                return self.send(f'<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault>'
                                 f'<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0">'
                                 f'<errorCode>{f.code}</errorCode></UPnPError></detail></s:Fault></s:Body></s:Envelope>', code=500)
            fields = "".join(f"<{k}>{html.escape(v, quote=False)}</{k}>" for k, v in out.items())
            self.send(f'<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>'
                      f'<u:{action}Response xmlns:u="{urn}">{fields}</u:{action}Response></s:Body></s:Envelope>')
    return H


for p in ROOMS:
    threading.Thread(target=ThreadingHTTPServer(("127.0.0.1", p), handler_for(p)).serve_forever, daemon=True).start()
print("Pretend Sonos: " + ", ".join(f"{r['name']} on {p}" for p, r in ROOMS.items()) + f"; the phone sees them at {ADV}", flush=True)
while True:
    time.sleep(3600)
