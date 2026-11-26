#!/usr/bin/env python3
"""Draws the sample library: made up artists, albums and tracks, with covers drawn by ImageMagick.

Writes tools/sample/covers/cover_*.jpg and tools/sample/albums.json, which tools/sample_music.py turns into
real MP3 files for an emulator, and tools/fake_navidrome.py serves as a pretend server.
Needs ImageMagick 7 (magick) and the fonts that come with macOS. Run from the repository root:
    python3 tools/sample_covers.py
"""
import json, math, os, re, subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "tools/sample/covers")
OUT = os.path.join(ROOT, "tools/sample/albums.json")
FONTS = "/System/Library/Fonts/Supplemental/"
S = 640

# artist, album, year, style, palette, on this phone (else Navidrome), text on the cover, tracks (title, seconds)
ALBUMS = [
    ("Kestrel Bay", "Midnight Arcade", "2024", "sun", ["#2b0a4f", "#ff4f9a", "#ffd166", "#ff4fd8"], True, None,
     [("Night Signal", 214), ("Afterglow Drive", 236), ("Pixel Rain", 198), ("Coastline 1987", 251), ("Midnight Arcade", 227), ("Neon Tide", 243)]),
    ("Odile Brandt Trio", "Blue Hour Sessions", "2023", "disc", ["#1d3a8a", "#0a1430", "#3d7bff", "#f2c14e"], False, None,
     [("Late Train to Lisbon", 262), ("Smoke and Velvet", 241), ("Blue Hour", 288), ("Quiet Corner", 219), ("Rue de la Paix", 305)]),
    ("The Paper Comets", "Sunday Static", "2025", "bubbles", ["#fff1c1", "#ffc8a8", "#ff8fab", "#7bdff2", "#b2f7ef", "#f7d6e0", "#ffd166"], True, ("THE PAPER COMETS", "Futura.ttc", "#3a2a4a"),
     [("Golden Static", 187), ("Bicycle Summer", 203), ("Polaroid Days", 195), ("Lemonade Sky", 176), ("Small Town Radio", 214), ("Paper Moon", 189)]),
    ("Juniper Vale", "Juniper Road", "2022", "hills", ["#f6efd9", "#cfe8d5", "#f4a259", "#8cb369", "#5b8e7d", "#2f5d50"], True, None,
     [("Wildflower Morning", 205), ("River Stones", 232), ("Lantern Song", 248), ("Home by Autumn", 221), ("Juniper Road", 264)]),
    ("Nova Lind", "Satellite Hearts", "2025", "orbit", ["#36215e", "#0d0b1e", "#9d8cff", "#ff9ecd", "#ff6fa5", "#ffe8a3"], True, None,
     [("Satellite Hearts", 199), ("Orbit", 183), ("Soft Landing", 226), ("Gravity Games", 204), ("Moonwalk Monday", 191), ("Ground Control", 238), ("Half Light", 175)]),
    ("Harbour Lights", "Static Gardens", "2021", "stripes", ["#f3e9d2", "#e4572e", "#29335c", "#f3a712"], True, ("HARBOUR LIGHTS", "DIN Condensed Bold.ttf", "#29335c"),
     [("Static Gardens", 212), ("Ferry Lights", 198), ("Low Tide", 241), ("Copper Wire", 187), ("Seawall", 226), ("All the Boats", 254)]),
    ("Moth & Lantern", "Glasshouse", "2019", "blur", ["#0f2027", "#2c5364", "#e96443", "#f8b195"], False, ("Glasshouse", "Didot.ttc", "#ffffff"),
     [("Glasshouse", 262), ("Fern", 233), ("Slow Bloom", 287), ("Condensation", 245), ("Moth", 219)]),
    ("Lumen Park", "Neon Botany", "2024", "waves", ["#081c15", "#52ffb8", "#00b4d8", "#b8f2e6"], True, None,
     [("Neon Botany", 251), ("Photosynthesis", 274), ("Night Garden", 238), ("Chlorophyll", 262), ("Bioluminescent", 289), ("Greenhouse Effect", 247)]),
    ("Frida Holm", "Kvällsljus", "2023", "moon", ["#1b263b", "#0d1b2a", "#fca311", "#e0e1dd"], True, ("FRIDA HOLM", "Futura.ttc", "#e0e1dd"),
     [("Kvällsljus", 201), ("Sista tåget", 189), ("Midsommar", 214), ("Under bron", 196), ("Vi två", 223)]),
    ("Signe Ek", "Sommarnatt", "2020", "blur", ["#ff9a8b", "#ff6a88", "#ffd3a5", "#a18cd1"], False, ("sommarnatt", "Futura.ttc", "#ffffff"),
     [("Sommarnatt", 207), ("Ljusa nätter", 194), ("Hela vägen hem", 228), ("Skärgård", 216)]),
    ("Ostkusten", "Hamnar", "2018", "blocks", ["#f2e8cf", "#bc4749", "#386641", "#264653", "#e9c46a"], True, ("OSTKUSTEN", "DIN Alternate Bold.ttf", "#264653"),
     [("Hamnar", 232), ("Fyrljus", 204), ("Nordanvind", 248), ("Kustvägen", 219), ("Båten hem", 237)]),
    ("Arlo Finch", "Paper Planes", "2022", "type", ["#f4f1de", "#e07a5f", "#3d405b"], True, ("PAPER\nPLANES", "Arial Black.ttf", "#3d405b"),
     [("Paper Planes", 213), ("Kitchen Table", 196), ("Letters Home", 241), ("Slow Train", 228), ("Northbound", 205), ("Window Seat", 219)]),
    ("June Okafor", "Golden Hour Radio", "2025", "disc", ["#7f4f24", "#3b1f0e", "#f4a261", "#ffe8d6"], False, ("JUNE OKAFOR", "Futura.ttc", "#ffe8d6"),
     [("Golden Hour Radio", 236), ("Honey", 214), ("Sunday Best", 251), ("Slow Dance", 263), ("Call Me Back", 229)]),
    ("The Late Arrivals", "Platform 9", "2017", "type", ["#111111", "#ffcc00", "#ffffff"], True, ("PLATFORM 9", "Impact.ttf", "#ffcc00"),
     [("Platform 9", 198), ("Last Call", 187), ("Rush Hour", 176), ("Signal Failure", 211), ("Night Bus", 224), ("Running Late", 193)]),
    ("Cassette Weather", "Overcast", "2021", "waves", ["#2b2d42", "#8d99ae", "#edf2f4", "#ef233c"], False, None,
     [("Overcast", 248), ("Drizzle", 231), ("Tape Hiss", 266), ("Pressure Front", 239)]),
    ("Mirela Costa", "Água Clara", "2024", "hills", ["#caf0f8", "#90e0ef", "#ffb703", "#48cae4", "#0096c7", "#023e8a"], False, ("Mirela Costa", "Didot.ttc", "#023e8a"),
     [("Água Clara", 224), ("Maré Alta", 207), ("Tarde em Lisboa", 239), ("Areia", 198), ("Saudade Leve", 251)]),
    ("Low Orbit Club", "Zero Gravity Disco", "2023", "tiles", ["#14213d", "#fca311", "#e5e5e5", "#ef476f", "#06d6a0"], True, None,
     [("Zero Gravity Disco", 264), ("Moon Boots", 241), ("Orbit Shuffle", 253), ("Space Station Funk", 277), ("Re-entry", 236)]),
    ("Hollow Pines", "Cabin Lights", "2020", "moon", ["#2d3a3a", "#141c1c", "#f6bd60", "#84a59d"], False, None,
     [("Cabin Lights", 233), ("Woodsmoke", 218), ("First Snow", 247), ("Pine Needles", 205)]),
    ("Riviera Youth", "Postcards", "2025", "stripes", ["#fefae0", "#219ebc", "#fb8500", "#ffb703"], True, ("RIVIERA YOUTH", "Futura.ttc", "#023047"),
     [("Postcards", 184), ("Sunscreen", 192), ("Vespa", 176), ("Gelato", 201), ("Last Summer", 213), ("Coastal Road", 188), ("Riviera", 197)]),
    ("Ada Mercer", "Second Nature", "2024", "blur", ["#3a0ca3", "#7209b7", "#f72585", "#4cc9f0"], True, ("ADA MERCER", "Futura.ttc", "#ffffff"),
     [("Second Nature", 196), ("Electric Blue", 203), ("Overthinking", 188), ("Good Days", 211), ("Afterparty", 199), ("Mirror", 207)]),
    ("Kite Theory", "Altitude", "2022", "blocks", ["#edf6f9", "#006d77", "#e29578", "#83c5be", "#ffddd2"], False, ("KITE THEORY", "DIN Alternate Bold.ttf", "#006d77"),
     [("Altitude", 238), ("Crosswind", 221), ("Updraft", 246), ("Paper Sky", 213)]),
    ("Disco Formal", "Mirrorball Manners", "2026", "tiles", ["#1a1423", "#c77dff", "#ffd60a", "#e0aaff", "#ff8fab"], False, ("DISCO FORMAL", "Futura.ttc", "#ffd60a"),
     [("Mirrorball Manners", 258), ("Black Tie", 244), ("RSVP", 231), ("Dance Card", 266)]),
    ("Sunken Choir", "Undertow", "2019", "waves", ["#03045e", "#0077b6", "#90e0ef", "#caf0f8"], True, None,
     [("Undertow", 263), ("Shipwreck Hymn", 287), ("Deep Water", 249), ("Lighthouse Keeper", 271), ("Salt", 233)]),
    ("Polly Marsh", "Little Fires", "2026", "type", ["#fff3e0", "#d62828", "#003049"], False, ("little\nfires", "Georgia Bold.ttf", "#d62828"),
     [("Little Fires", 207), ("Matchbox", 193), ("Ember", 224), ("Kindling", 216), ("Smoke Signals", 238)]),
    ("Elin Sjöberg", "Ljusår", "2025", "bubbles", ["#e0fbfc", "#c2dfe3", "#ee6c4d", "#3d5a80", "#98c1d9", "#293241", "#f4d35e"], True, ("ELIN SJÖBERG", "Futura.ttc", "#293241"),
     [("Ljusår", 211), ("Stjärnfall", 198), ("Norrsken", 226), ("Tusen mil", 204)]),
]


def slug(s):
    import unicodedata
    s = unicodedata.normalize("NFKD", s).encode("ascii", "ignore").decode().lower()
    return re.sub(r"[^a-z0-9]+", "_", s).strip("_")


def draw(style, p):
    """ImageMagick arguments for one cover, from a style and a palette."""
    c = S / 2
    if style == "sun":
        args = ["-size", f"{S}x{S}", f"gradient:{p[0]}-{p[1]}",
                "-fill", p[2], "-draw", f"circle {c},{S*0.47} {c},{S*0.19}",
                "-fill", p[0], "-draw", f"rectangle 0,{S*0.5} {S},{S}"]
        for y, h in ((0.36, 0.012), (0.40, 0.016), (0.44, 0.02)):
            args += ["-fill", p[1], "-draw", f"rectangle 0,{S*y} {S},{S*(y+h)}"]
        args += ["-stroke", p[3], "-strokewidth", "3", "-fill", "none"]
        for y in (0.56, 0.63, 0.72, 0.84, 0.99):
            args += ["-draw", f"line 0,{S*y} {S},{S*y}"]
        for x in (-0.4, 0, 0.25, 0.5, 0.75, 1, 1.4):
            args += ["-draw", f"line {c},{S*0.5} {S*x},{S}"]
        return args
    if style == "disc":
        return ["-size", f"{S}x{S}", f"radial-gradient:{p[0]}-{p[1]}",
                "-fill", p[2], "-draw", f"circle {S*0.42},{S*0.56} {S*0.42},{S*0.25}",
                "-fill", "none", "-stroke", p[3], "-strokewidth", "7", "-draw", f"arc {S*0.52},{S*0.16} {S*0.94},{S*0.58} 200,340",
                "-strokewidth", "4", "-draw", f"arc {S*0.47},{S*0.11} {S*0.99},{S*0.63} 210,330",
                "-stroke", "none", "-fill", p[3], "-draw", f"circle {S*0.76},{S*0.76} {S*0.76},{S*0.7}"]
    if style == "bubbles":
        spots = [(0.34, 0.36, 0.22), (0.64, 0.42, 0.19), (0.47, 0.69, 0.19), (0.76, 0.76, 0.1), (0.23, 0.78, 0.08)]
        args = ["-size", f"{S}x{S}", f"gradient:{p[0]}-{p[1]}"]
        for (x, y, r), col in zip(spots, p[2:]):
            args += ["-fill", col, "-draw", f"circle {S*x},{S*y} {S*x},{S*(y-r)}"]
        return args
    if style == "hills":
        return ["-size", f"{S}x{S}", f"gradient:{p[0]}-{p[1]}",
                "-fill", p[2], "-draw", f"circle {S*0.7},{S*0.3} {S*0.7},{S*0.21}",
                "-fill", p[3], "-draw", f"ellipse {S*0.25},{S*0.76} {S*0.6},{S*0.26} 0,360",
                "-fill", p[4], "-draw", f"ellipse {S*0.8},{S*0.86} {S*0.6},{S*0.28} 0,360",
                "-fill", p[5], "-draw", f"ellipse {S*0.42},{S*1.04} {S*0.8},{S*0.26} 0,360"]
    if style == "orbit":
        args = ["-size", f"{S}x{S}", f"radial-gradient:{p[0]}-{p[1]}",
                "-fill", "none", "-stroke", p[2], "-strokewidth", "4", "-draw", f"ellipse {c},{S*0.52} {S*0.4},{S*0.14} 0,360",
                "-stroke", p[3], "-strokewidth", "3", "-draw", f"ellipse {c},{S*0.52} {S*0.3},{S*0.3} 0,360",
                "-stroke", "none", "-fill", p[4], "-draw", f"circle {c},{S*0.52} {c},{S*0.4}",
                "-fill", p[5], "-draw", f"circle {S*0.8},{S*0.44} {S*0.8},{S*0.412}", "-fill", "white"]
        for x, y in ((0.16, 0.17), (0.82, 0.14), (0.3, 0.86), (0.88, 0.86), (0.12, 0.56), (0.62, 0.1)):
            args += ["-draw", f"circle {S*x},{S*y} {S*x},{S*y-3}"]
        return args
    if style == "stripes":
        args = ["-size", f"{S}x{S}", f"xc:{p[0]}"]
        for i, col in enumerate(p[1:]):
            o = S * (0.18 + i * 0.2)
            args += ["-fill", col, "-draw", f"polygon {o},{S} {o+S*0.14},{S} {o+S*0.74},0 {o+S*0.6},0"]
        return args
    if style == "blocks":
        return ["-size", f"{S}x{S}", f"xc:{p[0]}",
                "-fill", p[1], "-draw", f"rectangle {S*0.1},{S*0.38} {S*0.5},{S*0.9}",
                "-fill", p[2], "-draw", f"circle {S*0.66},{S*0.55} {S*0.66},{S*0.3}",
                "-fill", p[3], "-draw", f"rectangle {S*0.5},{S*0.55} {S*0.9},{S*0.9}",
                "-fill", p[4], "-draw", f"circle {S*0.3},{S*0.38} {S*0.3},{S*0.3}"]
    if style == "waves":
        args = ["-size", f"{S}x{S}", f"xc:{p[0]}", "-fill", "none", "-strokewidth", "5"]
        for i in range(12):
            col = p[1 + i % (len(p) - 1)]
            y0 = S * (0.16 + i * 0.06)
            pts = " ".join(f"{x},{y0 + math.sin(x / S * 2 * math.pi * 1.5 + i * 0.5) * S * 0.05:.1f}" for x in range(0, S + 16, 16))
            args += ["-stroke", col, "-draw", f"polyline {pts}"]
        return args
    if style == "blur":
        return ["-size", f"{S}x{S}", f"xc:{p[0]}",
                "-fill", p[1], "-draw", f"circle {S*0.25},{S*0.3} {S*0.25},{S*-0.05}",
                "-fill", p[2], "-draw", f"circle {S*0.8},{S*0.65} {S*0.8},{S*0.3}",
                "-fill", p[3], "-draw", f"circle {S*0.35},{S*0.9} {S*0.35},{S*0.7}",
                "-blur", "0x70"]
    if style == "moon":
        args = ["-size", f"{S}x{S}", f"gradient:{p[0]}-{p[1]}",
                "-fill", p[2], "-draw", f"circle {S*0.5},{S*0.42} {S*0.5},{S*0.2}",
                "-fill", p[0], "-draw", f"circle {S*0.6},{S*0.36} {S*0.6},{S*0.15}",
                "-fill", p[3]]
        for x, y in ((0.14, 0.2), (0.86, 0.12), (0.2, 0.7), (0.8, 0.62), (0.5, 0.82), (0.32, 0.12)):
            args += ["-draw", f"circle {S*x},{S*y} {S*x},{S*y-2.5}"]
        return args
    if style == "tiles":
        args = ["-size", f"{S}x{S}", f"xc:{p[0]}"]
        n, gap = 5, S * 0.02
        cell = (S - gap * (n + 1)) / n
        for r in range(n):
            for k in range(n):
                col = p[1 + (r * 3 + k * 2) % (len(p) - 1)] if (r + k) % 2 == 0 else p[0]
                x, y = gap + k * (cell + gap), gap + r * (cell + gap)
                args += ["-fill", col, "-draw", f"roundrectangle {x},{y} {x+cell},{y+cell} 10,10"]
        return args
    if style == "type":
        return ["-size", f"{S}x{S}", f"xc:{p[0]}", "-fill", p[1], "-draw", f"circle {S*0.78},{S*0.24} {S*0.78},{S*0.1}"]
    raise ValueError(style)


def text(label, font, colour, style):
    """The words on the cover: big for the type covers, small along the top for the others."""
    if style == "type":
        return ["-font", FONTS + font, "-fill", colour, "-pointsize", str(int(S * 0.17)), "-interline-spacing", "-12",
                "-gravity", "southwest", "-annotate", f"+{int(S*0.07)}+{int(S*0.07)}", label]
    return ["-font", FONTS + font, "-fill", colour, "-pointsize", str(int(S * 0.055)),
            "-gravity", "northwest", "-annotate", f"+{int(S*0.06)}+{int(S*0.06)}", label]


def tint(img):
    """The most colourful of the cover's main colours, for headers, the player and the mini player."""
    r = subprocess.run(["magick", img, "-resize", "64x64", "-colors", "6", "-format", "%c", "histogram:info:"], capture_output=True, text=True)
    best, score = (80, 80, 80), -1
    for line in r.stdout.splitlines():
        m = re.search(r"(\d+):\s*\(\s*([\d.]+),\s*([\d.]+),\s*([\d.]+)", line)
        if not m:
            continue
        n, rgb = int(m.group(1)), tuple(int(float(x)) for x in m.groups()[1:4])
        mx, mn = max(rgb), min(rgb)
        sat = (mx - mn) / mx if mx else 0
        s = sat * 2 + (n / 4096) + (0.4 if 60 < mx < 240 else 0)
        if s > score:
            best, score = rgb, s
    return "0xFF%02X%02X%02X" % best


GENRES = {"sun": "Electronic", "disc": "Jazz", "bubbles": "Indie Pop", "hills": "Folk", "orbit": "Pop", "stripes": "Indie",
          "blocks": "Rock", "waves": "Alternative", "blur": "Pop", "moon": "Singer-songwriter", "tiles": "Dance", "type": "Rock"}
# A few albums get the genre their music has rather than the one their cover style suggests.
GENRE_FIX = {"Odile Brandt Trio": "Jazz", "June Okafor": "Soul", "Mirela Costa": "Bossa Nova", "Frida Holm": "Svensk pop",
             "Signe Ek": "Svensk pop", "Elin Sjöberg": "Svensk pop", "Ostkusten": "Svensk pop", "Arlo Finch": "Singer-songwriter",
             "Polly Marsh": "Singer-songwriter", "Juniper Vale": "Folk", "Hollow Pines": "Folk", "Kestrel Bay": "Electronic"}

os.makedirs(RES, exist_ok=True)
for old in os.listdir(RES):
    if old.startswith("cover_"):
        os.remove(os.path.join(RES, old))
out = []
for artist, album, year, style, palette, local, words, tracks in ALBUMS:
    sid = slug(artist) + "_" + slug(album)
    dest = os.path.join(RES, f"cover_{sid}.jpg")
    args = ["magick"] + draw(style, palette)
    if words:
        args += text(*words, style)
    subprocess.run(args + ["-quality", "86", dest], check=True)
    out.append(dict(id=sid, artist=artist, album=album, year=year, genre=GENRE_FIX.get(artist, GENRES[style]), local=local,
                    cover=f"cover_{sid}.jpg", tracks=[dict(title=t, seconds=d) for t, d in tracks]))
    print(artist, "|", album, "|", style)
json.dump(out, open(OUT, "w"), ensure_ascii=False, indent=1)
print(len(ALBUMS), "albums")
