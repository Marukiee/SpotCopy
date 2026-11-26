#!/usr/bin/env python3
"""A pretend Navidrome (Subsonic) server for trying SpotCopy without a real one. Read only.

Serves the albums tools/sample_music.py put in build/sample-music/server, with their covers and lyrics.
    python3 tools/fake_navidrome.py [port]     # http://127.0.0.1:4533, user "sample", password "sample"
An emulator reaches it at 10.0.2.2:4533. Anything that would write (star, scrobble, playlists) is refused.
"""
import hashlib, json, os, sys, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MUSIC = os.path.join(ROOT, "build/sample-music")
COVERS = os.path.join(ROOT, "tools/sample/covers")
USER, PASSWORD = "sample", "sample"
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 4533


def safe(name):
    return "".join(c if c not in '/\\:*?"<>|' else "_" for c in name)


ALBUMS, SONGS = [], {}
words = json.load(open(os.path.join(MUSIC, "lyrics.json")))
for n, a in enumerate(a for a in json.load(open(os.path.join(ROOT, "tools/sample/albums.json"))) if not a["local"]):
    folder = os.path.join(MUSIC, "server", safe(a["artist"]), safe(a["album"]))
    created = f"2026-11-{25 - n:02d}T12:00:00Z"
    songs = []
    for i, t in enumerate(a["tracks"]):
        sid = f"{a['id']}_{i}"
        path = os.path.join(folder, f"{i + 1:02d} {safe(t['title'])}.mp3")
        seconds = max(30, t["seconds"] // 4)
        song = dict(id=sid, parent=a["id"], title=t["title"], album=a["album"], artist=a["artist"], albumId=a["id"],
                    coverArt=a["id"], duration=seconds, track=i + 1, year=int(a["year"]), genre=a["genre"],
                    suffix="mp3", contentType="audio/mpeg", size=os.path.getsize(path), created=created, isDir=False, type="music")
        SONGS[sid] = (song, path)
        songs.append(song)
    ALBUMS.append(dict(id=a["id"], name=a["album"], artist=a["artist"], artistId=a["artist"], coverArt=a["id"], songCount=len(songs),
                       duration=sum(s["duration"] for s in songs), created=created, year=int(a["year"]), genre=a["genre"], song=songs))


def lrc_lines(text):
    out = []
    for line in text.splitlines():
        m, rest = line[1:9], line[10:]
        out.append(dict(start=int(m[:2]) * 60000 + int(float(m[3:]) * 1000), value=rest))
    return out


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):  # quiet, and never print the token
        pass

    def reply(self, body, status="ok"):
        data = json.dumps({"subsonic-response": dict(status=status, version="1.16.1", type="navidrome", openSubsonic=True, **body)}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def error(self, code, message):
        self.reply({"error": dict(code=code, message=message)}, status="failed")

    def file(self, path, kind):
        size = os.path.getsize(path)
        start, end = 0, size - 1
        rng = self.headers.get("Range")
        if rng and rng.startswith("bytes="):
            a, _, b = rng[6:].partition("-")
            start = int(a) if a else 0
            end = int(b) if b else size - 1
        self.send_response(206 if rng else 200)
        self.send_header("Content-Type", kind)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        if rng:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        with open(path, "rb") as f:
            f.seek(start)
            self.wfile.write(f.read(end - start + 1))

    def do_GET(self):
        url = urllib.parse.urlparse(self.path)
        q = {k: v[0] for k, v in urllib.parse.parse_qs(url.query).items()}
        name = url.path.rsplit("/", 1)[-1].removesuffix(".view")
        if q.get("u") != USER or q.get("t") != hashlib.md5((PASSWORD + q.get("s", "")).encode()).hexdigest():
            return self.error(40, "Wrong username or password")
        if name == "ping":
            return self.reply({})
        if name == "getAlbumList2":
            size, offset = int(q.get("size", 10)), int(q.get("offset", 0))
            return self.reply({"albumList2": {"album": [{k: v for k, v in a.items() if k != "song"} for a in ALBUMS[offset:offset + size]]}})
        if name == "getAlbum":
            a = next((a for a in ALBUMS if a["id"] == q.get("id")), None)
            return self.reply({"album": a}) if a else self.error(70, "Album not found")
        if name == "search3":
            query = q.get("query", "").strip('"').lower()
            hits = [s for s, _ in SONGS.values() if not query or query in (s["title"] + s["artist"] + s["album"]).lower()]
            n, off = int(q.get("songCount", 20)), int(q.get("songOffset", 0))
            return self.reply({"searchResult3": {"song": hits[off:off + n]}})
        if name == "stream" and q.get("id") in SONGS:
            return self.file(SONGS[q["id"]][1], "audio/mpeg")
        if name == "getCoverArt":
            path = os.path.join(COVERS, f"cover_{q.get('id')}.jpg")
            return self.file(path, "image/jpeg") if os.path.exists(path) else self.error(70, "No cover")
        if name == "getLyricsBySongId":
            text = words.get(q.get("id", ""))
            lines = [dict(lang="eng", synced=True, line=lrc_lines(text))] if text else []
            return self.reply({"lyricsList": {"structuredLyrics": lines}})
        if name == "getLyrics":
            return self.reply({"lyrics": {"value": ""}})
        return self.error(0, f"{name} is not part of this pretend server (it only reads)")


print(f"Pretend Navidrome on http://127.0.0.1:{PORT} with {len(ALBUMS)} albums; user {USER}, password {PASSWORD}", flush=True)
ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
