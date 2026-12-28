#!/bin/bash
# Installs the DexoLink Full edition on an Android phone connected over USB and switches on
# notification mirroring and background clipboard sync. Double-click to run.
set -u
cd "$(dirname "$0")"

PKG="com.macdroid"
LISTENER="$PKG/$PKG.service.DexoLinkNotificationListenerService"
A11Y="$PKG/$PKG.service.DexoLinkAccessibilityService"

say() { printf '\n\033[1m%s\033[0m\n' "$1"; }
fail() { printf '\n\033[31m%s\033[0m\n\nPress Return to close.' "$1"; read -r _; exit 1; }

APK=""
for candidate in "DexoLink-full.apk" DexoLink-v*-full.apk "../DexoLink-full.apk" ../DexoLink-v*-full.apk; do
    [ -f "$candidate" ] && APK="$candidate"
done
[ -n "$APK" ] || fail "Couldn't find the Full edition APK next to this script."

find_adb() {
    command -v adb 2>/dev/null && return
    for p in "$HOME/Library/Android/sdk/platform-tools/adb" "/opt/homebrew/bin/adb" "/usr/local/bin/adb" \
             "$HOME/Library/Application Support/DexoLink/platform-tools/adb"; do
        [ -x "$p" ] && { echo "$p"; return; }
    done
}

ADB="$(find_adb)"
if [ -z "$ADB" ]; then
    say "Downloading Android platform tools from Google (one time, ~15 MB)…"
    DEST="$HOME/Library/Application Support/DexoLink"
    mkdir -p "$DEST"
    TMP="$(mktemp -d)"
    curl -fL# -o "$TMP/pt.zip" "https://dl.google.com/android/repository/platform-tools-latest-darwin.zip" || fail "Download failed. Check your internet connection."
    unzip -q -o "$TMP/pt.zip" -d "$DEST" || fail "Couldn't unpack platform tools."
    rm -rf "$TMP"
    ADB="$DEST/platform-tools/adb"
    xattr -dr com.apple.quarantine "$DEST/platform-tools" 2>/dev/null
fi

say "Connect your phone with a USB cable."
echo "On the phone: Settings › About phone › tap Build number 7 times, then Settings › Developer options › USB debugging."
echo "When the phone asks “Allow USB debugging?”, tap Allow."
"$ADB" start-server >/dev/null 2>&1
until "$ADB" get-state 2>/dev/null | grep -q device; do
    if "$ADB" devices | grep -q unauthorized; then
        printf '\rWaiting for you to tap Allow on the phone…     '
    else
        printf '\rWaiting for the phone…                          '
    fi
    sleep 1
done
MODEL="$("$ADB" shell getprop ro.product.model | tr -d '\r')"
say "Found $MODEL. Installing $(basename "$APK")…"

OUT="$("$ADB" install -r "$APK" 2>&1)"
if echo "$OUT" | grep -q "INSTALL_FAILED_UPDATE_INCOMPATIBLE"; then
    echo "The DexoLink already on the phone was signed differently, so it has to be replaced."
    printf 'Uninstall it and install the Full edition? You will need to pair again. [y/N] '
    read -r answer
    [ "$answer" = "y" ] || [ "$answer" = "Y" ] || fail "Cancelled. Nothing was changed."
    "$ADB" uninstall "$PKG" >/dev/null
    OUT="$("$ADB" install "$APK" 2>&1)"
fi
echo "$OUT" | grep -q "Success" || fail "Install failed: $OUT"

say "Turning on notification mirroring and background clipboard…"
"$ADB" shell appops set "$PKG" ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1
"$ADB" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
"$ADB" shell cmd notification allow_listener "$LISTENER" >/dev/null 2>&1
CURRENT="$("$ADB" shell settings get secure enabled_accessibility_services | tr -d '\r')"
case "$CURRENT" in
    *"$A11Y"*) ;;
    ""|null) "$ADB" shell settings put secure enabled_accessibility_services "$A11Y" ;;
    *) "$ADB" shell settings put secure enabled_accessibility_services "$CURRENT:$A11Y" ;;
esac
"$ADB" shell settings put secure accessibility_enabled 1
"$ADB" shell am start -n "$PKG/.ui.MainActivity" >/dev/null 2>&1

say "Done. DexoLink Full edition is installed on $MODEL."
echo "Notifications and clipboard copies from any app now reach your Mac. You can unplug the phone."
printf '\nPress Return to close.'
read -r _
