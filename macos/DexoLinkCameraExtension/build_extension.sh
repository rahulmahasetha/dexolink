#!/bin/bash
# Builds the CoreMediaIO camera extension bundle. Pass a signing identity via
# DEXOLINK_SIGNING_IDENTITY (Developer ID Application or Apple Development) and
# DEXOLINK_TEAM_ID; without them the bundle is ad-hoc signed and macOS will only
# load it on machines with system extension developer mode enabled.
set -e

EXT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUNDLE_ID="com.dexolink.macos.camera"
OUT_DIR="${1:-$EXT_DIR/build}"
BUNDLE="$OUT_DIR/$BUNDLE_ID.systemextension"
SDK_PATH="$(xcrun --show-sdk-path)"
IDENTITY="${DEXOLINK_SIGNING_IDENTITY:--}"
TEAM_PREFIX=""
if [ -n "$DEXOLINK_TEAM_ID" ]; then
    TEAM_PREFIX="$DEXOLINK_TEAM_ID."
fi

rm -rf "$BUNDLE"
mkdir -p "$BUNDLE/Contents/MacOS"

echo "Compiling camera extension..."
xcrun swiftc -O \
    -sdk "$SDK_PATH" \
    -target arm64-apple-macosx13.0 \
    -framework Foundation -framework CoreMediaIO -framework CoreMedia -framework CoreVideo -framework CoreGraphics -framework CoreText -framework IOSurface \
    -o "$BUNDLE/Contents/MacOS/$BUNDLE_ID.arm64" \
    "$EXT_DIR/CameraExtension.swift" "$EXT_DIR/main.swift"
xcrun swiftc -O \
    -sdk "$SDK_PATH" \
    -target x86_64-apple-macosx13.0 \
    -framework Foundation -framework CoreMediaIO -framework CoreMedia -framework CoreVideo -framework CoreGraphics -framework CoreText -framework IOSurface \
    -o "$BUNDLE/Contents/MacOS/$BUNDLE_ID.x86_64" \
    "$EXT_DIR/CameraExtension.swift" "$EXT_DIR/main.swift"
lipo -create "$BUNDLE/Contents/MacOS/$BUNDLE_ID.arm64" "$BUNDLE/Contents/MacOS/$BUNDLE_ID.x86_64" -output "$BUNDLE/Contents/MacOS/$BUNDLE_ID"
rm -f "$BUNDLE/Contents/MacOS/$BUNDLE_ID.arm64" "$BUNDLE/Contents/MacOS/$BUNDLE_ID.x86_64"

sed -e "s/\$(TeamIdentifierPrefix)/$TEAM_PREFIX/g" "$EXT_DIR/Info.plist" > "$BUNDLE/Contents/Info.plist"
sed -e "s/\$(TeamIdentifierPrefix)/$TEAM_PREFIX/g" "$EXT_DIR/DexoLinkCameraExtension.entitlements" > "$OUT_DIR/extension.entitlements"

codesign --force --options runtime --timestamp=none \
    --entitlements "$OUT_DIR/extension.entitlements" \
    --sign "$IDENTITY" "$BUNDLE"

echo "Camera extension built at $BUNDLE"
