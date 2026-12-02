#!/usr/bin/env python3
"""Maak akkoordbladen voor nummers die er nog geen hebben (eigen Chordify).

Gebruik (met de Python van de eigen omgeving, zie README):
  herken.py                     een ronde: opruimen, dan nieuwe bladen tot de tijd op is
  herken.py --max-minuten 60    tijdsbudget (standaard 120)
  herken.py --limiet 5          hooguit zoveel nummers
  herken.py --proef MAP         schrijf naar MAP in plaats van de akkoordenmap (niets opruimen, geen administratie)
  herken.py --alleen TEKST      alleen nummers waarvan artiest of titel TEKST bevat
  herken.py --nakijken          alleen alle eigen bladen in de akkoordenmap nakijken, niets schrijven
  herken.py --artiest A --titel T   een nummer op verzoek (Generate chords in de app): de lijsten van overgeslagen en
                                met de hand weggehaalde nummers tellen niet; regels "@@ {json}" melden elke stap en de uitkomst

Regels (zie README.nl.md): alleen nummers zonder blad; nooit een bestaand bestand overschrijven; eerste
regel "# automatisch gemaakt"; een eigen blad gaat weg zodra er een echt blad voor hetzelfde nummer is, maar alleen
als het nog precies is zoals de tool het schreef. Een blad dat met de hand is veranderd of weggehaald, blijft met rust.
Bestand PAUZE in de datamap: niets doen.
"""
import argparse
import datetime as dt
import fcntl
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import unicodedata
from pathlib import Path

HIER = Path(__file__).resolve().parent
sys.path.insert(0, str(HIER))
# Gestart vanuit een app (Generate chords) is PATH kaal, en ffmpeg en ffprobe staan meestal in Homebrew.
for _map in ("/opt/homebrew/bin", "/usr/local/bin"):
    if os.path.isdir(_map) and _map not in os.environ.get("PATH", "").split(os.pathsep):
        os.environ["PATH"] = _map + os.pathsep + os.environ.get("PATH", "")

DATA = Path(os.environ.get("AKKOORDEN_DATA", Path.home() / "Library/Application Support/akkoorden-herkennen"))
EXT = (".cho", ".chopro", ".chordpro", ".crd", ".pro")
AUDIO = (".flac", ".m4a", ".mp3", ".wav", ".aiff", ".ogg", ".opus")
MARKER = "# automatisch gemaakt"


# ---------------------------------------------------------------- instellingen en administratie

def instellingen():
    p = DATA / "instellingen.json"
    cfg = {"muziek": "~/Music", "akkoorden": None, "slot": None, "min_eens": 0.70, "min_vrij_geheugen": 25,
           "pogingen": 2}
    if p.is_file():
        cfg.update(json.loads(p.read_text()))
    for k in ("muziek", "akkoorden", "slot"):
        if cfg.get(k):
            cfg[k] = Path(os.path.expanduser(cfg[k]))
    return cfg


def lees_staat():
    p = DATA / "staat.json"
    s = json.loads(p.read_text()) if p.is_file() else {}
    for k in ("geschreven", "met_de_hand", "met_de_hand_weg", "overgeslagen"):
        s.setdefault(k, {})
    return s


def bewaar_staat(s):
    p = DATA / "staat.json"
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(s, indent=1, ensure_ascii=False))
    tmp.replace(p)


def sha(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def vrij_geheugen():
    try:
        out = subprocess.run(["memory_pressure"], capture_output=True, text=True, timeout=20).stdout
        return int(re.search(r"free percentage:\s*(\d+)", out).group(1))
    except Exception:
        return 100


# ---------------------------------------------------------------- namen en koppelen (zoals de apps)

def vouw(t):
    t = unicodedata.normalize("NFD", (t or "").lower())
    t = "".join(c for c in t if not unicodedata.combining(c))
    t = re.sub(r"['`´‘’]", "", t)
    return " ".join(re.sub(r"[^0-9a-z]+", " ", t).split())


def los(t):
    t = re.sub(r"\([^)]*\)|\[[^\]]*\]", " ", t or "")
    t = re.sub(r"\s(feat\.?|ft\.?|featuring)\s.*$", " ", t, flags=re.I)
    return vouw(t)


def zonder_live(t):
    return re.sub(r"\s*(\([^)]*\blive\b[^)]*\)|\s-\s(?:live\b|19\d\d|20\d\d).*)", "", t, flags=re.I).strip()


def bijna(a, b):
    if a == b:
        return True
    if min(len(a), len(b)) < 4 or abs(len(a) - len(b)) > 2:
        return False
    toegestaan = 2 if max(len(a), len(b)) >= 8 else 1
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1] <= toegestaan


def woorden_gelijk(a, b):
    """Zoals ChordTimeline.likeness in de apps: 2 x gedeelde woorden / (woorden a + woorden b); eerst gelijke woorden,
    dan woorden van 4+ letters met 1 letter verschil (2 bij 8+)."""
    wa, wb = a.split(), b.split()
    if not wa or not wb:
        return 0.0
    rest, gedeeld, over = list(wa), 0, []
    for w in wb:
        if w in rest:
            rest.remove(w)
            gedeeld += 1
        else:
            over.append(w)
    for w in over:
        if len(w) < 4:
            continue
        k = next((i for i, x in enumerate(rest) if bijna(x, w)), None)
        if k is not None:
            gedeeld += 1
            del rest[k]
    return 2.0 * gedeeld / (len(wa) + len(wb))


def artiest_past(blad, nummer):
    if not blad:
        return True
    a, b = vouw(blad), vouw(nummer)
    if a == b or (a and b and (a in b or b in a)):
        return True
    la, lb = los(blad), los(nummer)
    if la and lb and (la == lb or la in lb or lb in la):
        return True
    return woorden_gelijk(a, b) >= 0.8


def titel_past(blad, nummer):
    if vouw(blad) == vouw(nummer):
        return True
    if los(blad) and los(blad) == los(nummer):
        return True
    return woorden_gelijk(los(nummer), los(blad)) >= 0.85


VERSIE = {"acoustic", "akoestisch", "live", "remastered", "remaster", "version", "versie", "duet", "demo", "edit",
          "mix", "radio", "single", "mono", "stereo", "unplugged", "session", "sessions", "midnight", "extended"}
KLEIN = {"the", "and", "en", "de", "het", "feat", "ft", "featuring", "with", "met"}


def kern(titel):
    """Titel zonder versiewoorden, jaartallen en wat na ' - ' komt; & telt als and."""
    t = re.sub(r"\s+-\s+.*$", "", titel or "").replace("&", " and ")
    return [w for w in los(t).split() if w not in VERSIE and not re.fullmatch(r"(19|20)\d\d", w)]


def lijkt_op(blad, artiest, titel):
    """Ruimer dan de apps, om dubbele bladen te voorkomen: zelfde kern van de titel (of de een bevat de ander, of een
    deel van een medley 'A / B') en een gedeeld woord in de artiest."""
    aw = {w for w in vouw(artiest.replace(";", " ")).split() if len(w) >= 3 and w not in KLEIN}
    bw = {w for w in vouw(blad["artist"].replace(";", " ")).split() if len(w) >= 3 and w not in KLEIN}
    if blad["artist"] and not artiest_past(blad["artist"], artiest) and not (aw & bw):
        return False
    b = kern(blad["title"])
    if not b:
        return False
    for deel in [titel] + re.split(r"[/;]", titel):  # medley "A / B" of dubbele tag "A;A"
        t = kern(deel)
        if not t:
            continue
        kort, lang = (t, b) if len(t) <= len(b) else (b, t)
        if t == b or (len(kort) >= 2 and set(kort) <= set(lang)):
            return True
    return False


def kies_nummer(nummers, artiest, titel):
    """Het nummer dat de app vraagt: gelijke titel en artiest eerst, anders zoals de apps een blad koppelen."""
    titel = zonder_live(titel)
    gelijk = [n for n in nummers if vouw(n["title"]) == vouw(titel) and vouw(n["artist"]) == vouw(artiest)]
    if gelijk:
        return gelijk[0]
    past = [n for n in nummers if titel_past(titel, n["title"]) and artiest_past(artiest, n["artist"])]
    return past[0] if past else None


def bestandsnaam(artiest, titel):
    naam = f"{artiest}, {titel} (automatisch)"
    naam = re.sub(r'[/\\:*?"<>|]', " ", naam)
    naam = " ".join(naam.split())[:120].rstrip(" .")
    return naam + ".cho"


# ---------------------------------------------------------------- akkoordenmap en bibliotheek

def lees_bladen(map_):
    """[{naam, title, artist, auto, text}] voor elk akkoordbestand in de map (plat, zoals de apps)."""
    out = []
    if not map_.is_dir():
        return out
    for p in sorted(map_.iterdir()):
        if p.name.startswith(".") or ".sync-conflict-" in p.name or p.suffix.lower() not in EXT or not p.is_file():
            continue
        try:
            text = p.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        head = {}
        for line in text.splitlines()[:60]:
            m = re.match(r"^\{(\w+):\s*(.*?)\s*\}$", line.strip())
            if m and m.group(1).lower() not in head:
                head[m.group(1).lower()] = m.group(2)
        out.append({"naam": p.name, "title": head.get("title") or head.get("t") or p.stem,
                    "artist": head.get("artist") or head.get("st") or head.get("subtitle") or "",
                    "auto": text.startswith(MARKER), "text": text})
    return out


def heeft_blad(bladen, artiest, titel, behalve=None):
    """Bladen die bij dit nummer horen: zoals de apps koppelen, of er duidelijk op lijken (dan liever geen eigen blad)."""
    return [b for b in bladen if b["naam"] != behalve and ((artiest_past(b["artist"], artiest) and titel_past(b["title"], titel))
                                                           or lijkt_op(b, artiest, titel))]


def tags(pad):
    try:
        out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration:format_tags", "-of", "json",
                              str(pad)], capture_output=True, text=True, timeout=30, stdin=subprocess.DEVNULL).stdout
        f = json.loads(out).get("format", {})
        t = {k.lower(): v for k, v in f.get("tags", {}).items()}
        return {"title": t.get("title", ""), "artist": t.get("artist", "") or t.get("album_artist", ""),
                "album": t.get("album", ""), "duration": float(f.get("duration") or 0)}
    except Exception:
        return None


def bibliotheek(muziek, akkoorden, cache):
    """Nummers in de muziekmap met tags (tags in een cache op pad + wijzigtijd). Live-versies vallen weg als er een
    studioversie is."""
    nummers = {}
    for p in sorted(muziek.rglob("*")):
        if p.suffix.lower() not in AUDIO or p.name.startswith(".") or (akkoorden and akkoorden in p.parents):
            continue
        sleutel = f"{p}|{int(p.stat().st_mtime)}"
        m = cache.get(sleutel) or tags(p)
        if not m or not m["title"] or not m["artist"]:
            continue
        cache[sleutel] = m
        titel = zonder_live(m["title"])
        live = titel != m["title"] or "live" in p.parent.name.lower()
        k = (vouw(m["artist"]), vouw(titel))
        oud = nummers.get(k)
        if oud is None or (oud["live"] and not live):
            nummers[k] = {**m, "title": titel, "live": live, "pad": str(p), "mtime": p.stat().st_mtime}
    return list(nummers.values())


# ---------------------------------------------------------------- schrijven

class Slot:
    """Zelfde slot als omzetten.py (gereedschap van de akkoordenmap), alleen kort tijdens het schrijven."""
    def __init__(self, pad):
        self.pad, self.f = pad, None

    def __enter__(self):
        if not self.pad or not self.pad.parent.is_dir():
            return self
        self.f = open(self.pad, "a")
        for _ in range(30):
            try:
                fcntl.flock(self.f, fcntl.LOCK_EX | fcntl.LOCK_NB)
                return self
            except BlockingIOError:
                time.sleep(2)
        self.f.close()
        raise TimeoutError("akkoordenmap is bezet (slot)")

    def __exit__(self, *a):
        if self.f:
            fcntl.flock(self.f, fcntl.LOCK_UN)
            self.f.close()


def schrijf_nieuw(map_, naam, text):
    """Schrijft alleen als de naam vrij is (nooit overschrijven). True als geschreven."""
    doel = map_ / naam
    tmp = map_ / f".akkoorden-herkennen-{os.getpid()}.tmp"
    tmp.write_text(text, encoding="utf-8")
    try:
        os.link(tmp, doel)  # mislukt als het doel al bestaat
        return True
    except FileExistsError:
        return False
    finally:
        tmp.unlink(missing_ok=True)


def bewaar_versie(map_, naam, text):
    stam = naam[:-4] if naam.endswith(".cho") else naam
    vmap = map_ / ".versies" / stam
    vmap.mkdir(parents=True, exist_ok=True)
    tijd = dt.datetime.now().strftime("%Y-%m-%d %H.%M.%S")
    p, n = vmap / f"{tijd}.cho", 2
    while p.exists():
        p, n = vmap / f"{tijd} {n}.cho", n + 1
    p.write_text(text, encoding="utf-8")


# ---------------------------------------------------------------- de ronde

def opruimen(map_, staat, bladen, rapport):
    """Eigen bladen nalopen: weg als er een echt blad is, overdragen als ze met de hand zijn veranderd of weggehaald."""
    namen = {b["naam"]: b for b in bladen}
    for naam, w in list(staat["geschreven"].items()):
        b = namen.get(naam)
        if b is None:
            staat["met_de_hand_weg"][w["sleutel"]] = dt.date.today().isoformat()
            del staat["geschreven"][naam]
            rapport["met_de_hand_weg"].append(naam)
            continue
        if not b["auto"] or sha(b["text"]) != w["sha"]:
            staat["met_de_hand"][naam] = dt.date.today().isoformat()
            del staat["geschreven"][naam]
            rapport["overgedragen"].append(naam)
            continue
        echt = [x for x in heeft_blad(bladen, w["artist"], w["title"], behalve=naam) if not x["auto"]]
        if echt:
            bewaar_versie(map_, naam, b["text"])
            (map_ / naam).unlink()
            del staat["geschreven"][naam]
            rapport["vervangen"].append({"auto": naam, "echt": echt[0]["naam"]})


def nakijken_alles(map_, staat):
    from blad import nakijken
    bladen = {b["naam"]: b for b in lees_bladen(map_)}
    uit = []
    for naam, w in staat["geschreven"].items():
        b = bladen.get(naam)
        # Weggehaald, goedgekeurd (markering weg) of met de hand veranderd: dat is van de gebruiker, geen fout. De
        # volgende ronde draagt het over in opruimen.
        if not b or not b["auto"] or sha(b["text"]) != w["sha"]:
            continue
        p = nakijken(b["text"], {"title": w["title"], "artist": w["artist"]})
        dubbel = [x["naam"] for x in heeft_blad(list(bladen.values()), w["artist"], w["title"], behalve=naam) if not x["auto"]]
        if dubbel:
            p.append("er is ook een echt blad: " + ", ".join(dubbel))
        uit.append((naam, p))
    return uit


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--max-minuten", type=float, default=120)
    ap.add_argument("--limiet", type=int, default=0)
    ap.add_argument("--proef", type=Path)
    ap.add_argument("--alleen")
    ap.add_argument("--nakijken", action="store_true")
    ap.add_argument("--artiest")
    ap.add_argument("--titel")
    opt = ap.parse_args()
    verzoek = opt.titel is not None

    def meld(**kw):
        """Voor de app, alleen bij een verzoek: een stap of de uitkomst, een regel per keer."""
        if verzoek:
            print("@@ " + json.dumps(kw, ensure_ascii=False), flush=True)

    cfg = instellingen()
    map_ = cfg["akkoorden"]
    if not map_ or not map_.is_dir():
        sys.exit(f"akkoordenmap niet gevonden, zet hem in {DATA / 'instellingen.json'}")
    staat = lees_staat()
    if opt.nakijken:
        fout = 0
        for naam, p in nakijken_alles(map_, staat):
            if p:
                fout += 1
                print(f"PROBLEEM {naam}: {'; '.join(p)}")
        print(f"{len(staat['geschreven'])} eigen bladen nagekeken, {fout} met een probleem")
        return 1 if fout else 0
    start = time.time()
    rapport = {"start": dt.datetime.now().isoformat(timespec="seconds"), "proef": str(opt.proef or ""),
               "geschreven": [], "onzeker": [], "mislukt": [], "vervangen": [], "overgedragen": [],
               "met_de_hand_weg": [], "niet_geschreven_bezet": [], "gestopt": ""}
    rdir = DATA / "rapporten"
    rdir.mkdir(parents=True, exist_ok=True)

    def klaar(reden="", uitkomst=None):
        meld(**(uitkomst or {"uitkomst": "klaar", "reden": reden}))
        rapport["gestopt"] = reden
        rapport["eind"] = dt.datetime.now().isoformat(timespec="seconds")
        naam = dt.datetime.now().strftime("%Y-%m-%d-%H%M") + ("-proef" if opt.proef else "")
        (rdir / f"{naam}.json").write_text(json.dumps(rapport, indent=1, ensure_ascii=False))
        print(json.dumps({k: (len(v) if isinstance(v, list) else v) for k, v in rapport.items()}, ensure_ascii=False))
        print(f"rapport: {rdir / (naam + '.json')}")

    meld(stap="lezen")
    if (DATA / "PAUZE").exists():
        return klaar("PAUZE staat aan", {"uitkomst": "pauze"})
    vrij = vrij_geheugen()
    rapport["vrij_geheugen"] = vrij
    if vrij < cfg["min_vrij_geheugen"]:
        return klaar(f"te weinig vrij geheugen ({vrij}%)", {"uitkomst": "geheugen", "vrij": vrij})

    doel = opt.proef or map_
    doel.mkdir(parents=True, exist_ok=True)
    bladen = lees_bladen(map_)
    if not opt.proef:
        with Slot(cfg["slot"]):
            opruimen(map_, staat, bladen, rapport)
        bewaar_staat(staat)
        bladen = lees_bladen(map_)

    tcache_p = DATA / "tags.json"
    tcache = json.loads(tcache_p.read_text()) if tcache_p.is_file() else {}
    nummers = bibliotheek(cfg["muziek"], map_, tcache)
    tcache_p.write_text(json.dumps(tcache, ensure_ascii=False))
    kand = []
    if verzoek:
        n = kies_nummer(nummers, opt.artiest or "", opt.titel)
        if not n:
            return klaar("niet in de muziekmap", {"uitkomst": "geen_bestand"})
        if heeft_blad(bladen, n["artist"], n["title"]) or (doel / bestandsnaam(n["artist"], n["title"])).exists():
            return klaar("heeft al een blad", {"uitkomst": "heeft_blad"})
        if not (60 <= n["duration"] <= 720):
            return klaar("te kort of te lang", {"uitkomst": "lengte"})
        kand.append((f"{vouw(n['artist'])}|{vouw(n['title'])}", n))
    for n in ([] if verzoek else nummers):
        k = f"{vouw(n['artist'])}|{vouw(n['title'])}"
        if opt.alleen and opt.alleen.lower() not in (n["artist"] + " " + n["title"]).lower():
            continue
        if not (60 <= n["duration"] <= 720) or k in staat["met_de_hand_weg"]:
            continue
        o = staat["overgeslagen"].get(k)
        if o and not opt.alleen and (o["reden"] == "onzeker" or o["pogingen"] >= cfg["pogingen"]):
            continue
        if heeft_blad(bladen, n["artist"], n["title"]):
            continue
        if opt.proef and (doel / bestandsnaam(n["artist"], n["title"])).exists():
            continue
        kand.append((k, n))
    kand.sort(key=lambda x: -x[1]["mtime"])  # nieuwste muziek eerst
    rapport["kandidaten"] = len(kand)

    meld(stap="laden")
    from blad import lrclib, maak, nakijken
    from pijplijn import Pijplijn
    pp = Pijplijn(str(DATA))
    duur = []
    uitkomst = None
    for i, (k, n) in enumerate(kand):
        if opt.limiet and i >= opt.limiet:
            return klaar("limiet")
        gemiddeld = sum(duur) / len(duur) if duur else 90
        if (time.time() - start) + gemiddeld > opt.max_minuten * 60:
            return klaar("tijd op")
        if vrij_geheugen() < cfg["min_vrij_geheugen"]:
            return klaar("te weinig vrij geheugen", {"uitkomst": "geheugen"})
        t0 = time.time()
        wie = {"artiest": n["artist"], "titel": n["title"]}
        try:
            res = pp.nummer(n["pad"], n["duration"], stap=lambda naam: meld(stap=naam))
            meld(stap="schrijven")
            lrc = lrclib(n["artist"], n["title"], n["album"], n["duration"])
            text, info = maak(n, res, (lrc or {}).get("syncedLyrics"), res["eens"])
        except Exception as e:
            o = staat["overgeslagen"].setdefault(k, {"reden": "fout", "pogingen": 0})
            o["pogingen"] += 1
            o["reden"] = "fout"
            rapport["mislukt"].append({**wie, "fout": str(e)[:200]})
            uitkomst = {"uitkomst": "fout", "fout": str(e)[:200]}
            if not opt.proef:
                bewaar_staat(staat)
            continue
        sec = round(time.time() - t0, 1)
        duur.append(sec)
        regel = {**wie, **info, "eens": round(res["eens"], 3), "sec": sec, "tijden": res["tijden"], "taal": res["lang"]}
        if res["eens"] < cfg["min_eens"]:
            staat["overgeslagen"][k] = {"reden": "onzeker", "pogingen": 1, "eens": round(res["eens"], 3)}
            rapport["onzeker"].append(regel)
            uitkomst = {"uitkomst": "onzeker", "eens": round(res["eens"], 3)}
            if not opt.proef:
                bewaar_staat(staat)
            continue
        problemen = nakijken(text, n)
        if problemen:
            o = staat["overgeslagen"].setdefault(k, {"reden": "fout", "pogingen": 0})
            o["pogingen"] += 1
            rapport["mislukt"].append({**wie, "fout": "nakijken: " + "; ".join(problemen)})
            uitkomst = {"uitkomst": "fout", "fout": "nakijken: " + "; ".join(problemen)}
            continue
        naam = bestandsnaam(n["artist"], n["title"])
        if opt.proef:
            ok = schrijf_nieuw(doel, naam, text)
        else:
            with Slot(cfg["slot"]):
                # vlak voor het schrijven nog eens kijken: misschien kwam er net een blad bij
                if heeft_blad(lees_bladen(map_), n["artist"], n["title"]):
                    rapport["niet_geschreven_bezet"].append(naam)
                    uitkomst = {"uitkomst": "heeft_blad"}
                    continue
                ok = schrijf_nieuw(map_, naam, text)
        if not ok:
            rapport["niet_geschreven_bezet"].append(naam)
            uitkomst = {"uitkomst": "heeft_blad"}
            continue
        regel["bestand"] = naam
        rapport["geschreven"].append(regel)
        uitkomst = {"uitkomst": "geschreven", "bestand": str(doel / naam)}
        if not opt.proef:
            staat["geschreven"][naam] = {"sha": sha(text), "sleutel": k, "artist": n["artist"], "title": n["title"],
                                         "datum": dt.date.today().isoformat(), "eens": round(res["eens"], 3)}
            staat["overgeslagen"].pop(k, None)
            # Op verzoek opnieuw gemaakt: niet meer als met de hand weggehaald tellen.
            staat["met_de_hand_weg"].pop(k, None)
            bewaar_staat(staat)
    return klaar("alles gedaan", uitkomst if verzoek else None)


if __name__ == "__main__":
    sys.exit(main() or 0)
