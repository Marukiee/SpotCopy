#!/usr/bin/env python3
"""A pretend Navidrome (Subsonic) server for trying SpotCopy without a real one. Read only.

Serves the albums tools/sample_music.py put in build/sample-music/server, with their covers and lyrics.
    python3 tools/fake_navidrome.py [port]     # http://127.0.0.1:4533, user "sample", password "sample"
An emulator reaches it at 10.0.2.2:4533. Stars and playlists can be changed, in memory only (gone on restart);
every change is printed. Scrobbles are kept in memory too (play count and when), printed, and show in the songs'
playCount and played. Anything else that writes is refused.
Playback reports (reportPlayback, what plays now) are printed. FAKE_NAVIDROME_OLD=1 acts as a server without that call.
FAKE_GRAVATAR=1 sends getAvatar on to a pretend Gravatar (a sample cover), as Navidrome does with Gravatar on; without it,
getAvatar sends a stand-in, as Navidrome does by default.
getTopSongs gives a made-up "world" order (as Navidrome gets it from Last.fm): the artist's songs mixed by a hash of their
title, the last third left out as songs Last.fm doesn't know. FAKE_TOP_DELAY=2 answers it after 2 seconds, as a server
asking Last.fm the first time.
FAKE_LOG_CALLS=1 prints every call by name (streams and covers too), to see which address the app uses: run two, one as
the login address and one as the Tailscale address, and stop the first.
"""
import hashlib, json, os, sys, time, urllib.parse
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


AVATAR = os.path.join(COVERS, sorted(f for f in os.listdir(COVERS) if f.endswith(".jpg"))[0])
STARS = {}       # song id -> ISO date
PLAYLISTS = {}   # id -> dict(name, songs=[song ids], changed)
NEXT = [1]


def playlist_info(pid):
    p = PLAYLISTS[pid]
    return dict(id=pid, name=p["name"], owner=USER, public=False, songCount=len(p["songs"]),
                duration=sum(SONGS[s][0]["duration"] for s in p["songs"] if s in SONGS), changed=p["changed"], created=p["changed"])


def now():
    import datetime
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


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
        if os.environ.get("FAKE_LOG_CALLS") == "1":
            print(f"call {name} id={q.get('id', '')}", flush=True)
        if url.path.startswith("/fakegravatar/"):
            # Gravatar: with d=404 an email without a picture gives 404; this pretend one always has one.
            print(f"gravatar asked, d={q.get('d')}", flush=True)
            return self.file(AVATAR, "image/jpeg")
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
        if name == "getTopSongs":
            time.sleep(float(os.environ.get("FAKE_TOP_DELAY", "0")))
            by = sorted((s for s, _ in SONGS.values() if s["artist"].lower() == q.get("artist", "").lower()),
                        key=lambda s: hashlib.md5(s["title"].encode()).hexdigest())
            by = by[:max(1, len(by) - len(by) // 3)] if by else []
            print(f"top songs of {q.get('artist')}: {[s['title'] for s in by]}", flush=True)
            return self.reply({"topSongs": {"song": by[:int(q.get("count", 50))]}})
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
        multi = urllib.parse.parse_qs(url.query)
        if name == "getStarred2":
            return self.reply({"starred2": {"song": [dict(SONGS[i][0], starred=d) for i, d in STARS.items() if i in SONGS]}})
        if name in ("star", "unstar"):
            for i in multi.get("id", []):
                if name == "star": STARS[i] = now()
                else: STARS.pop(i, None)
            print(f"{name} {multi.get('id')}", flush=True)
            return self.reply({})
        if name == "getPlaylists":
            return self.reply({"playlists": {"playlist": [playlist_info(p) for p in PLAYLISTS]}})
        if name == "getPlaylist":
            pid = q.get("id")
            if pid not in PLAYLISTS: return self.error(70, "Playlist not found")
            return self.reply({"playlist": dict(playlist_info(pid), entry=[SONGS[s][0] for s in PLAYLISTS[pid]["songs"] if s in SONGS])})
        if name == "createPlaylist":
            pid = f"pl{NEXT[0]}"; NEXT[0] += 1
            PLAYLISTS[pid] = dict(name=q.get("name", "Playlist"), songs=multi.get("songId", []), changed=now())
            print(f"createPlaylist {pid} {PLAYLISTS[pid]['name']!r} songs={PLAYLISTS[pid]['songs']}", flush=True)
            return self.reply({"playlist": playlist_info(pid)})
        if name == "updatePlaylist":
            pid = q.get("playlistId")
            if pid not in PLAYLISTS: return self.error(70, "Playlist not found")
            p = PLAYLISTS[pid]
            if "name" in q: p["name"] = q["name"]
            for i in sorted((int(x) for x in multi.get("songIndexToRemove", [])), reverse=True):
                if 0 <= i < len(p["songs"]): p["songs"].pop(i)
            p["songs"] += multi.get("songIdToAdd", [])
            p["changed"] = now()
            print(f"updatePlaylist {pid} name={p['name']!r} songs={p['songs']}", flush=True)
            return self.reply({})
        if name == "deletePlaylist":
            PLAYLISTS.pop(q.get("id"), None)
            print(f"deletePlaylist {q.get('id')}", flush=True)
            return self.reply({})
        if name == "getSong":
            sid = q.get("id")
            if sid not in SONGS: return self.error(70, "Song not found")
            song, path = SONGS[sid]
            return self.reply({"song": dict(song, bitRate=192, samplingRate=44100,
                                            path=f"{song['artist']}/{song['album']}/{os.path.basename(path)}")})
        if name == "getAvatar":
            if os.environ.get("FAKE_GRAVATAR") == "1":
                host = self.headers.get("Host", f"127.0.0.1:{PORT}")
                self.send_response(302)
                self.send_header("Location", f"http://{host}/fakegravatar/avatar/0123abcd?s={q.get('size', '80')}&d=mp")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            return self.file(AVATAR, "image/jpeg")
        if name == "reportPlayback" and os.environ.get("FAKE_NAVIDROME_OLD") != "1":
            sid = q.get("mediaId")
            if sid not in SONGS: return self.error(70, "Song not found")
            print(f"report {q.get('state')} {SONGS[sid][0]['title']} at {int(q.get('positionMs', 0)) // 1000} s"
                  f" (ignoreScrobble={q.get('ignoreScrobble')})", flush=True)
            return self.reply({})
        if name == "scrobble":
            sid = q.get("id")
            if sid not in SONGS: return self.error(70, "Song not found")
            when = int(q["time"]) // 1000 if q.get("time") else int(__import__("time").time())
            if q.get("submission", "true") == "true":
                song = SONGS[sid][0]
                song["playCount"] = song.get("playCount", 0) + 1
                song["played"] = __import__("datetime").datetime.utcfromtimestamp(when).strftime("%Y-%m-%dT%H:%M:%SZ")
                print(f"scrobble {song['artist']} - {song['title']} at {song['played']} (count {song['playCount']})", flush=True)
            else:
                print(f"now playing {SONGS[sid][0]['title']}", flush=True)
            return self.reply({})
        return self.error(0, f"{name} is not part of this pretend server (it only reads)")


print(f"Pretend Navidrome on http://127.0.0.1:{PORT} with {len(ALBUMS)} albums; user {USER}, password {PASSWORD}", flush=True)
ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
