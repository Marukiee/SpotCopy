#!/usr/bin/env python3
"""Turns the sample library (tools/sample/albums.json) into real MP3 files: a short synthesised tune per track,
with title, artist, album, year, genre, track number, the drawn cover and made up synced lyrics inside.

    python3 tools/sample_music.py            # writes build/sample-music/{phone,server}/<artist>/<album>/
    adb push build/sample-music/phone/. /sdcard/Music/SpotCopy/

"phone" holds the albums marked as on this phone, for an emulator; "server" the ones marked as on Navidrome,
for tools/fake_navidrome.py. Tracks last a quarter of their listed length to keep the files small.
Needs ffmpeg.
"""
import concurrent.futures, hashlib, json, os, subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SAMPLE = os.path.join(ROOT, "tools/sample")
OUT = os.path.join(ROOT, "build/sample-music")


def tune(seed, shift):
    """An ffmpeg aevalsrc expression: soft chords with a plucked arpeggio, different per album."""
    h = int(hashlib.md5(seed.encode()).hexdigest(), 16)
    root = [98.0, 110.0, 123.5, 130.8, 146.8][h % 5] * 2 ** (shift / 12)
    prog = [[0, 5, 7, 5], [0, 8, 3, 10], [0, 7, 9, 5], [0, 9, 5, 7], [0, 5, 10, 3]][(h // 5) % 5]
    bar = [1.8, 2.0, 2.2, 2.4][(h // 25) % 4]
    step = bar / 8
    semis = f"if(eq(ld(0),0),{prog[0]},if(eq(ld(0),1),{prog[1]},if(eq(ld(0),2),{prog[2]},{prog[3]})))"
    arp = f"if(eq(mod(floor(t/{step}),4),0),1,if(eq(mod(floor(t/{step}),4),1),1.2599,if(eq(mod(floor(t/{step}),4),2),1.4983,2)))"
    return (f"st(0,mod(floor(t/{bar}),4));st(1,{root}*pow(2,({semis})/12));"
            f"0.08*(sin(2*PI*ld(1)*t)+sin(2*PI*ld(1)*1.2599*t)+sin(2*PI*ld(1)*1.4983*t))"
            f"+0.18*exp(-7*mod(t,{step}))*sin(2*PI*ld(1)*2*{arp}*t)"
            f"+0.16*exp(-3*mod(t,{bar/2}))*sin(PI*ld(1)*t)")


LINES = ["Streetlights hum a quiet tune", "We left the radio on all night", "Paper boats along the harbour wall",
         "Count the stars until the morning", "Your jacket smells like summer rain", "Every corner knows our names",
         "Slow down, the road will wait", "Write it on the back of a ticket", "Neon fading into blue",
         "Hold the moment, let it ring", "Somewhere a window opens wide", "We were never in a hurry"]


def lyrics(album, i, seconds):
    """Made up synced lyrics (LRC): the title, then lines picked per track, spread over the song."""
    h = int(hashlib.md5(f"{album['id']}{i}".encode()).hexdigest(), 16)
    words = [album["tracks"][i]["title"]] + [LINES[(h >> (4 * k)) % len(LINES)] for k in range(7)]
    step = (seconds - 6) / len(words)
    return "\n".join(f"[{int((3 + n * step) // 60):02d}:{(3 + n * step) % 60:05.2f}]{w}" for n, w in enumerate(words))


def add_lyrics(path, text):
    """ffmpeg can't write a real ID3 USLT frame, so add one to the ID3v2.3 tag it made (UTF-16, as 2.3 wants)."""
    data = open(path, "rb").read()
    size = (data[6] << 21) | (data[7] << 14) | (data[8] << 7) | data[9]
    frames = data[10:10 + size]
    end = 0
    while end + 10 <= len(frames) and frames[end] != 0:  # walk the frames; what follows is padding
        end += 10 + int.from_bytes(frames[end + 4:end + 8], "big")
    frames = frames[:end]
    body = b"\x01eng" + "\ufeff".encode("utf-16-le") + b"\x00\x00" + "\ufeff".encode("utf-16-le") + text.encode("utf-16-le")
    frame = b"USLT" + len(body).to_bytes(4, "big") + b"\x00\x00" + body
    tag = frames + frame
    n = len(tag)
    header = data[:6] + bytes([(n >> 21) & 0x7F, (n >> 14) & 0x7F, (n >> 7) & 0x7F, n & 0x7F])
    open(path, "wb").write(header + tag + data[10 + size:])


def make(job):
    album, i, track, dest = job
    if os.path.exists(dest):
        return dest
    seconds = max(30, track["seconds"] // 4)
    expr = tune(album["id"], [0, 3, -2, 5, -4, 2][i % 6])
    cmd = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
           "-f", "lavfi", "-i", f"aevalsrc='{expr}':s=44100:d={seconds}",
           "-i", os.path.join(SAMPLE, "covers", album["cover"]),
           "-map", "0:a", "-map", "1:v",
           "-af", f"afade=t=in:d=1.5,afade=t=out:st={seconds - 3}:d=3,volume=0.9",
           "-c:a", "libmp3lame", "-b:a", "64k", "-ac", "1", "-c:v", "mjpeg", "-id3v2_version", "3",
           "-metadata", f"title={track['title']}", "-metadata", f"artist={album['artist']}",
           "-metadata", f"album_artist={album['artist']}", "-metadata", f"album={album['album']}",
           "-metadata", f"genre={album['genre']}", "-metadata", f"date={album['year']}",
           "-metadata", f"track={i + 1}/{len(album['tracks'])}",
           "-metadata:s:v", "title=Album cover", "-metadata:s:v", "comment=Cover (front)",
           "-disposition:v", "attached_pic", dest]
    subprocess.run(cmd, check=True)
    add_lyrics(dest, lyrics(album, i, seconds))
    return dest


def safe(name):
    return "".join(c if c not in '/\\:*?"<>|' else "_" for c in name)


import shutil
shutil.rmtree(OUT, ignore_errors=True)
jobs = []
words = {}
for album in json.load(open(os.path.join(SAMPLE, "albums.json"))):
    folder = os.path.join(OUT, "phone" if album["local"] else "server", safe(album["artist"]), safe(album["album"]))
    os.makedirs(folder, exist_ok=True)
    for i, track in enumerate(album["tracks"]):
        jobs.append((album, i, track, os.path.join(folder, f"{i + 1:02d} {safe(track['title'])}.mp3")))
        words[f"{album['id']}_{i}"] = lyrics(album, i, max(30, track["seconds"] // 4))

with concurrent.futures.ThreadPoolExecutor(max_workers=os.cpu_count() or 4) as pool:
    for n, path in enumerate(pool.map(make, jobs), 1):
        if n % 20 == 0 or n == len(jobs):
            print(n, "/", len(jobs), flush=True)

json.dump(words, open(os.path.join(OUT, "lyrics.json"), "w"), ensure_ascii=False)
