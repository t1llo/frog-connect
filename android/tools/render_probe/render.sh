#!/bin/bash
# Renders the keyboard scenes of RenderProbeTest.kt into OUT_DIR (PNG per scene and theme).
# usage: tools/render_probe/render.sh OUT_DIR    (run from android/, with JAVA_HOME and ANDROID_HOME set)
# The probe and Robolectric are added for the run only and taken out again afterwards.
set -euo pipefail
OUT=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
HERE=$(cd "$(dirname "$0")" && pwd)
ANDROID=$(cd "$HERE/../.." && pwd)
TEST=$ANDROID/app/src/test/java/xyz/beffa/frog/companion/keyboard/RenderProbeTest.kt
cd "$ANDROID"
git apply "$HERE/robolectric.patch"
cp "$HERE/RenderProbeTest.kt" "$TEST"
cleanup() { rm -f "$TEST"; git apply -R "$HERE/robolectric.patch"; }
trap cleanup EXIT
rm -rf "$OUT"
PROBE_OUT=$OUT ./gradlew --max-workers=3 :app:testDebugUnitTest --tests '*RenderProbeTest*' --rerun-tasks -q
ls "$OUT" | wc -l
