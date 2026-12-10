#!/usr/bin/env python3
"""A pretend SpotCopy Jam host, guest or nearby device, for building and testing the Jam without real devices.

The language is in SPOTCOPY-JAM-VOORSTEL.md (shared notes): one JSON object per line over TCP, its own listener and port
(not the remote-player line). Every message is printed, except pings and the state sent every second.

    python3 tools/fake_jam.py host   [--port 7766] [--who Mark] [--name "Mark's Mac"] [--approve auto|ask|deny]
    python3 tools/fake_jam.py guest  HOST:PORT [--who Sam] [--name "Sam's Pixel"] [--invite TOKEN] [--v 1]
    python3 tools/fake_jam.py device [--port 7767] [--who Sam] [--join]

host: a Jam with the sample library (tools/sample/albums.json), 160 px covers, a queue that plays on by itself, guest
ids, approval, the limits per guest (search 4/s, add 20/min, covers 4/s, lines 64 KB) and invites (single use, 2 min).
An emulator reaches it at 10.0.2.2:7766. Commands on stdin:
    let g2 / no g2       answer a join request (with --approve ask)
    kick g2              take a guest out (bye removed)
    control on|off       Guests can control playback
    next, prev, play, pause, status
    add TITLE            the host adds a song itself (no "by")
    invite HOST:PORT     invite a device (an app's Jam port); prints the token
    end                  end the Jam (bye ended to everyone)

guest: joins a host and prints what it gets. Commands on stdin:
    search WORDS | browse album|artist ID | add ID | match TITLE|ARTIST | remove AT ID | do play|pause|next|prev|seek MS
    cover ID | flood (30 adds and 12 searches at once) | big (a line over 64 KB) | bye

device: an app with no Jam of its own. It answers jam_hello with bye nojam and prints invites; with --join it accepts an
invite at once and goes on as a guest.
"""
import argparse, base64, json, os, random, socket, string, subprocess, sys, tempfile, threading, time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MAX_LINE = 64 * 1024
PING_S, SILENT_S = 2.0, 12.0
GUESTS_MAX = 8
lock = threading.RLock()


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


class Line:
    """One open line: JSON objects one per line, a cap on the line length before parsing, pings, and a silence timeout."""

    def __init__(self, sock, on_message, on_close, label):
        self.sock, self.on_message, self.on_close, self.label = sock, on_message, on_close, label
        self.open, self.heard = True, time.time()
        self.wlock = threading.Lock()
        threading.Thread(target=self._read, daemon=True).start()
        threading.Thread(target=self._ping, daemon=True).start()

    def send(self, m, quiet=False):
        if not self.open: return
        if not quiet and m.get("t") not in ("ping", "jam_state"): log(f"-> {self.label}", short(m))
        try:
            with self.wlock: self.sock.sendall((json.dumps(m, ensure_ascii=False) + "\n").encode())
        except OSError: self.close()

    def send_raw(self, data):
        with self.wlock: self.sock.sendall(data)

    def close(self):
        if not self.open: return
        self.open = False
        try: self.sock.close()
        except OSError: pass
        self.on_close(self)

    def _ping(self):
        while self.open:
            time.sleep(PING_S)
            if time.time() - self.heard > SILENT_S: log(f"   {self.label}: silent for 12 s, closing"); self.close(); return
            self.send({"t": "ping"}, quiet=True)

    def _read(self):
        buf, dropping = b"", False
        try:
            while self.open:
                chunk = self.sock.recv(16384)
                if not chunk: break
                self.heard = time.time()
                buf += chunk
                while True:
                    nl = buf.find(b"\n")
                    if nl < 0:
                        if len(buf) > MAX_LINE: dropping, buf = True, b""
                        break
                    line, buf = buf[:nl], buf[nl + 1:]
                    if dropping or len(line) > MAX_LINE:
                        log(f"   {self.label}: dropped a line over 64 KB"); dropping = False; continue
                    if not line.strip(): continue
                    try: m = json.loads(line)
                    except ValueError: log(f"   {self.label}: not JSON, dropped"); continue
                    if isinstance(m, dict): self.on_message(self, m)
        except OSError: pass
        self.close()


def short(m):
    s = json.dumps(m, ensure_ascii=False)
    if "jpg" in m: s = json.dumps(dict(m, jpg=f"<{len(m['jpg'])} chars>"))
    return s if len(s) < 400 else s[:400] + "..."


def connect(addr):
    host, port = addr.rsplit(":", 1)
    s = socket.create_connection((host, int(port)), timeout=5)
    s.settimeout(None)
    return s


class Bucket:
    """At most n per seconds; take() says whether one more may go now."""
    def __init__(self, n, seconds): self.n, self.seconds, self.times = n, seconds, []
    def take(self):
        now = time.time()
        self.times = [t for t in self.times if now - t < self.seconds]
        if len(self.times) >= self.n: return False
        self.times.append(now); return True


# The sample library, as a host has it

def library():
    albums = json.load(open(os.path.join(ROOT, "tools/sample/albums.json")))
    songs = []
    for a in albums:
        for i, t in enumerate(a["tracks"]):
            songs.append(dict(id=f"{a['id']}_{i}", p=f"{a['artist']}/{a['album']}/{i + 1:02d} {t['title']}.mp3", ti=t["title"],
                              ar=a["artist"], al=a["album"], d=max(30, t["seconds"] // 4) * 1000, album=a["id"]))
    return albums, songs


def track(s): return {k: s[k] for k in ("id", "p", "ti", "ar", "al", "d")}


def small_covers(albums):
    """Covers at most 160 px, made once with sips (macOS); the originals when sips isn't there."""
    out, folder = {}, tempfile.mkdtemp(prefix="fake_jam_covers_")
    for a in albums:
        src = os.path.join(ROOT, "tools/sample/covers", f"cover_{a['id']}.jpg")
        if not os.path.exists(src): continue
        dst = os.path.join(folder, os.path.basename(src))
        try: subprocess.run(["sips", "-Z", "160", src, "--out", dst], check=True, capture_output=True)
        except (OSError, subprocess.CalledProcessError): dst = src
        out[a["id"]] = base64.b64encode(open(dst, "rb").read()).decode()
    return out


def fold(s):
    import unicodedata
    return "".join(c for c in unicodedata.normalize("NFD", s.lower()) if not unicodedata.combining(c))


class Host:
    def __init__(self, args):
        self.args = args
        self.albums, self.songs = library()
        self.by_id = {s["id"]: s for s in self.songs}
        self.covers = small_covers(self.albums)
        self.jam = "".join(random.choices(string.ascii_lowercase + string.digits, k=8))
        start = random.sample(self.songs, 12)
        self.queue = [dict(song=s, by=None, queued=False) for s in start]
        self.index, self.pos, self.playing, self.control = 0, 0, True, False
        self.rev, self.guests, self.waiting, self.tokens, self.next_gid = 1, {}, {}, {}, 2
        self.ended = False

    # what guests see

    def people(self):
        return [dict(gid="h", who=self.args.who, name=self.args.name, app="spotcopy-mac")] + \
               [dict(gid=g, who=x["who"], name=x["name"], app=x["app"]) for g, x in self.guests.items()]

    def state(self):
        return dict(t="jam_state", rev=self.rev, playing=self.playing, pos=self.pos, song=track(self.queue[self.index]["song"]),
                    control=self.control, people=self.people())

    def window(self):
        lo, hi = max(0, self.index - 20), min(len(self.queue), self.index + 201)
        items = []
        for q in self.queue[lo:hi]:
            t = track(q["song"])
            if q["by"]: t["by"] = q["by"]
            items.append(t)
        return dict(t="jam_queue", rev=self.rev, index=self.index, offset=lo, total=len(self.queue), items=items)

    def changed(self, queue=True):
        self.rev += 1
        for g in list(self.guests.values()):
            g["line"].send(self.state())
            if queue: g["line"].send(self.window())

    def tick(self):
        while not self.ended:
            time.sleep(1)
            with lock:
                if self.playing:
                    self.pos += 1000
                    if self.pos >= self.queue[self.index]["song"]["d"]: self.advance(1); continue
                for g in list(self.guests.values()): g["line"].send(self.state())

    def advance(self, step):
        self.index = max(0, min(len(self.queue) - 1, self.index + step))
        self.queue[self.index]["queued"] = False
        self.pos = 0
        log(f"   now playing {self.queue[self.index]['song']['ti']}")
        self.changed()

    def insert_queued(self, song, by):
        at = self.index + 1
        while at < len(self.queue) and self.queue[at]["queued"]: at += 1
        self.queue.insert(at, dict(song=song, by=by, queued=True))
        self.changed()
        return at

    # the listener

    def serve(self):
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind(("0.0.0.0", self.args.port))
        srv.listen()
        log(f"Pretend Jam host '{self.args.who}' on port {self.args.port} (jam {self.jam}), {len(self.songs)} songs, approve={self.args.approve}")
        threading.Thread(target=self.tick, daemon=True).start()
        threading.Thread(target=self.stdin, daemon=True).start()
        while True:
            s, addr = srv.accept()
            Line(s, self.message, self.closed, f"{addr[0]}:{addr[1]}")

    def closed(self, line):
        with lock:
            for g, x in list(self.guests.items()):
                if x["line"] is line:
                    del self.guests[g]; log(f"   {x['who']} ({g}) left"); self.changed(queue=False)
            for g, x in list(self.waiting.items()):
                if x["line"] is line: del self.waiting[g]

    def gid_of(self, line):
        return next((g for g, x in self.guests.items() if x["line"] is line), None)

    def message(self, line, m):
        t = m.get("t", "")
        if t == "ping": return
        log(f"<- {line.label}", short(m))
        with lock:
            if t == "bye": line.close(); return
            if not t.startswith("jam_"): log("   not a jam message, dropped"); return
            gid = self.gid_of(line)
            if t == "jam_hello": return self.hello(line, m)
            if gid is None: log("   not let in yet, dropped"); return
            g = self.guests[gid]
            if t == "jam_search":
                if not g["search"].take(): return line.send(dict(t="jam_nope", why="slow"))
                q = fold(m.get("q", "")).strip()
                hits = [s for s in self.songs if q and q in fold(s["ti"] + " " + s["ar"] + " " + s["al"])]
                albums = [a for a in self.albums if q and q in fold(a["album"] + " " + a["artist"])]
                artists = sorted({a["artist"] for a in self.albums if q and q in fold(a["artist"])})
                line.send(dict(t="jam_results", req=m.get("req"), songs=[track(s) for s in hits[:50]],
                               albums=[dict(id=a["id"], ti=a["album"], ar=a["artist"]) for a in albums[:20]],
                               artists=[dict(id=n, name=n) for n in artists[:20]]))
            elif t == "jam_browse":
                if not g["search"].take(): return line.send(dict(t="jam_nope", why="slow"))
                kind, key = m.get("kind"), m.get("id")
                songs = [s for s in self.songs if (kind == "album" and s["album"] == key) or (kind == "artist" and s["ar"] == key)]
                line.send(dict(t="jam_results", req=m.get("req"), songs=[track(s) for s in songs[:50]]))
            elif t == "jam_add":
                if not g["add"].take(): return line.send(dict(t="jam_nope", why="slow"))
                song = self.by_id.get(m.get("id")) if "id" in m else self.match(m.get("match") or {})
                if not song: return line.send(dict(t="jam_nope", why="missing", ti=(m.get("match") or {}).get("ti", "")))
                at = self.insert_queued(song, dict(gid=gid, who=g["who"]))
                log(f"   {g['who']} added {song['ti']} at {at}")
            elif t == "jam_cover_get":
                if not g["cover"].take(): return
                song = self.by_id.get(m.get("id"))
                jpg = self.covers.get(song["album"]) if song else None
                line.send(dict(t="jam_cover", id=m.get("id"), **({"jpg": jpg} if jpg else {})))
            elif t == "jam_do":
                self.do(line, gid, m)
            else:
                log("   unknown jam message, dropped")

    def match(self, w):
        p = (w.get("p") or "").strip("/")
        if p:
            tail = "/".join(p.split("/")[-3:])
            for s in self.songs:
                if s["p"].endswith(tail): return s
        ti, ar = fold(w.get("ti", "")), fold(w.get("ar", ""))
        return next((s for s in self.songs if fold(s["ti"]) == ti and (not ar or fold(s["ar"]) == ar)), None)

    def do(self, line, gid, m):
        what = m.get("do")
        if what == "remove":
            at = m.get("at", -1)
            if not (0 <= at < len(self.queue)) or self.queue[at]["song"]["id"] != m.get("id") or at == self.index:
                log("   remove: id doesn't match the place, nothing done"); return
            mine = (self.queue[at]["by"] or {}).get("gid") == gid
            if not mine and not self.control: return line.send(dict(t="jam_nope", why="control"))
            del self.queue[at]
            if at < self.index: self.index -= 1
            self.changed(); return
        if not self.control: return line.send(dict(t="jam_nope", why="control"))
        if what == "play": self.playing = True; self.changed(queue=False)
        elif what == "pause": self.playing = False; self.changed(queue=False)
        elif what == "next": self.advance(1)
        elif what == "prev": self.advance(-1)
        elif what == "seek": self.pos = max(0, int(m.get("pos", 0))); self.changed(queue=False)

    def hello(self, line, m):
        if self.gid_of(line): return
        if m.get("v") != 1: line.send(dict(t="bye", why="version")); line.close(); return
        if self.ended: line.send(dict(t="bye", why="ended")); line.close(); return
        if len(self.guests) >= GUESTS_MAX: line.send(dict(t="bye", why="full")); line.close(); return
        token = m.get("invite")
        info = dict(line=line, who=str(m.get("who", "Guest"))[:40], name=str(m.get("name", ""))[:60], app=str(m.get("app", ""))[:30])
        gid = f"g{self.next_gid}"; self.next_gid += 1
        if token:
            ok = self.tokens.pop(token, None)
            if ok and time.time() - ok < 120: return self.welcome(gid, info)
            log("   invite token unknown, used or too old: asks like anyone else")
        if self.args.approve == "auto": return self.welcome(gid, info)
        if self.args.approve == "deny": line.send(dict(t="bye", why="declined")); line.close(); return
        self.waiting[gid] = info
        line.send(dict(t="jam_wait"))
        log(f"   {info['who']} ({info['name']}, {info['app']}) wants to join: type 'let {gid}' or 'no {gid}'")

    def welcome(self, gid, info):
        info.update(search=Bucket(4, 1), add=Bucket(20, 60), cover=Bucket(4, 1))
        self.guests[gid] = info
        info["line"].send(dict(t="jam_welcome", v=1, jam=self.jam, host=self.args.who, you=gid, control=self.control))
        log(f"   {info['who']} is in as {gid}")
        self.changed(queue=False)
        info["line"].send(self.window())

    def stdin(self):
        for raw in sys.stdin:
            cmd, _, rest = raw.strip().partition(" ")
            with lock:
                if cmd in ("let", "no") and rest in self.waiting:
                    info = self.waiting.pop(rest)
                    if cmd == "let": self.welcome(rest, info)
                    else: info["line"].send(dict(t="bye", why="declined")); info["line"].close()
                elif cmd == "kick" and rest in self.guests:
                    x = self.guests.pop(rest); x["line"].send(dict(t="bye", why="removed")); x["line"].close(); self.changed(queue=False)
                elif cmd == "control": self.control = rest == "on"; self.changed(queue=False); log(f"   control {rest}")
                elif cmd == "next": self.advance(1)
                elif cmd == "prev": self.advance(-1)
                elif cmd in ("play", "pause"): self.playing = cmd == "play"; self.changed(queue=False)
                elif cmd == "add":
                    s = next((s for s in self.songs if fold(s["ti"]) == fold(rest)), None)
                    if s: self.insert_queued(s, None); log(f"   added {s['ti']}")
                    else: log("   no such title")
                elif cmd == "invite": threading.Thread(target=self.invite, args=(rest,), daemon=True).start()
                elif cmd == "end":
                    self.ended = True
                    for x in list(self.guests.values()): x["line"].send(dict(t="bye", why="ended")); x["line"].close()
                    log("   Jam ended")
                elif cmd == "status":
                    q = self.queue[self.index]
                    log(f"   {q['song']['ti']} at {self.pos // 1000} s, {'playing' if self.playing else 'paused'}, control={self.control}, "
                        f"guests={[(g, x['who']) for g, x in self.guests.items()]}, next={[x['song']['ti'] for x in self.queue[self.index + 1:self.index + 5]]}")
                else: log("   ?")

    def invite(self, addr):
        token = "".join(random.choices(string.ascii_letters + string.digits, k=16))
        self.tokens[token] = time.time()
        try:
            s = connect(addr)
            s.sendall((json.dumps(dict(t="jam_invite", v=1, jam=self.jam, host=self.args.who, name=self.args.name,
                                       app="spotcopy-mac", port=self.args.port, invite=token)) + "\n").encode())
            time.sleep(0.5); s.close()
            log(f"   invited {addr} with token {token}")
        except OSError as e: log(f"   invite to {addr} failed: {e}")


class Guest:
    def __init__(self, args, addr, invite=None):
        self.args, self.addr, self.invite = args, addr, invite
        self.req = 0

    def run(self, stdin=True):
        self.line = Line(connect(self.addr), self.message, lambda l: log("   line closed"), self.addr)
        hello = dict(t="jam_hello", v=self.args.v, name=self.args.name, who=self.args.who, app="spotcopy-android")
        if self.invite: hello["invite"] = self.invite
        self.line.send(hello)
        if stdin: self.stdin()

    def message(self, line, m):
        t = m.get("t")
        if t in ("ping", "jam_state"): return
        if t == "jam_queue":
            items = m.get("items", [])
            nxt = [f"{x['ti']}" + (f" [{x['by']['who']}]" if x.get("by") else "") for x in items[m["index"] - m["offset"]:][:6]]
            log(f"<- queue rev {m.get('rev')} index {m.get('index')} of {m.get('total')}: {nxt}")
            return
        log("<-", short(m))

    def send(self, m):
        if m["t"] in ("jam_search", "jam_browse"): self.req += 1; m.setdefault("req", self.req)
        self.line.send(m)

    def stdin(self):
        for raw in sys.stdin:
            cmd, _, rest = raw.strip().partition(" ")
            if cmd == "search": self.send(dict(t="jam_search", q=rest))
            elif cmd == "browse": k, _, i = rest.partition(" "); self.send(dict(t="jam_browse", kind=k, id=i))
            elif cmd == "add": self.send(dict(t="jam_add", id=rest))
            elif cmd == "match": ti, _, ar = rest.partition("|"); self.send(dict(t="jam_add", match=dict(ti=ti, ar=ar)))
            elif cmd == "remove": at, _, i = rest.partition(" "); self.send(dict(t="jam_do", do="remove", at=int(at), id=i))
            elif cmd == "do": w, _, p = rest.partition(" "); self.send(dict(t="jam_do", do=w, **({"pos": int(p)} if p else {})))
            elif cmd == "cover": self.send(dict(t="jam_cover_get", id=rest))
            elif cmd == "flood":
                for i in range(30): self.send(dict(t="jam_add", id=f"kestrel_bay_midnight_arcade_{i % 3}"))
                for i in range(12): self.send(dict(t="jam_search", q="a"))
            elif cmd == "big": self.line.send_raw(b'{"t":"jam_search","q":"' + b"x" * 70000 + b'"}\n'); log("   sent a 70 KB line")
            elif cmd == "bye": self.line.send(dict(t="bye")); self.line.close(); return
            else: log("   ?")


class Device:
    """An app with no Jam of its own: shows invites, answers a hello with bye nojam."""
    def __init__(self, args): self.args = args

    def serve(self):
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind(("0.0.0.0", self.args.port)); srv.listen()
        log(f"Pretend device '{self.args.who}' listening for invites on port {self.args.port}")
        while True:
            s, addr = srv.accept()
            Line(s, self.message, lambda l: None, f"{addr[0]}:{addr[1]}")

    def message(self, line, m):
        t = m.get("t")
        if t == "ping": return
        log(f"<- {line.label}", short(m))
        if t == "jam_hello": line.send(dict(t="bye", why="nojam")); line.close()
        elif t == "jam_invite":
            host = line.label.rsplit(":", 1)[0]
            log(f"   {m.get('host')} invites you to a Jam ({m.get('name')}, {m.get('app')})")
            line.close()
            if self.args.join:
                addr = f"{host}:{m.get('port')}"
                log(f"   joining {addr}")
                g = Guest(self.args, addr, m.get("invite"))
                threading.Thread(target=g.run, args=(True,), daemon=True).start()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("role", choices=["host", "guest", "device"])
    ap.add_argument("addr", nargs="?")
    ap.add_argument("--port", type=int)
    ap.add_argument("--who")
    ap.add_argument("--name")
    ap.add_argument("--approve", default="auto", choices=["auto", "ask", "deny"])
    ap.add_argument("--invite")
    ap.add_argument("--v", type=int, default=1)
    ap.add_argument("--join", action="store_true")
    a = ap.parse_args()
    if a.role == "host":
        a.port, a.who, a.name = a.port or 7766, a.who or "Mark", a.name or "Mark's Mac"
        Host(a).serve()
    elif a.role == "guest":
        a.who, a.name = a.who or "Sam", a.name or "Sam's Pixel"
        Guest(a, a.addr, a.invite).run()
    else:
        a.port, a.who, a.name = a.port or 7767, a.who or "Sam", a.name or "Sam's Pixel"
        Device(a).serve()


if __name__ == "__main__":
    main()
