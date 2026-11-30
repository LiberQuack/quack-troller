#!/bin/bash
# Publishes the web joystick to GitHub Pages (gh-pages branch). Bluetooth mode needs this HTTPS copy.
set -e
cd "$(dirname "$0")/.."
./gradlew -q :controller:wasmJsBrowserDistribution
DIST=controller/build/dist/wasmJs/productionExecutable
OUT=$(mktemp -d)
cp -r "$DIST"/. "$OUT"
touch "$OUT/.nojekyll"
git -C "$OUT" init -q -b gh-pages
git -C "$OUT" add .
git -C "$OUT" commit -q -m "Publish web joystick"
git -C "$OUT" push -q -f "$(git remote get-url origin)" gh-pages
rm -rf "$OUT"
echo "Published: https://liberquack.github.io/quack-troller/"
