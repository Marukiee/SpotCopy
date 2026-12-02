"""Akkoorden herkennen: gedeelde logica (akkoorden, tellen, capo, woorden uitlijnen).
Overgenomen uit de proef van 2026-12-02 (ronde 3), zelfde berekening als gemeten."""
import re, unicodedata
from difflib import SequenceMatcher

import numpy as np

PCS = {"C": 0, "D": 2, "E": 4, "F": 5, "G": 7, "A": 9, "B": 11}
SHARP = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]
FLAT = ["C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B"]
FLAT_MAJ = {5, 10, 3, 8, 1, 6}          # F Bb Eb Ab Db Gb
FLAT_MIN = {2, 7, 0, 5, 10, 3}          # Dm Gm Cm Fm Bbm Ebm


def root_pc(s):
    m = re.match(r"([A-G])([#b]?)", s)
    if not m:
        return None
    return (PCS[m.group(1)] + {"#": 1, "b": -1, "": 0}[m.group(2)]) % 12


def majmin_pred(label):
    if label in ("N", "X") or not label:
        return None
    r, _, q = label.partition(":")
    return (root_pc(r), "min" if q.startswith("min") else "maj")


def key_info(label):
    """madmom-label 'Eb major' -> (pc, 'maj')"""
    r, q = label.split()
    return (root_pc(r), "maj" if q == "major" else "min")


def uses_flats(key):
    pc, q = key
    return pc in (FLAT_MAJ if q == "maj" else FLAT_MIN)


def spell(ch, key):
    pc, q = ch
    names = FLAT if uses_flats(key) else SHARP
    return names[pc] + ("m" if q == "min" else "")


def beat_sync(segs, beats, dur):
    """Akkoord per tel: per tel-interval het akkoord dat de meeste tijd heeft. Geeft [(start, eind, label)]."""
    bt = [b[0] for b in beats]
    if len(bt) < 4:
        return segs
    period = (bt[-1] - bt[0]) / (len(bt) - 1)
    edges = [0.0] + [t for t in bt if t > 0.05] + [dur]
    if bt[0] > 1.5 * period:
        edges = [0.0] + [x for x in _frange(bt[0] - period, 0.05, -period)][::-1] + edges[1:]
    out = []
    j = 0
    for a, b in zip(edges, edges[1:]):
        if b - a < 1e-3:
            continue
        acc = {}
        while j < len(segs) and segs[j][1] <= a:
            j += 1
        k = j
        while k < len(segs) and segs[k][0] < b:
            ov = min(b, segs[k][1]) - max(a, segs[k][0])
            if ov > 0:
                acc[segs[k][2]] = acc.get(segs[k][2], 0) + ov
            k += 1
        out.append([a, b, max(acc, key=acc.get) if acc else "N"])
    # A B A met B een tel -> A A A
    for i in range(1, len(out) - 1):
        if out[i - 1][2] == out[i + 1][2] != out[i][2]:
            out[i][2] = out[i - 1][2]
    merged = []
    for s in out:
        if merged and merged[-1][2] == s[2]:
            merged[-1][1] = s[1]
        else:
            merged.append(list(s))
    return merged


def _frange(start, stop, step):
    x = start
    while (step < 0 and x > stop) or (step > 0 and x < stop):
        yield x
        x += step


def label_at(segs, t):
    lo, hi = 0, len(segs) - 1
    while lo <= hi:
        mid = (lo + hi) // 2
        if segs[mid][1] <= t:
            lo = mid + 1
        elif segs[mid][0] > t:
            hi = mid - 1
        else:
            return segs[mid][2]
    return "N"


EASY = {(0, "maj"): 1.0, (2, "maj"): 1.0, (4, "maj"): 1.0, (7, "maj"): 1.0, (9, "maj"): 1.0,
        (9, "min"): 1.0, (4, "min"): 1.0, (2, "min"): 1.0, (5, "maj"): 2.0, (11, "min"): 2.2,
        (11, "maj"): 2.6, (1, "min"): 2.6, (6, "min"): 2.4}


def suggest_capo(segs, max_capo=7):
    dur = {}
    for s, e, l in segs:
        c = majmin_pred(l)
        if c:
            dur[c] = dur.get(c, 0) + (e - s)
    tot = sum(dur.values()) or 1
    best = None
    for capo in range(max_capo + 1):
        cost = sum(d * EASY.get(((pc - capo) % 12, q), 3.0) for (pc, q), d in dur.items()) / tot + 0.04 * capo
        if best is None or cost < best[0] - 1e-9:
            best = (cost, capo)
    return best[1]


def fold(w):
    w = unicodedata.normalize("NFKD", w).encode("ascii", "ignore").decode().lower()
    return re.sub(r"[^a-z0-9]+", "", w)


def align(a, b):
    """Monotone uitlijning van twee woordlijsten (gevouwen). Gaten in b aan begin/eind zijn gratis.
    Geeft dict index_a -> index_b."""
    n, m = len(a), len(b)
    GA, GB = -0.6, -0.3
    NEG = -1e9
    S = [[0.0] * (m + 1) for _ in range(n + 1)]
    P = [[0] * (m + 1) for _ in range(n + 1)]
    for i in range(1, n + 1):
        S[i][0] = S[i - 1][0] + GA
        P[i][0] = 1
    for i in range(1, n + 1):
        ai = a[i - 1]
        Si, Sp = S[i], S[i - 1]
        Pi = P[i]
        for j in range(1, m + 1):
            bj = b[j - 1]
            if ai == bj:
                sc = 2.0
            elif len(ai) >= 3 and len(bj) >= 3 and SequenceMatcher(None, ai, bj).ratio() >= 0.75:
                sc = 1.0
            else:
                sc = -1.0
            d = Sp[j - 1] + sc
            u = Sp[j] + GA
            l = Si[j - 1] + (0 if i == n else GB)
            if d >= u and d >= l:
                Si[j], Pi[j] = d, 0
            elif u >= l:
                Si[j], Pi[j] = u, 1
            else:
                Si[j], Pi[j] = l, 2
    # begin in b gratis: start overal in rij 0 (S[0][j] = 0), eind: rij n kolom max
    j = max(range(m + 1), key=lambda x: S[n][x])
    i, out = n, {}
    while i > 0 and j > 0:
        p = P[i][j]
        if p == 0:
            if a[i - 1] == b[j - 1] or SequenceMatcher(None, a[i - 1], b[j - 1]).ratio() >= 0.75:
                out[i - 1] = j - 1
            i, j = i - 1, j - 1
        elif p == 1:
            i -= 1
        else:
            j -= 1
    return out


def time_words(words, wwords):
    """words: [{'tok':..,'line':..}], wwords: whisper [{'w','s','e'}]. Zet 's','e' op words (gematcht of
    binnen de regel geinterpoleerd)."""
    a = [w["tok"] for w in words]
    wl = [w for w in wwords if fold(w["w"])]
    b = [fold(w["w"]) for w in wl]
    mp = align(a, b)
    for i, w in enumerate(words):
        w["s"] = w["e"] = None
        w["matched"] = i in mp
        if i in mp:
            w["s"], w["e"] = wl[mp[i]]["s"], wl[mp[i]]["e"]
    # interpoleren binnen een regel tussen gematchte buren
    for i, w in enumerate(words):
        if w["s"] is not None:
            continue
        p = next((k for k in range(i - 1, -1, -1) if words[k]["s"] is not None), None)
        q = next((k for k in range(i + 1, len(words)) if words[k]["s"] is not None), None)
        if p is None or q is None or words[p]["line"] != w["line"] or words[q]["line"] != w["line"]:
            continue
        t0, t1 = words[p]["e"], words[q]["s"]
        if t1 < t0:
            continue
        f = (i - p) / (q - p)
        w["s"] = t0 + (t1 - t0) * f
        w["e"] = w["s"] + 0.01
    return len(mp)


NAMES25 = [SHARP[i // 2] + (":maj" if i % 2 == 0 else ":min") for i in range(24)] + ["N"]


def beat_edges(beats, dur):
    bt = [b[0] for b in beats]
    period = (bt[-1] - bt[0]) / (len(bt) - 1)
    edges = [0.0] + [t for t in bt if t > 0.05] + [dur]
    if bt[0] > 1.5 * period:
        edges = [0.0] + [x for x in _frange(bt[0] - period, 0.05, -period)][::-1] + edges[1:]
    return [(a, b) for a, b in zip(edges, edges[1:]) if b - a >= 1e-3]


def reduce_label(l):
    """Groot-vocabulaire-label (uit .lab) naar 'X:maj', 'X:min' of 'N'. dim telt als mineur, sus/aug/5 als N."""
    l = l.strip()
    if l in ("N", "X", ""):
        return "N"
    root, _, q = l.partition(":")
    root, q = root.split("/")[0], q.split("/")[0]
    pc = root_pc(root)
    if pc is None:
        return "N"
    if q.startswith(("min", "dim", "hdim")):
        return SHARP[pc] + ":min"
    if q.startswith(("sus", "aug", "(", "5", "1")):
        return "N"
    return SHARP[pc] + ":maj"


def read_lab(path):
    out = []
    for line in open(path):
        p = line.split()
        if len(p) >= 3:
            out.append([float(p[0]), float(p[1]), reduce_label(p[2])])
    return out


def predict(probs, fps, beats, dur, pen=1.0, pen1=0.0, pen3=0.0, off=0.1):
    """BTC-kansen (T x 25) naar akkoorden per tel. Een wissel kost `pen`, op tel 1 `pen1`, op tel 3 (4/4) `pen3`.
    Alle wissels `off` seconden eerder. Geeft [[start, eind, 'G:maj' | 'E:min' | 'N']]."""
    P = probs.astype(np.float64)
    E = beat_edges(beats, dur)
    B = np.zeros((len(E), 25))
    for k, (a, b) in enumerate(E):
        i0, i1 = int(a * fps), max(int(np.ceil(b * fps)), int(a * fps) + 1)
        B[k] = P[min(i0, len(P) - 1):min(i1, len(P))].mean(0) if i0 < len(P) else P[-1]
    L = np.log(B + 1e-4)
    bn = {round(t, 3): int(k) for t, k in beats}
    bpb = max((int(k) for _, k in beats), default=4)
    pens = []
    for a, b in E:
        k = bn.get(round(a, 3))
        pens.append(pen1 if k == 1 else (pen3 if k == 3 and bpb == 4 else pen))
    n = len(E)
    S = L[0].copy()
    bp = np.zeros((n, 25), dtype=np.int32)
    for k in range(1, n):
        j = int(S.argmax())
        move = S[j] - pens[k]
        bp[k] = np.where(S >= move, np.arange(25), j)
        S = np.maximum(S, move) + L[k]
    st = [int(S.argmax())]
    for k in range(n - 1, 0, -1):
        st.append(int(bp[k][st[-1]]))
    st = st[::-1]
    segs = []
    for (a, b), s in zip(E, st):
        if segs and segs[-1][2] == NAMES25[s]:
            segs[-1][1] = b
        else:
            segs.append([a, b, NAMES25[s]])
    if off:
        segs = [[max(a - off, 0.0), max(b - off, 0.0), l] for a, b, l in segs]
        segs = [s for s in segs if s[1] > s[0]]
    return segs


def agreement(a, b, dur, step=0.25):
    """Deel van de tijd (waar `a` een akkoord heeft) waarop `b` hetzelfde majeur/mineur-akkoord hoort."""
    same = tot = 0
    t = 0.0
    while t < dur:
        x = majmin_pred(label_at(a, t))
        if x is not None:
            tot += 1
            same += x == majmin_pred(label_at(b, t))
        t += step
    return same / tot if tot else 0.0
