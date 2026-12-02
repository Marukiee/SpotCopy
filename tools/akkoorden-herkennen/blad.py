"""ChordPro maken uit herkende akkoorden en getimede songtekst (LRCLIB), en het resultaat nakijken."""
import json
import re
import urllib.parse
import urllib.request

from chordlib import fold, key_info, majmin_pred, spell, suggest_capo, time_words

MARKER = "# automatisch gemaakt"
UA = {"User-Agent": "akkoorden-herkennen"}


def lrclib(artist, title, album, duration):
    """Getimede songtekst van LRCLIB, of None. Alleen artiest, titel, album en lengte gaan de deur uit."""
    def get(url):
        req = urllib.request.Request(url, headers=UA)
        return json.load(urllib.request.urlopen(req, timeout=20))
    q = {"artist_name": artist, "track_name": title, "duration": round(duration)}
    if album:
        q["album_name"] = album
    try:
        r = get("https://lrclib.net/api/get?" + urllib.parse.urlencode(q))
        if r and r.get("syncedLyrics"):
            return r
    except Exception:
        pass
    try:
        hits = get("https://lrclib.net/api/search?" + urllib.parse.urlencode({"artist_name": artist, "track_name": title}))
    except Exception:
        return None
    hits = [h for h in hits if h.get("syncedLyrics") and abs((h.get("duration") or 0) - duration) <= 8]
    hits.sort(key=lambda h: abs((h.get("duration") or 0) - duration))
    return hits[0] if hits else None


def parse_lrc(text):
    out = []
    for l in (text or "").splitlines():
        m = re.match(r"\[(\d+):(\d+(?:[.,]\d+)?)\](.*)", l)
        if m and m.group(3).strip():
            out.append((int(m.group(1)) * 60 + float(m.group(2).replace(",", ".")), m.group(3).strip()))
    return out


def chord_only_lines(changes, key_shape):
    names = [spell(c, key_shape) for _, c in changes]
    lines, i = [], 0
    while i < len(names):
        best = None
        for n in (4, 3, 2):
            pat = names[i:i + n]
            if len(pat) < n:
                continue
            k = 1
            while names[i + k * n:i + (k + 1) * n] == pat:
                k += 1
            if k >= 2:
                best = (n, k)
                break
        if best:
            n, k = best
            lines.append(" ".join(f"[{x}]" for x in names[i:i + n]) + f" x{k}")
            i += n * k
        else:
            lines.append(" ".join(f"[{x}]" for x in names[i:i + 4]))
            i += 4
    return lines


def mmss(sec):
    sec = int(round(sec))
    return f"{sec // 60}:{sec % 60:02d}"


def maak(meta, res, lrc_text, eens):
    """meta: title, artist, album, duration. res: uitkomst van Pijplijn.nummer. Geeft (tekst, info)."""
    segs = res["segs"]
    key = key_info(res["key"])
    capo = suggest_capo(segs)
    key_shape = ((key[0] - capo) % 12, key[1])
    changes = []
    for s, e, l in segs:
        c = majmin_pred(l)
        if c is None:
            continue
        c = ((c[0] - capo) % 12, c[1])
        if not changes or changes[-1][1] != c:
            changes.append((s, c))
    out = [MARKER, f"# zekerheid {round(100 * eens)}% (twee herkenners eens)",
           f"{{title: {meta['title']}}}", f"{{artist: {meta['artist']}}}"]
    if meta.get("album"):
        out.append(f"{{album: {meta['album']}}}")
    out.append(f"{{duration: {mmss(meta['duration'])}}}")
    out.append(f"{{key: {spell(key_shape, key_shape)}}}")
    if capo:
        out.append(f"{{capo: {capo}}}")
    out.append("")
    lrc = parse_lrc(lrc_text)
    info = {"capo": capo, "key": spell(key_shape, key_shape), "wissels": len(changes), "lrc_regels": len(lrc)}
    if not lrc:
        out.append("{comment: Chords}")
        out += chord_only_lines(changes, key_shape)
        info["getimed"] = 0
        return "\n".join(out) + "\n", info
    words = []
    for li, (t, text) in enumerate(lrc):
        for m in re.finditer(r"\S+", text):
            if fold(m.group()):
                words.append({"tok": fold(m.group()), "line": li, "c0": m.start(), "c1": m.end()})
    info["getimed"] = time_words(words, res["words"])
    info["woorden"] = len(words)
    for li, (t, text) in enumerate(lrc):
        nxt = lrc[li + 1][0] if li + 1 < len(lrc) else t + 4
        span = min(nxt - t, 0.25 * max(len(text), 1)) or 1
        for w in words:
            if w["line"] == li and w["s"] is None:
                w["s"] = t + span * w["c0"] / max(len(text), 1)
    starts = [min([w["s"] for w in words if w["line"] == li] + [t]) for li, (t, _) in enumerate(lrc)]
    ends = [max([w["s"] for w in words if w["line"] == li] + [t]) + 0.6 for li, (t, _) in enumerate(lrc)]
    placed = {li: {} for li in range(len(lrc))}
    gaps = {}
    for t, c in changes:
        li = max([i for i in range(len(lrc)) if starts[i] - 0.6 <= t] or [-1])
        if li >= 0 and t <= ends[li] + 0.4:
            cand = [w for w in words if w["line"] == li]
            if cand:
                w = min(cand, key=lambda x: abs(x["s"] - t))
                placed[li].setdefault(w["c0"], []).append(c)
            else:
                placed[li].setdefault(0, []).append(c)
        elif 0 <= li < len(lrc) - 1 and starts[li + 1] - ends[li] < 3.0:
            w0 = min((w for w in words if w["line"] == li + 1), key=lambda x: x["c0"], default=None)
            placed[li + 1].setdefault(w0["c0"] if w0 else 0, []).append(c)
        else:
            gaps.setdefault(li, []).append((t, c))

    def section(li):
        return "Intro" if li < 0 else ("Outro" if li == len(lrc) - 1 else "Instrumental")
    if -1 in gaps:
        out += ["{comment: Intro}"] + chord_only_lines(gaps[-1], key_shape) + [""]
    for li, (t, text) in enumerate(lrc):
        s, last = "", 0
        for c0 in sorted(placed[li]):
            s += text[last:c0] + "".join(f"[{spell(c, key_shape)}]" for c in placed[li][c0][-2:])
            last = c0
        out.append(s + text[last:])
        if li in gaps and (li + 1 == len(lrc) or (lrc[li + 1][0] - ends[li]) > 3.0 or len(gaps[li]) > 2):
            out += ["", f"{{comment: {section(li)}}}"] + chord_only_lines(gaps[li], key_shape) + [""]
    while out and out[-1] == "":
        out.pop()
    text = re.sub(r"\n{3,}", "\n\n", "\n".join(out)) + "\n"
    return text, info


CHORD = re.compile(r"^[A-G](#|b)?m?$")


def nakijken(text, meta):
    """Lijst met problemen (leeg = goed). Kijkt alleen naar vorm, niet of de akkoorden muzikaal kloppen."""
    p = []
    lines = text.splitlines()
    if not lines or lines[0] != MARKER:
        p.append("eerste regel is niet de markering")
    head = {}
    for l in lines:
        m = re.match(r"^\{(\w+):\s*(.*)\}$", l)
        if m:
            head.setdefault(m.group(1), m.group(2))
    if head.get("title") != meta["title"] or head.get("artist") != meta["artist"]:
        p.append("titel of artiest in de kop klopt niet")
    if "key" not in head:
        p.append("geen toonsoort")
    chords = re.findall(r"\[([^\]]+)\]", text)
    bad = sorted({c for c in chords if not CHORD.match(c)})
    if bad:
        p.append("vreemde akkoordnamen: " + " ".join(bad[:5]))
    if len(chords) < 4:
        p.append("minder dan 4 akkoorden")
    if len(set(chords)) > 12:
        p.append("meer dan 12 verschillende akkoorden")
    return p
