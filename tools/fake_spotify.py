#!/usr/bin/env python3
"""A pretend Spotify Web API for trying SpotCopy's Spotify songs on the emulator, without a Spotify account.

    python3 tools/fake_spotify.py [port]     # http://127.0.0.1:4555; the emulator reaches it at 10.0.2.2:4555

Then start a debug build with it, and with the pretend Spotify app that "plays" by the clock:
    adb shell am start -n nl.markmaaktmedia.spotcopy/.MainActivity --es spotifybase http://10.0.2.2:4555 --es spotifyfake on

Logging in answers at once (the login page sends straight back to spotcopy://spotify-callback with a code), every
search finds the same made-up songs (short ones, 30 to 45 seconds, so a hand-over comes quickly), with plain covers.
Nothing here is real music or a real Spotify answer beyond its shape.
"""
import json, struct, sys, urllib.parse, zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 4555
BASE = f"http://10.0.2.2:{PORT}"

# Made-up songs: a Spotify id is 22 letters and digits.
SONGS = [
    ("FakeSpotifyTrack000001", "Paper Lanterns", "The Ferry Notes", "Low Tide Club", 34, (0x2E, 0x6B, 0x9E)),
    ("FakeSpotifyTrack000002", "Northbound", "The Ferry Notes", "Low Tide Club", 41, (0x9E, 0x4A, 0x2E)),
    ("FakeSpotifyTrack000003", "Quiet Machines", "Copper Hours", "Night Garden", 37, (0x3D, 0x8C, 0x55)),
    ("FakeSpotifyTrack000004", "Late Train Home", "Copper Hours", "Night Garden", 45, (0x7A, 0x3D, 0x8C)),
]


def png(rgb, size=64):
    """A plain square PNG in one colour."""
    row = b"\x00" + bytes(rgb) * size
    raw = zlib.compress(row * size)
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)) + chunk(b"IDAT", raw) + chunk(b"IEND", b"")


def track(n, s):
    sid, title, artist, album, seconds, _ = s
    return {
        "id": sid, "name": title, "duration_ms": seconds * 1000, "track_number": n + 1, "is_playable": True,
        "artists": [{"name": artist}],
        "album": {"id": f"FakeSpotifyAlbum{n:06d}", "name": album, "artists": [{"name": artist}], "release_date": "2026-01-01",
                  "images": [{"url": f"{BASE}/cover/{n}.png", "width": 300, "height": 300}]},
    }


class Handler(BaseHTTPRequestHandler):
    def send(self, code, body, kind="application/json", headers=None):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urllib.parse.urlparse(self.path)
        q = urllib.parse.parse_qs(url.query)
        if url.path == "/authorize":
            # Straight back to the app, as if the person logged in and agreed.
            back = q["redirect_uri"][0] + "?" + urllib.parse.urlencode({"code": "fake-code", "state": q.get("state", [""])[0]})
            print("login, back to", back)
            return self.send(302, b"", "text/plain", {"Location": back})
        if url.path == "/v1/me":
            return self.send(200, {"display_name": "Sample"})
        if url.path == "/v1/search":
            print("search", q.get("q"))
            return self.send(200, {"tracks": {"items": [track(n, s) for n, s in enumerate(SONGS)]}})
        if url.path.startswith("/cover/"):
            n = int(url.path.split("/")[-1].split(".")[0])
            return self.send(200, png(SONGS[n % len(SONGS)][5]), "image/png")
        self.send(404, {"error": {"status": 404, "message": "Not here"}})

    def do_POST(self):
        if self.path.startswith("/api/token"):
            self.rfile.read(int(self.headers.get("Content-Length", 0)))
            return self.send(200, {"access_token": "fake-access", "refresh_token": "fake-refresh", "expires_in": 3600})
        self.send(404, {"error": "not here"})

    def log_message(self, *a):
        pass


print(f"pretend Spotify on http://127.0.0.1:{PORT} ({BASE} from the emulator)")
ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
