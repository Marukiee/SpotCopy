"""De zware stappen per nummer: zang los (Demucs), tellen en toonsoort (madmom), akkoorden (BTC), woorden met tijden
(mlx-whisper) en een tweede luisteraar ter controle (Chord-CNN-LSTM). Modellen staan in <data>/modellen en in de cache
van Hugging Face; er wordt niets gedownload (HF_HUB_OFFLINE)."""
import json
import os
import subprocess
import sys
import tempfile
import time

os.environ.setdefault("HF_HUB_OFFLINE", "1")

import numpy as np  # noqa: E402

from chordlib import predict, read_lab, agreement, beat_sync  # noqa: E402

BTC_NAMES = 25
CFG = {"pen": 1.0, "pen1": 0.0, "pen3": 0.0, "off": 0.1}  # bevroren instelling ronde 3


def load_audio(path, sr, channels):
    raw = subprocess.check_output(["ffmpeg", "-v", "error", "-i", path, "-f", "f32le", "-ac", str(channels),
                                   "-ar", str(sr), "-"], stdin=subprocess.DEVNULL)
    return np.frombuffer(raw, dtype=np.float32).reshape(-1, channels).T.copy()


class Pijplijn:
    def __init__(self, data):
        self.data = data
        self.modellen = os.path.join(data, "modellen")
        self._demucs = None
        self._btc = None

    # ---------- Demucs ----------
    def scheiden(self, audio, map_):
        import soundfile as sf
        import torch
        from demucs.apply import apply_model
        from demucs.pretrained import get_model
        if self._demucs is None:
            self._demucs = get_model("htdemucs")
            self._demucs.eval()
        m = self._demucs
        wav = torch.from_numpy(load_audio(audio, m.samplerate, 2))
        ref = wav.mean(0)
        mean, std = ref.mean(), ref.std()
        dev = "mps" if torch.backends.mps.is_available() else "cpu"
        with torch.no_grad():
            out = apply_model(m, ((wav - mean) / std)[None], device=dev, shifts=0, split=True, overlap=0.25,
                              progress=False)[0]
        out = out * std + mean
        src = {n: out[i].mean(0).cpu().numpy() for i, n in enumerate(m.sources)}
        sf.write(os.path.join(map_, "mix.wav"), wav.mean(0).numpy(), m.samplerate)
        sf.write(os.path.join(map_, "vocals.wav"), src["vocals"], m.samplerate)
        sf.write(os.path.join(map_, "harm.wav"), src["bass"] + src["other"], m.samplerate)

    # ---------- madmom ----------
    def tellen(self, mix):
        from madmom.features.downbeats import RNNDownBeatProcessor, DBNDownBeatTrackingProcessor
        from madmom.features.key import CNNKeyRecognitionProcessor, key_prediction_to_label
        bd = DBNDownBeatTrackingProcessor(beats_per_bar=[3, 4], fps=100)(RNNDownBeatProcessor()(mix))
        beats = [[round(float(t), 3), int(n)] for t, n in bd]
        key = key_prediction_to_label(CNNKeyRecognitionProcessor()(mix))
        return beats, key

    # ---------- BTC ----------
    def btc(self, harm):
        import librosa
        import torch
        d = os.path.join(self.modellen, "btc")
        if self._btc is None:
            sys.path.insert(0, d)
            np.float = float  # oude BTC-code verwacht deze namen nog
            np.int = int
            import yaml
            from btc_model import BTC_model
            from utils.hparams import HParams
            cfg = HParams(**yaml.safe_load(open(os.path.join(d, "run_config.yaml"))))
            model = BTC_model(config=cfg.model)
            ck = torch.load(os.path.join(d, "btc_model.pt"), map_location="cpu", weights_only=False)
            model.load_state_dict(ck["model"])
            model.eval()
            self._btc = (model, cfg, ck["mean"], ck["std"])
        model, cfg, mean, std = self._btc
        y, sr = librosa.load(harm, sr=cfg.mp3["song_hz"], mono=True)
        step = int(sr * cfg.mp3["inst_len"])
        parts = [librosa.cqt(y[i:i + step], sr=sr, n_bins=cfg.feature["n_bins"],
                             bins_per_octave=cfg.feature["bins_per_octave"], hop_length=cfg.feature["hop_length"])
                 for i in range(0, len(y), step) if len(y[i:i + step]) > cfg.feature["hop_length"]]
        f = (np.log(np.abs(np.concatenate(parts, axis=1)) + 1e-6).T - mean) / std
        n = cfg.model["timestep"]
        f = np.pad(f, ((0, n - f.shape[0] % n), (0, 0)))
        x = torch.tensor(f, dtype=torch.float32)[None]
        probs = []
        with torch.no_grad():
            for t in range(f.shape[0] // n):
                h, _ = model.self_attn_layers(x[:, n * t:n * (t + 1), :])
                probs.append(torch.softmax(model.output_layer.output_projection(h), -1)[0].numpy())
        fps = n / cfg.mp3["inst_len"]
        dur = len(y) / sr
        return np.concatenate(probs)[:int(np.ceil(dur * fps))], fps

    # ---------- whisper ----------
    def woorden(self, vocals):
        import mlx_whisper
        r = mlx_whisper.transcribe(vocals, path_or_hf_repo="mlx-community/whisper-large-v3-turbo",
                                   word_timestamps=True, condition_on_previous_text=False, verbose=None,
                                   no_speech_threshold=0.6, compression_ratio_threshold=2.2)
        words = [{"w": w["word"].strip(), "s": round(w["start"], 3), "e": round(w["end"], 3)}
                 for seg in r["segments"] for w in seg.get("words", [])]
        return words, r.get("language")

    # ---------- tweede luisteraar ----------
    def controle(self, harm, lab):
        d = os.path.join(self.modellen, "cnnlstm")
        env = dict(os.environ, PYTHONPATH=d + os.pathsep + os.path.join(self.data, "stubs"))
        subprocess.run([sys.executable, "chord_recognition.py", harm, lab], cwd=d, env=env, timeout=600,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL, check=True)
        return read_lab(lab)

    def nummer(self, audio, dur, stap=None):
        """Alles voor een nummer. Geeft dict met akkoorden, tellen, toonsoort, woorden, eens (0..1) en tijden.
        stap(naam) hoort het begin van elke stap (voor de voortgang in de app)."""
        t = {}
        stap = stap or (lambda naam: None)
        with tempfile.TemporaryDirectory(prefix="akkoorden-") as tmp:
            stap("demucs")
            t0 = time.time(); self.scheiden(audio, tmp); t["demucs"] = time.time() - t0
            stap("madmom")
            t0 = time.time(); beats, key = self.tellen(os.path.join(tmp, "mix.wav")); t["madmom"] = time.time() - t0
            if len(beats) < 8:
                raise RuntimeError("te weinig tellen gevonden")
            stap("btc")
            t0 = time.time(); probs, fps = self.btc(os.path.join(tmp, "harm.wav")); t["btc"] = time.time() - t0
            stap("whisper")
            t0 = time.time(); words, lang = self.woorden(os.path.join(tmp, "vocals.wav")); t["whisper"] = time.time() - t0
            stap("controle")
            t0 = time.time(); tweede = self.controle(os.path.join(tmp, "harm.wav"), os.path.join(tmp, "c.lab"))
            t["controle"] = time.time() - t0
        segs = predict(probs, fps, beats, dur, **CFG)
        # zelfde behandeling als bij het meten: per tel, dan even ver naar voren
        tweede = [[max(a - CFG["off"], 0.0), max(b - CFG["off"], 0.0), l] for a, b, l in beat_sync(tweede, beats, dur)]
        return {"segs": segs, "beats": beats, "key": key, "words": words, "lang": lang,
                "eens": agreement(segs, tweede, dur), "tijden": {k: round(v, 1) for k, v in t.items()}}
