#!/usr/bin/env bash
# Builds the app from the Swift package.
#   scripts/build-app.sh            dist.noindex/PixelPlayer Dev.app, a debug build that never updates itself
#   scripts/build-app.sh release    dist.noindex/PixelPlayer.app, version from $VERSION and $BUILD (the release workflow sets them)
set -euo pipefail
cd "$(dirname "$0")/.."
MODE="${1:-debug}"
if [ "$MODE" = release ]; then CONFIG=release; APP="dist.noindex/PixelPlayer.app"; else CONFIG=debug; APP="dist.noindex/PixelPlayer Dev.app"; fi
swift build -c $CONFIG --arch arm64 --product PixelPlayerMac 2>&1 | grep -E "error|warning: unre|Compiling|Build complete" | grep -v "^$" | tail -30 || true
BIN="$(swift build -c $CONFIG --arch arm64 --show-bin-path 2>/dev/null)/PixelPlayerMac"
[ -x "$BIN" ] || { echo "build failed"; exit 1; }
rm -rf "$APP"; mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN" "$APP/Contents/MacOS/PixelPlayerMac"
PLIST="$APP/Contents/Info.plist"
cp Resources/Info.plist "$PLIST"
# The key the update signatures are checked with (scripts/gen-update-key.swift made it).
plutil -replace PixelPlayerUpdatePublicKey -string "$(tr -d '[:space:]' < Resources/update-public-key.txt)" "$PLIST"
# The name, and a local name and icon when branding.local/ holds them (that folder stays out of git).
NAME="SpotCopy"
[ -f branding.local/name ] && NAME="$(tr -d '\n' < branding.local/name)"
ICONSCRIPT="scripts/make-icon.swift"
[ -f branding.local/make-icon.swift ] && ICONSCRIPT="branding.local/make-icon.swift"
if [ "$MODE" = release ]; then
  plutil -replace CFBundleName -string "$NAME" "$PLIST"
  plutil -replace CFBundleDisplayName -string "$NAME" "$PLIST"
  plutil -replace CFBundleIdentifier -string nl.markmaaktmedia.PixelPlayer "$PLIST"
  plutil -replace CFBundleShortVersionString -string "${VERSION:?set VERSION}" "$PLIST"
  plutil -replace CFBundleVersion -string "${BUILD:-1}" "$PLIST"
else
  # A test build keeps its own identity (Resources/Info.plist), so it never touches the real app's settings.
  plutil -replace CFBundleName -string "$NAME Dev" "$PLIST"
  plutil -replace CFBundleDisplayName -string "$NAME Dev" "$PLIST"
fi
# The Client ID of Mark's own Spotify app, when this build has one (branding.local/spotify-client-id here, the
# SPOTIFY_CLIENT_ID secret in the release workflow). Never in git: the repository is public.
SPOTIFY_ID="${SPOTIFY_CLIENT_ID:-}"
[ -z "$SPOTIFY_ID" ] && [ -f branding.local/spotify-client-id ] && SPOTIFY_ID="$(tr -d '[:space:]' < branding.local/spotify-client-id)"
[ -n "$SPOTIFY_ID" ] && plutil -replace SpotCopySpotifyClientID -string "$SPOTIFY_ID" "$PLIST"
# The title font (Figtree, SIL Open Font License), with its licence.
cp -R Resources/Fonts "$APP/Contents/Resources/Fonts"
# The sidebar icons, traced from Spotify by the SpotCopy session (only an outline path each).
cp -R Resources/Icons "$APP/Contents/Resources/Icons"
# The icon, drawn in code (scripts/make-icon.swift), in every size macOS asks for.
ICONSET="$(mktemp -d)/AppIcon.iconset"
mkdir -p "$ICONSET"
swift "$ICONSCRIPT" "$ICONSET/base.png" 1024
for size in 16 32 128 256 512; do
  sips -z $size $size "$ICONSET/base.png" --out "$ICONSET/icon_${size}x${size}.png" >/dev/null
  sips -z $((size * 2)) $((size * 2)) "$ICONSET/base.png" --out "$ICONSET/icon_${size}x${size}@2x.png" >/dev/null
done
rm "$ICONSET/base.png"
iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/AppIcon.icns"
# The icon in the new form (Resources/AppIcon.icon, as Icon Composer writes it): macOS draws an icon of the old form with a
# layer of glass that pales its green, and this one flat, with the green in Display P3 as Spotify's own icon has it.
# Without an actool that knows the form, the drawn icon above stays.
ICONSOURCE="Resources/AppIcon.icon"
[ -d branding.local/AppIcon.icon ] && ICONSOURCE="branding.local/AppIcon.icon"
CAR="$(mktemp -d)"
if xcrun actool "$ICONSOURCE" --compile "$CAR" --platform macosx --minimum-deployment-target 26.0 --app-icon AppIcon \
     --output-partial-info-plist "$CAR/partial.plist" >/dev/null 2>&1 && [ -f "$CAR/Assets.car" ] && [ -f "$CAR/AppIcon.icns" ]; then
  cp "$CAR/Assets.car" "$CAR/AppIcon.icns" "$APP/Contents/Resources/"
  plutil -replace CFBundleIconName -string AppIcon "$PLIST"
fi
rm -rf "$CAR"
# One lasting identity, so Local Network and Bluetooth permissions survive every new build.
./scripts/mac-signing.sh sign "$APP" >/dev/null
echo "built $APP"
