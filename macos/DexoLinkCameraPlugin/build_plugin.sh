#!/bin/bash
set -e

PLUGIN_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUNDLE_NAME="DexoLinkCamera.plugin"
OUTPUT_BUNDLE="$PLUGIN_DIR/$BUNDLE_NAME"

echo "Building DexoLinkCamera CoreMediaIO DAL Plugin..."

rm -rf "$OUTPUT_BUNDLE"
mkdir -p "$OUTPUT_BUNDLE/Contents/MacOS"

SDK_PATH="$(xcrun --show-sdk-path)"

xcrun clang -bundle -O2 -arch arm64 -arch x86_64 \
  -isysroot "$SDK_PATH" \
  -mmacosx-version-min=13.0 \
  -framework CoreMediaIO \
  -framework CoreMedia \
  -framework CoreVideo \
  -framework CoreGraphics \
  -framework CoreText \
  -framework Foundation \
  -framework AppKit \
  -fobjc-arc -Wno-deprecated-declarations \
  -o "$OUTPUT_BUNDLE/Contents/MacOS/DexoLinkCamera" \
  "$PLUGIN_DIR/DexoLinkCameraPlugin.m"

cp "$PLUGIN_DIR/Info.plist" "$OUTPUT_BUNDLE/Contents/Info.plist"

# Code sign bundle
codesign --force --sign - --timestamp=none "$OUTPUT_BUNDLE"

echo "Successfully built and signed $BUNDLE_NAME at $OUTPUT_BUNDLE"

