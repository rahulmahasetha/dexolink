#!/bin/bash
# Creates (once) and unlocks a self-signed "DexoLink Local Signing" code-signing identity
# in its own keychain, then prints the keychain path.
#
# Why: ad-hoc signatures change with every build, so macOS forgets Screen Recording and
# Accessibility grants after each rebuild and asks again. A stable certificate gives the
# app the same identity across builds, so a grant survives updates.
set -e

NAME="DexoLink Local Signing"
KEYCHAIN="$HOME/Library/Keychains/dexolink-signing.keychain-db"
PASS="dexolink-local-signing"

if [ ! -f "$KEYCHAIN" ]; then
    WORK="$(mktemp -d)"
    trap 'rm -rf "$WORK"' EXIT
    cat > "$WORK/cert.cnf" <<CNF
[req]
distinguished_name = dn
x509_extensions = ext
prompt = no
[dn]
CN = $NAME
O = DexoLink
[ext]
basicConstraints = critical, CA:false
keyUsage = critical, digitalSignature
extendedKeyUsage = critical, codeSigning
CNF
    openssl req -x509 -newkey rsa:2048 -nodes -days 7300 -keyout "$WORK/key.pem" -out "$WORK/cert.pem" -config "$WORK/cert.cnf" >/dev/null 2>&1
    openssl pkcs12 -export -inkey "$WORK/key.pem" -in "$WORK/cert.pem" -name "$NAME" -out "$WORK/id.p12" -passout pass:"$PASS" >/dev/null 2>&1
    security create-keychain -p "$PASS" "$KEYCHAIN" >/dev/null
    security set-keychain-settings "$KEYCHAIN"
    security unlock-keychain -p "$PASS" "$KEYCHAIN"
    security import "$WORK/id.p12" -k "$KEYCHAIN" -P "$PASS" -T /usr/bin/codesign >/dev/null
    security set-key-partition-list -S apple-tool:,apple:,codesign: -s -k "$PASS" "$KEYCHAIN" >/dev/null
fi

security unlock-keychain -p "$PASS" "$KEYCHAIN"
echo "$KEYCHAIN"
