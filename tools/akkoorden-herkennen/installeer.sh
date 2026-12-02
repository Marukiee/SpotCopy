#!/bin/zsh
# Zet de akkoordentool klaar in ~/Library/Application Support/akkoorden-herkennen (niets in de repo).
#
#   ./installeer.sh --van-venv PAD --btc PAD --cnnlstm PAD [--muziek PAD] [--akkoorden PAD] [--slot PAD]
#       kopieert pakketten en modellen die al op deze Mac staan (geen download)
#   ./installeer.sh --pip --btc PAD --cnnlstm PAD ...
#       installeert de pakketten met pip uit requirements.txt (dat is wel een download)
#   ./installeer.sh --alleen-app
#       zet alleen de scripts opnieuw neer (na een wijziging in de repo)
#
# --btc: map met btc_model.py, utils/, run_config.yaml en btc_model.pt (BTC-ISMIR19, MIT)
# --cnnlstm: map met chord_recognition.py en cache_data/ (Chord-CNN-LSTM, MIT)
# Whisper (mlx-community/whisper-large-v3-turbo) en Demucs (htdemucs) moeten al in de Hugging Face-cache staan.
set -e
HIER=${0:A:h}
DATA="$HOME/Library/Application Support/akkoorden-herkennen"
mkdir -p "$DATA/app" "$DATA/modellen" "$DATA/rapporten"
cp "$HIER"/*.py "$DATA/app/"
echo "scripts: $DATA/app"
[[ "$1" == "--alleen-app" ]] && exit 0

VAN= BTC= CL= PIP= MUZIEK="$HOME/Music" AKK= SLOT=
while (( $# )); do
  case "$1" in
    --van-venv) VAN="$2"; shift 2;;
    --pip) PIP=1; shift;;
    --btc) BTC="$2"; shift 2;;
    --cnnlstm) CL="$2"; shift 2;;
    --muziek) MUZIEK="$2"; shift 2;;
    --akkoorden) AKK="$2"; shift 2;;
    --slot) SLOT="$2"; shift 2;;
    *) echo "onbekend: $1"; exit 1;;
  esac
done

PY=/opt/homebrew/opt/python@3.12/bin/python3.12
[[ -x "$PY" ]] || PY=$(command -v python3.12)
if [[ ! -x "$DATA/venv/bin/python" ]]; then
  "$PY" -m venv "$DATA/venv"
fi
SP=$("$DATA/venv/bin/python" -c "import sysconfig; print(sysconfig.get_paths()['purelib'])")
if [[ -n "$VAN" ]]; then
  VSP=$("$VAN/bin/python" -c "import sysconfig; print(sysconfig.get_paths()['purelib'])")
  rsync -a --exclude 'pip*' --exclude '_distutils_hack' --exclude 'distutils-precedence.pth' "$VSP/" "$SP/"
  echo "pakketten gekopieerd uit $VAN"
elif [[ -n "$PIP" ]]; then
  "$DATA/venv/bin/pip" install -r "$HIER/requirements.txt"
  "$DATA/venv/bin/pip" install --no-build-isolation "git+https://github.com/CPJKU/madmom.git"
fi

if [[ -n "$BTC" ]]; then
  mkdir -p "$DATA/modellen/btc"
  rsync -a "$BTC/btc_model.py" "$BTC/run_config.yaml" "$BTC/LICENSE" "$BTC/utils" "$DATA/modellen/btc/"
  cp "$BTC/test/btc_model.pt" "$DATA/modellen/btc/" 2>/dev/null || cp "$BTC/btc_model.pt" "$DATA/modellen/btc/"
fi
if [[ -n "$CL" ]]; then
  rsync -a --exclude .git "$CL/" "$DATA/modellen/cnnlstm/"
fi

# lege stand-ins voor pakketten die Chord-CNN-LSTM alleen voor plots en training importeert
S="$DATA/stubs"
mkdir -p "$S/matplotlib" "$S/seaborn" "$S/pydub" "$S/jams" "$S/pumpp"
print 'def use(*a, **k): pass' > "$S/matplotlib/__init__.py"
print 'def __getattr__(n): return None' > "$S/matplotlib/pyplot.py"
: > "$S/seaborn/__init__.py"; : > "$S/jams/__init__.py"; : > "$S/pumpp/__init__.py"; : > "$S/pydub/__init__.py"
cat > "$S/pydub/utils.py" <<'PY'
import json, subprocess
def mediainfo(path):
    j = json.loads(subprocess.check_output(["ffprobe", "-v", "error", "-show_streams", "-of", "json", path]))
    return {k: str(v) for k, v in j["streams"][0].items()}
PY

if [[ ! -f "$DATA/instellingen.json" && -n "$AKK" ]]; then
  "$DATA/venv/bin/python" - "$MUZIEK" "$AKK" "$SLOT" "$DATA/instellingen.json" <<'PY'
import json, sys
m, a, s, p = sys.argv[1:]
json.dump({"muziek": m, "akkoorden": a, "slot": s or None, "min_eens": 0.70, "min_vrij_geheugen": 25, "pogingen": 2},
          open(p, "w"), indent=1, ensure_ascii=False)
PY
fi
"$DATA/venv/bin/python" -c "import torch, demucs, madmom, librosa, mlx_whisper, yaml; print('omgeving in orde')"
echo "klaar: $DATA"
