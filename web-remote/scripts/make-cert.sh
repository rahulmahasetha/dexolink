#!/bin/sh
# Creates a self-signed certificate so phones/other computers on your LAN can
# use screen sharing and the clipboard (both require HTTPS off localhost).
set -e
cd "$(dirname "$0")/.."

if [ -f cert.pem ] && [ -f key.pem ] && [ "$1" != "--force" ]; then
  echo "cert.pem and key.pem already exist (use --force to replace them)."
  exit 0
fi

SAN="DNS:localhost,IP:127.0.0.1"
for ip in $( (ipconfig getifaddr en0; ipconfig getifaddr en1; hostname -I 2>/dev/null) 2>/dev/null | tr ' ' '\n' | grep -E '^[0-9.]+$' | sort -u); do
  SAN="$SAN,IP:$ip"
done
for ip in "$@"; do
  case "$ip" in --force) ;; *) SAN="$SAN,IP:$ip" ;; esac
done

openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 825 \
  -keyout key.pem -out cert.pem \
  -subj "/CN=DexoLink Remote (local)" \
  -addext "subjectAltName=$SAN" \
  -addext "extendedKeyUsage=serverAuth" 2>/dev/null
chmod 600 key.pem

echo "Created cert.pem and key.pem for: $SAN"
echo "Restart 'node server.js' — it will serve HTTPS automatically."
echo "Browsers will warn that the certificate is self-signed; accept it once per device."
