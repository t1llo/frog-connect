#!/bin/bash
# Renders every demo scenario in light and dark into docs/screenshots (or the folder given), from made-up
# data only: the app draws its own window, so no Screen Recording permission is needed.
# Usage: Scripts/screenshots.sh [output-folder]
set -euo pipefail

cd "$(dirname "$0")/.."
repo_root="$(cd .. && pwd)"
out="${1:-$repo_root/docs/screenshots}"
derived="${DERIVED_DATA:-$repo_root/build/DerivedData}"
app="$derived/Build/Products/Debug/Frog Connect.app"

xcodebuild -project FrogConnect.xcodeproj -scheme "Frog Connect" -configuration Debug \
  -derivedDataPath "$derived" build CODE_SIGN_IDENTITY=- -quiet

bundle_id="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$app/Contents/Info.plist")"
# The sandboxed app writes into its own temporary folder when it cannot reach $out.
container_out="$HOME/Library/Containers/$bundle_id/Data/tmp/FrogConnectDemoExport"

mkdir -p "$out"
rm -rf "$container_out"
for scenario in connected bluetooth waiting empty pairing paired attention; do
  for style in light dark; do
    open -W -n "$app" --args -FrogConnectDemo "$scenario" -FrogConnectDemoBadge NO \
      -FrogConnectDemoExport "$out" -FrogConnectDemoAppearance "$style"
  done
done
if [ -d "$container_out" ]; then cp "$container_out"/*.png "$out"/; fi
ls -1 "$out"
