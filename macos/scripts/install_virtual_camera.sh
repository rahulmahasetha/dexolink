#!/bin/bash
set -e

PLUGIN_SRC="$1"
if [ -z "$PLUGIN_SRC" ] || [ ! -d "$PLUGIN_SRC" ]; then
    SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
    if [ -d "$SCRIPT_DIR/../Resources/DexoLinkCamera.plugin" ]; then
        PLUGIN_SRC="$SCRIPT_DIR/../Resources/DexoLinkCamera.plugin"
    elif [ -d "$SCRIPT_DIR/../DexoLinkCameraPlugin/DexoLinkCamera.plugin" ]; then
        PLUGIN_SRC="$SCRIPT_DIR/../DexoLinkCameraPlugin/DexoLinkCamera.plugin"
    elif [ -d "/Applications/DexoLink.app/Contents/Resources/DexoLinkCamera.plugin" ]; then
        PLUGIN_SRC="/Applications/DexoLink.app/Contents/Resources/DexoLinkCamera.plugin"
    fi
fi

if [ ! -d "$PLUGIN_SRC" ]; then
    echo "Error: DexoLinkCamera.plugin not found at $PLUGIN_SRC"
    exit 1
fi

TARGET_DIR="/Library/CoreMediaIO/Plug-Ins/DAL"

echo "Installing DexoLink Virtual Camera plugin to $TARGET_DIR..."
osascript -e "do shell script \"mkdir -p '$TARGET_DIR' && rm -rf '$TARGET_DIR/DexoLinkCamera.plugin' && cp -R '$PLUGIN_SRC' '$TARGET_DIR/' && chmod -R 755 '$TARGET_DIR/DexoLinkCamera.plugin'\" with administrator privileges"

echo "DexoLink Virtual Camera installed successfully! Restart Google Meet, Zoom, or Microsoft Teams to use DexoLink Camera."

