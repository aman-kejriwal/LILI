#!/bin/bash
# Builds build/Lily.app. Needs only Apple's Command Line Tools.
set -euo pipefail
cd "$(dirname "$0")"
APP=build/Lily.app
FLAGS=(-O -swift-version 5 -target "$(uname -m)-apple-macosx14.0")
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources" build/AppIcon.iconset

swiftc "${FLAGS[@]}" App/*.swift -o "$APP/Contents/MacOS/Lily" & a=$!
swiftc "${FLAGS[@]}" Helper/main.swift -o "$APP/Contents/MacOS/lilyctl" & b=$!
swiftc -swift-version 5 App/Policy.swift App/Instant.swift App/DeletePreview.swift Tests/PolicyTests.swift -o build/policy-tests & c=$!
wait $a; wait $b; wait $c
build/policy-tests

for s in 16 32 128 256 512; do
  sips -z $s $s Resources/icon.png --out build/AppIcon.iconset/icon_${s}x${s}.png >/dev/null
  sips -z $((s*2)) $((s*2)) Resources/icon.png --out build/AppIcon.iconset/icon_${s}x${s}@2x.png >/dev/null
done
iconutil -c icns build/AppIcon.iconset -o "$APP/Contents/Resources/AppIcon.icns"
cp Resources/hero.png "$APP/Contents/Resources/"
cp Resources/Info.plist "$APP/Contents/"
codesign --force -s - "$APP/Contents/MacOS/lilyctl"
codesign --force -s - "$APP"
echo "Built $PWD/$APP"
