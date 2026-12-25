#!/usr/bin/env bash
# Runs the prototype with a capture script and waits until it quits.
#   scripts/run.sh <out-dir> "<script>" [extra env as KEY=VALUE ...]
# Only the app's own windows are captured (screencapture -l), never the screen.
# QUIET=1 runs it behind everything else: it never comes to the front, and is stopped at once if it does.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT="$1"; SCRIPT="$2"; shift 2
mkdir -p "$OUT"
pkill -f "dist.noindex/PixelPlayer Dev.app/Contents/MacOS" 2>/dev/null || true
[ -n "${QUIET:-}" ] && set -- PP_QUIET=1 "$@"
env PP_DEBUG_DIR="$OUT" PP_WINDOW="${PP_WINDOW:-1180x760}" PP_FREEZE=1 PP_SCRIPT="$SCRIPT" "$@" \
  "dist.noindex/PixelPlayer Dev.app/Contents/MacOS/PixelPlayerMac" >"$OUT/run.log" 2>&1 &
PID=$!
if [ -n "${QUIET:-}" ]; then
  for _ in $(seq 1 1500); do
    kill -0 $PID 2>/dev/null || exit 0
    if lsappinfo info -only pid "$(lsappinfo front)" | grep -Eq "pid *= *$PID( |$)"; then kill $PID; echo "came to the front, stopped" >&2; exit 1; fi
    sleep 0.2
  done
  kill $PID 2>/dev/null || true; exit 0
fi
sleep 1.2; open "dist.noindex/PixelPlayer Dev.app" >/dev/null 2>&1 || true   # brings it to the front, so the glass is drawn as in use
# The app quits itself at the end of the script; a stuck run is stopped after five minutes.
for _ in $(seq 1 600); do kill -0 $PID 2>/dev/null || break; sleep 0.5; done
kill $PID 2>/dev/null || true
