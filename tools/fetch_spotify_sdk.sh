#!/bin/sh
# Fetches Spotify's App Remote SDK into app/libs, where the build looks for it. Spotify's own file from its official
# release on GitHub (spotify/android-sdk, v0.8.0-appremote_v2.1.0-auth); it stays out of git because the repository is
# public. The file is checked against the checksum it had when it was first fetched (2 December 2026), so a changed
# file is never built in.
#     sh tools/fetch_spotify_sdk.sh
set -eu
cd "$(dirname "$0")/.."
NAME=spotify-app-remote-release-0.8.0.aar
URL=https://github.com/spotify/android-sdk/releases/download/v0.8.0-appremote_v2.1.0-auth/$NAME
SHA256=b5a6dd880eaf01f63a871cba9ef7af77c341f8a94ffc8fdf2e9021f9a9d4c198
OUT=app/libs/$NAME

check() { [ "$(shasum -a 256 "$1" | cut -d' ' -f1)" = "$SHA256" ]; }

if [ -f "$OUT" ] && check "$OUT"; then echo "$OUT is there and checks out"; exit 0; fi
mkdir -p app/libs
TMP=$(mktemp "${TMPDIR:-/tmp}/spotify-sdk.XXXXXX")
trap 'rm -f "$TMP"' EXIT
curl -sSLf -o "$TMP" "$URL"
if ! check "$TMP"; then echo "The downloaded file doesn't match the expected checksum; not used." >&2; exit 1; fi
mv "$TMP" "$OUT"
trap - EXIT
echo "Fetched $OUT"
