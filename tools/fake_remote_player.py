#!/usr/bin/env python3
"""A pretend phone running PixelPlayer as remote player, for trying SpotCopy's remote play without real phones.

    python3 tools/fake_remote_player.py [--port 5590] [--control 5591] [--name "Xperia 1 VI"] [--music DIR ...]

It speaks PixelPlayer's language (RemoteProtocol.kt: one JSON object per line) over TCP instead of Bluetooth. On an
emulator, put a line in the app's test hook file and open Connect:

    echo "10.0.2.2:5590 Xperia" > remote_hosts.txt
    adb push remote_hosts.txt /sdcard/Android/data/nl.markmaaktmedia.spotcopy/files/

Songs are looked up as PixelPlayer does (RemoteTrackMatcher.kt): by the last three parts of the path, then two, then
the file name, then title and artist; in the music folders given (build/sample-music/phone by default). Every message
is printed, except pings and the state it sends every second. Answers come 300 to 800 ms late, as over a radio.

While it runs, these commands go to the control port (echo drop | nc 127.0.0.1 5591) or on stdin:
    drop      the line breaks; the music plays on, as when Bluetooth drops
    away      the line breaks and the phone stays out of reach until "back"
    bye       the remote player is turned off on the phone
    foreign   something else is picked on the phone itself
    next, prev, play, pause    as pressed on the phone itself
    end       to 3 seconds before the end of the song
    status    what plays
"""
import argparse, json, os, random, socket, subprocess, sys, threading, time, unicodedata

ap = argparse.ArgumentParser()
ap.add_argument("--port", type=int, default=5590)
ap.add_argument("--control", type=int, default=5591)
ap.add_argument("--name", default="Xperia 1 VI")
ap.add_argument("--music", nargs="*", default=[os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "build/sample-music/phone")])
ap.add_argument("--no-delay", action="store_true", help="answer at once")
ap.add_argument("--hide", default="", help="leave out the songs whose path holds this text, as songs this phone doesn't have")
ap.add_argument("--tags-only", action="store_true", help="find songs by title and artist only, as songs that moved")
args = ap.parse_args()

lock = threading.RLock()


def log(text):
    print(time.strftime("%H:%M:%S ") + text, flush=True)


def norm(t):
    t = unicodedata.normalize("NFD", t)
    return " ".join("".join(c for c in t if unicodedata.category(c) != "Mn").lower().split())


def tail(path, n):
    parts = [p for p in path.replace("\\", "/").split("/") if p]
    return "/".join(parts[-n:])


# The phone's own music

def index(folders):
    songs = []
    for root in folders:
        for d, _, files in os.walk(root):
            for f in sorted(files):
                if not f.lower().endswith((".mp3", ".flac", ".m4a", ".ogg", ".opus", ".wav")):
                    continue
                full = os.path.join(d, f)
                if args.hide and args.hide.lower() in full.lower():
                    continue
                try:
                    out = subprocess.run(["ffprobe", "-v", "quiet", "-show_entries", "format=duration:format_tags=title,artist,album", "-of", "json", full],
                                         capture_output=True, text=True, timeout=10).stdout
                    fmt = json.loads(out).get("format", {})
                except Exception:
                    fmt = {}
                tags = {k.lower(): v for k, v in fmt.get("tags", {}).items()}
                songs.append(dict(id=str(len(songs) + 1), path=full, title=tags.get("title", os.path.splitext(f)[0]), artist=tags.get("artist", ""),
                                  album=tags.get("album", ""), dur=int(float(fmt.get("duration", 0) or 0) * 1000)))
    return songs


SONGS = index(args.music)
BY = {3: {}, 2: {}, 1: {}}
BY_TAGS = {}
for s in SONGS:
    for n in (3, 2, 1):
        BY[n].setdefault(norm(tail(s["path"], n)), []).append(s)
    BY_TAGS.setdefault(norm(s["title"]) + "\0" + norm(s["artist"]), []).append(s)
log(f"{len(SONGS)} songs on this pretend phone, from {', '.join(args.music)}")


def closest(lst, dur, tolerance):
    if not lst:
        return None
    if dur <= 0:
        return lst[0]
    best = min(lst, key=lambda s: abs(s["dur"] - dur))
    return best if tolerance is None or best["dur"] <= 0 or abs(best["dur"] - dur) <= tolerance else None


def match(t):
    """As RemoteTrackMatcher: path end first, then the tags. Gives the song and how it was found."""
    p, dur = t.get("p", ""), t.get("d", 0)
    if p and not args.tags_only:
        seg = p.split("/")
        for n, tol in ((3, None), (2, None), (1, 3000)):
            if n > 1 and len(seg) < n:
                continue
            hit = closest(BY[n].get(norm("/".join(seg[-n:]))), dur, tol)
            if hit:
                return hit, f"path {n}"
    if not t.get("ti"):
        return None, None
    same = BY_TAGS.get(norm(t["ti"]) + "\0" + norm(t.get("ar", "")))
    hit = closest(same, dur, 4000)
    if hit:
        return hit, "tags"
    if dur <= 0 and same and len(same) == 1:
        return same[0], "tags"
    return None, None


# The player

class Player:
    def __init__(self):
        self.qid = 0
        self.placed = []          # dicts: song, rid (the controller's id), sent (index in the queue it sent)
        self.at = 0
        self.play_when_ready = False
        self.offset = 0.0         # position in seconds when it last started or stopped
        self.started = 0.0
        self.repeat = 0
        self.foreign = False
        self.volume = 8
        self.steps = 15
        self._ended = False

    def pos(self):
        p = self.offset + (time.time() - self.started if self.playing() else 0)
        return p

    def playing(self):
        return self.play_when_ready and bool(self.placed) and not self.ended()

    def ended(self):
        return self._ended

    def dur(self):
        return self.placed[self.at]["song"]["dur"] / 1000 if self.placed else 0

    def set_pos(self, seconds):
        self.offset = max(0.0, seconds)
        self.started = time.time()
        self._ended = False

    def set_play(self, on):
        self.offset = self.pos()
        self.started = time.time()
        if on and self.ended():
            self.set_pos(0)
        self.play_when_ready = on

    def go(self, i, seconds=0.0):
        self.at = i
        self.set_pos(seconds)

    def tick(self):
        """Moves on at the end of a song, as a player does."""
        if not self.playing() or self.dur() <= 0 or self.pos() < self.dur():
            return False
        if self.repeat == 1:
            self.set_pos(0)
        elif self.at + 1 < len(self.placed):
            self.go(self.at + 1)
        elif self.repeat == 2:
            self.go(0)
        else:
            self.offset, self.started, self._ended = self.dur(), time.time(), True
        return True

    def state(self):
        cur = self.placed[self.at] if self.placed and not self.foreign else None
        return {"t": "state", "qid": self.qid, "id": cur["rid"] if cur else None, "foreign": self.foreign,
                "pos": int(min(self.pos(), self.dur() or self.pos()) * 1000), "dur": int(self.dur() * 1000),
                "play": self.play_when_ready, "playing": self.playing(), "vol": round(self.volume * 100 / self.steps), "steps": self.steps}

    def now(self):
        if not self.placed:
            return "nothing"
        s = self.placed[self.at]["song"]
        return f"{s['title']} by {s['artist']} at {self.pos():.1f}s of {self.dur():.0f}s, {'playing' if self.playing() else 'paused'}"


player = Player()
current = {"conn": None}   # the one line it listens to
reach = {"away": False}    # out of reach: new lines are cut off at once


def send(conn, msg, quiet=False):
    try:
        conn.sendall((json.dumps(msg) + "\n").encode())
        if not quiet:
            log(f"-> {json.dumps(msg)[:300]}")
        return True
    except OSError:
        return False


def apply_queue(conn, m):
    items = m.get("items", [])
    index = max(0, min(m.get("index", 0), len(items) - 1))
    found, missing = [], []
    for i, t in enumerate(items):
        hit, how = match(t)
        if hit:
            found.append((i, hit))
            log(f"   {i:3d} {t.get('ti')!r} p={t.get('p')!r} found by {how}: {tail(hit['path'], 3)}")
        else:
            missing.append(t.get("id"))
            log(f"   {i:3d} {t.get('ti')!r} p={t.get('p')!r} NOT HERE")
    player.foreign = False
    if not found:
        player.qid, player.placed = m.get("qid", 0), []
        player.set_play(False)
        send(conn, {"t": "queued", "qid": player.qid, "missing": missing, "found": 0})
        return
    start = next((i for i, _ in found if i >= index), found[-1][0])
    start_in_found = [i for i, _ in found].index(start)
    old = player.placed[player.at] if player.placed else None
    player.placed = [dict(song=s, rid=items[i]["id"], sent=i) for i, s in found]
    player.repeat = m.get("repeat", 0)
    if old and start == index and old["song"]["id"] == player.placed[start_in_found]["song"]["id"] and not player.ended():
        # Only the songs around the current one changed: it plays on without a hitch.
        player.at = start_in_found
        if abs(player.pos() - m.get("pos", 0) / 1000) > 3:
            player.set_pos(m.get("pos", 0) / 1000)
    else:
        player.go(start_in_found, m.get("pos", 0) / 1000 if start == index else 0)
    player.set_play(bool(m.get("play")) and start >= index)
    player.qid = m.get("qid", 0)
    send(conn, {"t": "queued", "qid": player.qid, "missing": missing, "found": len(found)})


def handle(conn, m):
    t = m.get("t")
    if t != "ping":
        log(f"<- {json.dumps(m)[:300]}" if t != "queue" else f"<- queue qid={m.get('qid')} index={m.get('index')} pos={m.get('pos')} play={m.get('play')} repeat={m.get('repeat')} items={len(m.get('items', []))}")
    with lock:
        if t == "hello":
            send(conn, {"t": "hello", "v": 1, "name": args.name, "role": "player"})
        elif t == "queue":
            apply_queue(conn, m)
        elif t == "jump":
            if m.get("qid") == player.qid:
                hits = [k for k, p in enumerate(player.placed) if p["rid"] == m.get("id")]
                if hits:
                    k = min(hits, key=lambda k: abs(player.placed[k]["sent"] - m.get("index", 0)))
                    player.go(k, m.get("pos", 0) / 1000)
                    player.set_play(bool(m.get("play", player.play_when_ready)))
                else:
                    log("   (not here, ignored as PixelPlayer does)")
        elif t == "play":
            player.set_play(True)
        elif t == "pause":
            player.set_play(False)
        elif t == "seek":
            player.set_pos(m.get("pos", 0) / 1000)
        elif t == "volume":
            player.volume = round(max(0, min(100, m.get("v", 0))) * player.steps / 100)
        elif t == "bye":
            conn.close()
            return
        if t in ("hello", "ping", "jump", "play", "pause", "seek", "volume"):
            send(conn, player.state(), quiet=True)


def serve(conn, addr):
    with lock:
        old = current["conn"]
        current["conn"] = conn
    if old:
        log("a new controller dialled in; the old line gets a bye")
        send(old, {"t": "bye"})
        try:
            old.close()
        except OSError:
            pass
    log(f"line open from {addr[0]}:{addr[1]}")
    heard = [time.time()]

    def ticker():
        last = None
        while current["conn"] is conn:
            time.sleep(1)
            if time.time() - heard[0] > 12:
                log("controller went quiet, closing the line")
                conn.close()
                break
            with lock:
                st = player.state()
            key = (st["id"], st["play"], st["foreign"])
            if key != last:
                log(f"   now: {player.now()}")
                last = key
            if not send(conn, st, quiet=True):
                break

    threading.Thread(target=ticker, daemon=True).start()
    buf = b""
    try:
        while True:
            data = conn.recv(65536)
            if not data:
                break
            heard[0] = time.time()
            buf += data
            while b"\n" in buf:
                line, buf = buf.split(b"\n", 1)
                if not line.strip():
                    continue
                try:
                    m = json.loads(line)
                except ValueError:
                    continue
                if not args.no_delay:
                    time.sleep(random.uniform(0.3, 0.8))
                handle(conn, m)
    except OSError:
        pass
    with lock:
        if current["conn"] is conn:
            current["conn"] = None
    log(f"line from {addr[0]}:{addr[1]} closed; music {'plays on' if player.playing() else 'stays paused'}")


def command(text):
    text = text.strip()
    with lock:
        conn = current["conn"]
        if text == "back":
            reach["away"] = False
            return "in reach again"
        if text in ("drop", "away"):
            reach["away"] = text == "away"
            current["conn"] = None
            if conn:
                conn.shutdown(socket.SHUT_RDWR)
                conn.close()
            return "line dropped, music plays on" + (", out of reach until back" if reach["away"] else "")
        if text == "bye":
            current["conn"] = None
            if conn:
                send(conn, {"t": "bye"})
                time.sleep(0.15)
                conn.close()
            player.set_play(False)
            return "remote player off"
        if text == "foreign":
            player.foreign = True
            return "playing something picked here"
        if text == "next" and player.at + 1 < len(player.placed):
            player.go(player.at + 1)
        elif text == "prev" and player.at > 0:
            player.go(player.at - 1)
        elif text in ("play", "pause"):
            player.set_play(text == "play")
        elif text == "end":
            player.set_pos(max(0, player.dur() - 3))
        elif text != "status":
            return "unknown: " + text
        if conn and text != "status":
            send(conn, player.state(), quiet=True)
        return player.now()


def ticks():
    while True:
        time.sleep(0.2)
        with lock:
            if player.tick():
                log(f"   moved on by itself: {player.now()}")
                if current["conn"]:
                    send(current["conn"], player.state(), quiet=True)


def control():
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", args.control))
    srv.listen()
    while True:
        c, _ = srv.accept()
        with c:
            text = c.recv(1024).decode(errors="ignore")
            answer = command(text)
            log(f"[control] {text.strip()}: {answer}")
            c.sendall((answer + "\n").encode())


def stdin():
    for line in sys.stdin:
        if line.strip():
            log(f"[stdin] {line.strip()}: {command(line)}")


threading.Thread(target=ticks, daemon=True).start()
threading.Thread(target=control, daemon=True).start()
if sys.stdin.isatty():
    threading.Thread(target=stdin, daemon=True).start()
srv = socket.socket()
srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.bind(("127.0.0.1", args.port))
srv.listen()
log(f"pretend remote player '{args.name}' on 127.0.0.1:{args.port}, control on {args.control}")
while True:
    c, a = srv.accept()
    if reach["away"]:
        c.close()
        log(f"a line from {a[0]}:{a[1]} could not reach this phone (away)")
        continue
    c.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    threading.Thread(target=serve, args=(c, a), daemon=True).start()
